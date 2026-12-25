package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProducerContext
import build.raft.app.thread.SharedThreadStore.LoadOlderState
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.threadPayloadOwnerScopeId
import build.raft.app.traceId
import build.raft.app.data.DataResult
import build.raft.app.data.InboxFetchReason
import build.raft.app.data.MviStaleToken
import build.raft.app.get
import build.raft.app.messages
import build.raft.app.network.sync.ThreadDurablePageDirection
import build.raft.app.resolveThreadRouteIdentity
import build.raft.messagesync.core.ScopeGapFetchPlan
import build.raft.messagesync.core.ViewportGapRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Older-page loading (network, offline stand-in and proven contiguous SQLite segment) and the
 * durable window extension of an applied page, for [SharedThreadStore].
 *
 * The store dispatches into it on its own scope and it starts no scope or Job of its own (the
 * fire-and-forget durable writes launch on the store's scope, as before). Store state is read and
 * written only through the accessors (the store's `_state`, route stale token, visible payload
 * owner, `reducePayloadPatch` and stale/route checks), so stale checks run at the same points as
 * before. [LoadOlderState] stays owned by the store (start, refresh and clear reset it); this class
 * reads and writes it through [getLoadOlderState] / [setLoadOlderState]. It takes no lock: newer
 * paging stays in the store because it shares `realtimeGapRecoveryMutex` and `loadNewerState` with
 * realtime gap recovery and realtime folding.
 */
internal class ThreadPaging(
    private val dataSource: SharedThreadDataSource,
    private val scope: CoroutineScope,
    private val diagnosticsLogger: ((String) -> Unit)?,
    private val currentState: () -> SharedThreadState,
    private val currentRouteStaleToken: () -> MviStaleToken,
    private val currentVisiblePayloadOwnerScopeId: () -> String?,
    private val getLoadOlderState: () -> LoadOlderState?,
    private val setLoadOlderState: (LoadOlderState?) -> Unit,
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
    launchSecondaryTimelineRefresh: (
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        fetchReason: InboxFetchReason
    ) -> Unit,
    /**
     * Canonical local reply-preview hydration for durable older/newer pages (shared with cold open
     * and mid-channel durable jumps via [ThreadLocalReplyPreviewHydrator]): lifts fresh reply-count
     * facts, reads stored & in-memory accepted reply windows via `seedAndReadAcceptedWindows`, and
     * synthesizes local unified child-thread inline replies. Newer pages read from disk
     * ([ThreadRealtimeGapRecovery]) take it from here too.
     */
    val hydrateDurablePageMessages: suspend (
        routePayload: RaftThreadScreenPayload,
        messages: List<RaftThreadMessageItem>,
        context: ReplyCacheProducerContext,
        unifiedMessageStoreEnabled: Boolean,
        isStillCurrent: () -> Boolean,
    ) -> LocalPageReplyPreviewHydrationResult? = { _, messages, _, _, _ ->
        LocalPageReplyPreviewHydrationResult(messages = messages)
    },
) {
    private val storeReducePayloadPatch = reducePayloadPatch
    private val storeStaleTokenStillCurrent = staleTokenStillCurrent
    private val storeRouteStillCurrent = routeStillCurrent
    private val storeLaunchSecondaryTimelineRefresh = launchSecondaryTimelineRefresh

    private var nextLoadOlderId: Long = 0L

    private enum class LocalOlderPageResult { NotServed, Applied, Dropped }

    /** The store's route stale token, read at each use. */
    private val routeStaleToken: MviStaleToken
        get() = currentRouteStaleToken()

    /** The store's visible payload owner scope, read at each use. */
    private val visiblePayloadOwnerScopeId: String?
        get() = currentVisiblePayloadOwnerScopeId()

    /** The store's field, read and written at each use. */
    private var loadOlderState: LoadOlderState?
        get() = getLoadOlderState()
        set(value) {
            setLoadOlderState(value)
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
        currentPayload: RaftThreadScreenPayload
    ): Boolean = storeStaleTokenStillCurrent(staleToken, source, stage, routePayload, currentPayload)

    private fun routeStillCurrent(
        routePayload: RaftThreadScreenPayload,
        source: String,
        stage: String,
        currentPayload: RaftThreadScreenPayload
    ): Boolean = storeRouteStillCurrent(routePayload, source, stage, currentPayload)

    private fun launchSecondaryTimelineRefresh(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        fetchReason: InboxFetchReason
    ) = storeLaunchSecondaryTimelineRefresh(routePayload, staleToken, fetchReason)

    suspend fun loadOlder() {
        val existing = currentState().payload
        if (!existing.canLoadMoreBefore || existing.olderMessagesStatus == "loading") return
        val staleToken = routeStaleToken
        val beforeSeq = existing.messages.mapNotNull { it.seq }.minOrNull()
        if (beforeSeq == null) {
            reducePayloadPatch { currentPayload ->
                currentPayload.copy(olderMessagesStatus = "error", errorCode = "missing_before_seq")
            }
            return
        }
        val loadId = ++nextLoadOlderId
        loadOlderState =
            LoadOlderState(
                id = loadId,
                routeIdentity = existing.resolveThreadRouteIdentity(),
                staleToken = staleToken,
            )
        var settled = false
        reducePayloadPatch { currentPayload -> currentPayload.copy(olderMessagesStatus = "loading", errorCode = null) }
        try {
            // Task #168 step 2b / Phase 2d / #proj-mobile:#388:
            // - A timeline on screen is ALWAYS one single contiguous slice of messages: local paging
            //   serves strictly from inside a proven contiguous SQLite segment (never bridging gaps).
            // - While offline (`durableLastKnown && mainLoadFailed`), hitting the contiguous segment
            //   edge closes older paging cleanly (`canLoadMoreBefore = false`, preserving
            //   `durableReachedOldest`) so the single outer boundary row shows "Older messages are not
            //   available offline" instead of hitting network or inserting mid-timeline gap rows.
            // - While online (or while initial refresh is still in flight), hitting the segment edge
            //   fetches `before=beforeSeq` from the server seamlessly.
            if (existing.durableLastKnown) {
                when (loadOlderFromDurableStandIn(existing, beforeSeq, staleToken)) {
                    LocalOlderPageResult.Applied -> {
                        settled = true
                        return
                    }
                    LocalOlderPageResult.Dropped -> return
                    LocalOlderPageResult.NotServed -> Unit
                }
            } else {
                when (loadOlderFromProvenLocalSegment(existing, beforeSeq, staleToken)) {
                    LocalOlderPageResult.Applied -> {
                        settled = true
                        return
                    }
                    LocalOlderPageResult.Dropped -> return
                    LocalOlderPageResult.NotServed -> Unit
                }
            }
            // Unified Message Sync Engine Phase 2a (behind mobile_unified_message_store_v0):
            // consult :message-sync-core's gap planner before issuing a network fetch. When a
            // proven local segment already reaches oldest (and !historyLimited), skip the
            // redundant network request cleanly.
            val gapContext = dataSource.captureReplyCacheProducerContext()
            val gapPlan =
                gapContext?.let { context ->
                    dataSource.planUnifiedScopeGapFetchIfCurrent(
                        routePayload = existing,
                        routeIdentity = existing.resolveThreadRouteIdentity(),
                        context = context,
                        request = ViewportGapRequest.Older(oldestLoadedSeq = beforeSeq),
                    )
                }
            if (gapPlan is ScopeGapFetchPlan.CoveredLocally) {
                var closedLocally = false
                reducePayloadPatch { currentPayload ->
                    closedLocally = false
                    if (
                        !staleTokenStillCurrent(staleToken, "thread_page", "unified_older_covered", existing, currentPayload) ||
                        !routeStillCurrent(existing, "thread_page", "unified_older_covered", currentPayload)
                    ) {
                        return@reducePayloadPatch currentPayload
                    }
                    closedLocally = true
                    currentPayload.copy(
                        canLoadMoreBefore = false,
                        durableReachedOldest = true,
                        durableHasOlderStored = false,
                        olderMessagesStatus = "idle",
                    )
                }
                if (closedLocally) {
                    diagnosticsLogger?.invoke(
                        "unified_gap_covered_locally direction=older threadId=${existing.sourceThreadId.orEmpty()} beforeSeq=$beforeSeq"
                    )
                    settled = true
                }
                return
            }
            val result = dataSource.fetchOlderThreadPayload(existing, beforeSeq)
            val latest = currentState().payload
            if (
                !staleTokenStillCurrent(staleToken, "thread_page", "older_after_fetch", existing, latest) ||
                !routeStillCurrent(existing, "thread_page", "older_after_fetch", latest)
            ) {
                return
            }
            val heldFacts =
                dataSource.refreshHeldFactsMergeFor(
                    dataSource.currentReplyCacheProvenance()?.serverId ?: gapContext?.provenance?.serverId
                )
            // The page applied to a base timeline. Pure: it runs again at write time against the
            // timeline on screen then, should a send or a live message have landed while the cache
            // write below was suspended (#wg-mobile-feedback:#379).
            fun projectOnto(base: RaftThreadScreenPayload): RaftThreadScreenPayload =
                when (result) {
                    is DataResult.Content ->
                        base
                            .mergePagedMessages(
                                pageMessages = result.data.payload.messages,
                                before = true,
                                pageSize = result.data.requestedPageSize,
                                rawServerRowCount = result.data.rawServerRowCount,
                                heldFacts = heldFacts,
                            )
                            .preserveStableTimelineFrom(base, heldFacts = heldFacts)
                    is DataResult.Empty ->
                        base.copy(canLoadMoreBefore = false, olderMessagesStatus = "idle")
                    is DataResult.Error ->
                        base.copy(olderMessagesStatus = "error", errorCode = result.error.code, errorTraceId = result.error.traceId)
                    is DataResult.NoPermission ->
                        base.copy(olderMessagesStatus = "error", errorCode = result.blocker.code, errorTraceId = result.blocker.traceId)
                }
            fun selectOnto(base: RaftThreadScreenPayload, projected: RaftThreadScreenPayload): RaftThreadScreenPayload =
                if (result is DataResult.Content) {
                    projected.withRouteContext(existing).preserveStableTimelineFrom(base, heldFacts = heldFacts)
                } else {
                    projected
                }
            val merged = projectOnto(latest)
            // A stand-in (durable rows) is never committed to the memory payload cache: a memory
            // candidate outranks the durable frame on the next entry as "network-fresh".
            val nextPayload =
                selectOnto(
                    latest,
                    if (result is DataResult.Content && !latest.durableLastKnown) {
                        dataSource.cacheCanonicalPayload(merged, visiblePayloadOwnerScopeId)
                    } else {
                        merged
                    },
                )
            var rebased = false
            var rebasedCanonicalPayload: RaftThreadScreenPayload? = null
            reducePayloadPatch { currentPayload ->
                settled = false
                rebased = false
                rebasedCanonicalPayload = null
                if (
                    !staleTokenStillCurrent(staleToken, "thread_page", "older_apply", existing, currentPayload) ||
                    !routeStillCurrent(existing, "thread_page", "older_apply", currentPayload)
                ) {
                    return@reducePayloadPatch currentPayload
                }
                settled = true
                // Rows that landed during the suspension above (a local send, a live message) are
                // on [currentPayload], not on [latest]: apply the page to the timeline on screen now.
                val selected =
                    if (currentPayload === latest) {
                        nextPayload
                    } else {
                        rebased = true
                        val projected = projectOnto(currentPayload)
                        rebasedCanonicalPayload = projected
                        selectOnto(currentPayload, projected)
                    }
                currentPayload.withThreadContentProjectionFrom(selected)
            }
            val applied = currentState().payload
            // #wg-mobile-feedback:#378 step 1 (#6755 review): behind mobile_thread_merge_sync_core_v0,
            // cache the canonical pre-projection rebased payload so the memory cache does not retain
            // the pre-rebase list without landed live rows (cachePayload strips transient local sends).
            val committedToCache = rebasedCanonicalPayload
            if (
                settled &&
                rebased &&
                committedToCache != null &&
                result is DataResult.Content &&
                !committedToCache.durableLastKnown &&
                heldFacts == ThreadHeldFactsMerge.SyncCore
            ) {
                dataSource.cacheCanonicalPayload(committedToCache, visiblePayloadOwnerScopeId)
            }
            if (
                settled &&
                result is DataResult.Content &&
                staleToken.isCurrent(routeStaleToken) &&
                routeStillCurrent(existing, "thread_page", "older_secondary", applied)
            ) {
                launchSecondaryTimelineRefresh(applied, staleToken, fetchReason = InboxFetchReason.Manual)
                launchDurableWindowExtension(existing, result.data, ThreadDurablePageDirection.Older, beforeSeq)
            }
        } finally {
            // Task #259: a dropped, superseded, or cancelled older-page request must never leave
            // `olderMessagesStatus == "loading"` stuck on the current route.
            val stillOwner = loadOlderState?.id == loadId
            if (stillOwner) {
                loadOlderState = null
            }
            if (!settled && stillOwner) {
                reducePayloadPatch { currentPayload ->
                    if (
                        currentPayload.olderMessagesStatus == "loading" &&
                        currentPayload.isUsableCachedPayloadForRoute(existing)
                    ) {
                        currentPayload.copy(olderMessagesStatus = "idle")
                    } else {
                        currentPayload
                    }
                }
            }
        }
    }

    /**
     * Offline cache paging entry (task #168): offer an applied older / newer page to the durable V2
     * window. Fire-and-forget on the store scope like the enter snapshot: it never touches the
     * visible payload, and a failure is only logged.
     */
    fun launchDurableWindowExtension(
        routePayload: RaftThreadScreenPayload,
        fetched: SharedThreadPageFetchResult,
        direction: ThreadDurablePageDirection,
        anchorSeq: Long,
    ) {
        val durablePage = fetched.durablePage ?: return
        val routeIdentity = routePayload.resolveThreadRouteIdentity()
        val replyParent = routePayload.durableReplyParentOrNull()
        scope.launch {
            try {
                dataSource.extendDurableWindowIfCurrent(
                    routeIdentity = routeIdentity,
                    context = durablePage.context,
                    direction = direction,
                    anchorSeq = anchorSeq,
                    rawPage = durablePage.rawPage,
                    replyParent = replyParent,
                    headEpochAtRequest = durablePage.headEpochAtRequest,
                    revAtRequest = durablePage.revAtRequest,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger?.invoke(
                    "thread_durable_page_extend_failed direction=${direction.wireName} " +
                        "reason=${throwable::class.simpleName ?: "unknown"}"
                )
            }
        }
    }

    /**
     * Task #168 step 2b / #proj-mobile:#388: serve one older page of the durable stand-in strictly
     * from inside its proven contiguous SQLite segment (or legacy window). While offline
     * (`mainLoadFailed`), reaching the segment edge closes older paging cleanly without bridging
     * disconnected islands or hitting the network so the single outer boundary row renders
     * "Older messages are not available offline". While online (`!mainLoadFailed`), a segment edge
     * returns [LocalOlderPageResult.NotServed] so [loadOlder] fetches from the server seamlessly.
     */
    private suspend fun loadOlderFromDurableStandIn(
        existing: RaftThreadScreenPayload,
        beforeSeq: Long,
        staleToken: MviStaleToken,
    ): LocalOlderPageResult {
        val context =
            dataSource.captureReplyCacheProducerContext()
                ?: return if (existing.mainLoadFailed) LocalOlderPageResult.Dropped else LocalOlderPageResult.NotServed
        val expectedOwnerScopeId = visiblePayloadOwnerScopeId
        val rawPage =
            dataSource.durableOlderPageIfCurrent(
                routeIdentity = existing.resolveThreadRouteIdentity(),
                context = context,
                beforeSeq = beforeSeq,
                // The stand-in on screen belongs to the owner it was read for; another owner never pages it.
                expectedOwnerScopeId = expectedOwnerScopeId,
                replyParent = existing.durableReplyParentOrNull(),
                allowLegacyStandIn = true,
            )
        if (rawPage == null) {
            if (context.provenance.threadPayloadOwnerScopeId != expectedOwnerScopeId) {
                return LocalOlderPageResult.Dropped
            }
            if (!existing.mainLoadFailed) return LocalOlderPageResult.NotServed
            var closed = false
            reducePayloadPatch { currentPayload ->
                closed = false
                if (
                    !currentPayload.durableLastKnown ||
                    !currentPayload.mainLoadFailed ||
                    !staleTokenStillCurrent(staleToken, "thread_page", "durable_older_segment_edge", existing, currentPayload) ||
                    !routeStillCurrent(existing, "thread_page", "durable_older_segment_edge", currentPayload)
                ) {
                    return@reducePayloadPatch currentPayload
                }
                closed = true
                currentPayload.copy(
                    canLoadMoreBefore = false,
                    durableHasOlderStored = false,
                    olderMessagesStatus = "idle",
                )
            }
            return if (closed) LocalOlderPageResult.Applied else LocalOlderPageResult.Dropped
        }
        if (!rawPage.insideProvenSegment) return LocalOlderPageResult.NotServed
        val unifiedEnabled = dataSource.isUnifiedMessageStoreEnabledFor(context.provenance.serverId)
        val hydratedPage =
            hydrateDurablePageMessages(
                existing,
                rawPage.messages,
                context,
                unifiedEnabled,
            ) {
                staleTokenStillCurrent(staleToken, "thread_page", "durable_older_replies", existing, currentState().payload)
            } ?: return LocalOlderPageResult.Dropped
        val page = if (hydratedPage.messages == rawPage.messages) rawPage else rawPage.copy(messages = hydratedPage.messages)
        if (!existing.mainLoadFailed && page.messages.isEmpty() && unifiedEnabled) {
            val plan =
                dataSource.planUnifiedScopeGapFetchIfCurrent(
                    routePayload = existing,
                    routeIdentity = existing.resolveThreadRouteIdentity(),
                    context = context,
                    request = ViewportGapRequest.Older(oldestLoadedSeq = beforeSeq),
                )
            if (plan !is ScopeGapFetchPlan.CoveredLocally) {
                return LocalOlderPageResult.NotServed
            }
        }
        val heldFacts = dataSource.refreshHeldFactsMergeFor(context.provenance.serverId)
        var applied = false
        dataSource.withCurrentReplyCacheProvenanceForLocalSend(context.provenance) {
            if (visiblePayloadOwnerScopeId != expectedOwnerScopeId) {
                return@withCurrentReplyCacheProvenanceForLocalSend
            }
            reducePayloadPatch { currentPayload ->
                applied = false
                if (
                    !currentPayload.durableLastKnown ||
                    !staleTokenStillCurrent(staleToken, "thread_page", "durable_older_apply", existing, currentPayload) ||
                    !routeStillCurrent(existing, "thread_page", "durable_older_apply", currentPayload)
                ) {
                    return@reducePayloadPatch currentPayload
                }
                val nextCanLoadMoreBefore =
                    if (currentPayload.mainLoadFailed) {
                        page.hasOlderStored
                    } else {
                        page.canLoadMoreBefore
                    }
                if (page.messages.isEmpty()) {
                    applied = true
                    currentPayload.copy(
                        canLoadMoreBefore = nextCanLoadMoreBefore,
                        durableReachedOldest = page.reachedOldest,
                        durableHasOlderStored = page.hasOlderStored,
                        olderMessagesStatus = "idle",
                    )
                } else {
                    val merged =
                        currentPayload.mergePagedMessages(
                            pageMessages = page.messages,
                            before = true,
                            pageSize = page.pageSize,
                            heldFacts = heldFacts,
                        ).copy(
                            canLoadMoreBefore = nextCanLoadMoreBefore,
                            durableReachedOldest = page.reachedOldest,
                            durableHasOlderStored = page.hasOlderStored,
                            olderMessagesStatus = "idle",
                        )
                    val cacheThreadId = existing.cacheThreadId()
                    val withFreshReplyFacts =
                        if (cacheThreadId != null) {
                            dataSource.applyReplyCountFacts(
                                threadId = cacheThreadId,
                                expected = context.provenance,
                                payload = merged,
                            ) ?: return@reducePayloadPatch currentPayload
                        } else {
                            merged
                        }
                    applied = true
                    withFreshReplyFacts
                }
            }
        }
        if (applied) {
            if (page.messages.isEmpty() && unifiedEnabled) {
                diagnosticsLogger?.invoke(
                    "unified_gap_covered_locally direction=older threadId=${existing.sourceThreadId.orEmpty()} beforeSeq=$beforeSeq"
                )
            }
            page.scope?.let { readScope ->
                scope.launch { dataSource.touchDurableUserAccess(readScope) }
            }
            return LocalOlderPageResult.Applied
        } else {
            diagnosticsLogger?.invoke(
                "thread_durable_older_page threadId=${existing.sourceThreadId.orEmpty()} " +
                    "served=0 reason=stand_in_replaced"
            )
            return LocalOlderPageResult.Dropped
        }
    }

    /**
     * Phase 2d: online older paging inside a proven contiguous SQLite segment.
     * Returns [LocalOlderPageResult.Applied] when disk satisfied the page (or proved the channel's oldest
     * boundary) without a network request, [LocalOlderPageResult.Dropped] when the route became stale or
     * replaced while reading, or [LocalOlderPageResult.NotServed] at a segment edge so [loadOlder] fetches
     * `before=beforeSeq`.
     */
    private suspend fun loadOlderFromProvenLocalSegment(
        existing: RaftThreadScreenPayload,
        beforeSeq: Long,
        staleToken: MviStaleToken,
    ): LocalOlderPageResult {
        val context = dataSource.captureReplyCacheProducerContext() ?: return LocalOlderPageResult.NotServed
        val expectedOwnerScopeId = visiblePayloadOwnerScopeId
        val rawPage =
            dataSource.durableOlderPageIfCurrent(
                routeIdentity = existing.resolveThreadRouteIdentity(),
                context = context,
                beforeSeq = beforeSeq,
                expectedOwnerScopeId = expectedOwnerScopeId,
                replyParent = existing.durableReplyParentOrNull(),
            ) ?: return LocalOlderPageResult.NotServed
        if (!rawPage.insideProvenSegment) return LocalOlderPageResult.NotServed
        val unifiedEnabled = dataSource.isUnifiedMessageStoreEnabledFor(context.provenance.serverId)
        val hydratedPage =
            hydrateDurablePageMessages(
                existing,
                rawPage.messages,
                context,
                unifiedEnabled,
            ) {
                staleTokenStillCurrent(staleToken, "thread_page", "proven_older_replies", existing, currentState().payload)
            } ?: return LocalOlderPageResult.Dropped
        val page = if (hydratedPage.messages == rawPage.messages) rawPage else rawPage.copy(messages = hydratedPage.messages)
        if (page.messages.isEmpty() && unifiedEnabled) {
            val plan =
                dataSource.planUnifiedScopeGapFetchIfCurrent(
                    routePayload = existing,
                    routeIdentity = existing.resolveThreadRouteIdentity(),
                    context = context,
                    request = ViewportGapRequest.Older(oldestLoadedSeq = beforeSeq),
                )
            if (plan !is ScopeGapFetchPlan.CoveredLocally) {
                return LocalOlderPageResult.NotServed
            }
        }
        val heldFacts = dataSource.refreshHeldFactsMergeFor(context.provenance.serverId)
        var applied = false
        var committedForCache: RaftThreadScreenPayload? = null
        dataSource.withCurrentReplyCacheProvenanceForLocalSend(context.provenance) {
            if (visiblePayloadOwnerScopeId != expectedOwnerScopeId) {
                return@withCurrentReplyCacheProvenanceForLocalSend
            }
            reducePayloadPatch(cachePayload = false) { currentPayload ->
                applied = false
                committedForCache = null
                if (
                    currentPayload.durableLastKnown ||
                    !staleTokenStillCurrent(staleToken, "thread_page", "proven_older_apply", existing, currentPayload) ||
                    !routeStillCurrent(existing, "thread_page", "proven_older_apply", currentPayload)
                ) {
                    return@reducePayloadPatch currentPayload
                }
                val merged =
                    if (page.messages.isEmpty()) {
                        currentPayload.copy(
                            canLoadMoreBefore = false,
                            durableReachedOldest = true,
                            durableHasOlderStored = false,
                            olderMessagesStatus = "idle",
                        )
                    } else {
                        val combined =
                            currentPayload
                                .mergePagedMessages(
                                    pageMessages = page.messages,
                                    before = true,
                                    pageSize = page.pageSize,
                                    heldFacts = heldFacts,
                                )
                                .preserveStableTimelineFrom(currentPayload, heldFacts = heldFacts)
                        combined.copy(
                            canLoadMoreBefore = page.canLoadMoreBefore,
                            durableReachedOldest = page.reachedOldest,
                            durableHasOlderStored = page.hasOlderStored,
                        )
                    }
                val cacheThreadId = existing.cacheThreadId()
                val withFreshReplyFacts =
                    if (cacheThreadId != null) {
                        dataSource.applyReplyCountFacts(
                            threadId = cacheThreadId,
                            expected = context.provenance,
                            payload = merged,
                        ) ?: return@reducePayloadPatch currentPayload
                    } else {
                        merged
                    }
                applied = true
                committedForCache = withFreshReplyFacts
                withFreshReplyFacts
                    .withRouteContext(existing)
                    .preserveStableTimelineFrom(currentPayload, heldFacts = heldFacts)
            }
        }
        if (applied) {
            if (page.messages.isEmpty() && unifiedEnabled) {
                diagnosticsLogger?.invoke(
                    "unified_gap_covered_locally direction=older threadId=${existing.sourceThreadId.orEmpty()} beforeSeq=$beforeSeq"
                )
            }
            page.scope?.let { readScope ->
                scope.launch { dataSource.touchDurableUserAccess(readScope) }
            }
            committedForCache?.let { committed ->
                dataSource.cacheCanonicalPayload(committed, visiblePayloadOwnerScopeId)
            }
            // Proven-segment local paging is zero-RTT when cached/in-memory/local child-thread
            // previews satisfy every newly paged parent; if any newly paged parent still has a
            // missing or behind inline reply preview online, trigger background reply-summaries
            // hydration on the post-projection committed payload (dm:@artin:#18).
            val committedPayload = currentState().payload
            val pagedMessageIds = page.messages.mapNotNullTo(mutableSetOf()) { it.id.takeIf(String::isNotBlank) }
            val syncCoreDeclarativeRepliesActive =
                dataSource.hasThreadRepliesSyncStore &&
                    dataSource.isThreadRepliesSyncCoreEnabledFor(context.provenance.serverId) &&
                    RaftThreadSurfaceKind.allowsReplyInThread(committedPayload.surfaceKind, committedPayload.channelKind)
            if (
                !syncCoreDeclarativeRepliesActive &&
                pagedMessageIds.isNotEmpty() &&
                !committedPayload.durableLastKnown &&
                !committedPayload.mainLoadFailed &&
                committedPayload.hasMissingOrBehindInlineReplies(
                    scopedMessageIds = pagedMessageIds,
                    synthesizedFromLocalChildThreadIds = hydratedPage.synthesizedFromLocalChildThreadIds,
                    authoritativeReplyParentIds = hydratedPage.authoritativeReplyParentIds,
                ) &&
                staleToken.isCurrent(routeStaleToken) &&
                routeStillCurrent(existing, "thread_page", "proven_older_secondary", committedPayload)
            ) {
                launchSecondaryTimelineRefresh(
                    committedPayload,
                    staleToken,
                    InboxFetchReason.Manual,
                )
            }
            return LocalOlderPageResult.Applied
        } else {
            diagnosticsLogger?.invoke(
                "thread_durable_older_page threadId=${existing.sourceThreadId.orEmpty()} " +
                    "served=0 reason=replaced_or_stale"
            )
            return LocalOlderPageResult.Dropped
        }
    }
}
