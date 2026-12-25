package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProducerContext
import build.raft.app.ReplyCacheProvenance
import build.raft.app.ReplyResolutionScope
import build.raft.app.ThreadRouteIdentity
import build.raft.app.data.RaftHiddenHistoryStore
import build.raft.app.data.RaftStoreThreading
import build.raft.app.data.RawMessagePage
import build.raft.app.durableMessagePartitionOrNull
import build.raft.app.get
import build.raft.app.isCurrentOrSuccessorForLocalSend
import build.raft.app.isSameTimelineCacheAccount
import build.raft.app.messages
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.CanonicalMessageV2EnterBaseline
import build.raft.app.network.sync.CanonicalMessageV2ThreadJoinConfirmed
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.MessageSyncParentWatch
import build.raft.app.network.sync.RaftCachedThreadReplyWindow
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncCoreThreadRepliesStore
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableAccessEvictor
import build.raft.app.network.sync.ThreadDurableEnterTicket
import build.raft.app.network.sync.ThreadDurableEnteredPage
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadDurablePageDirection
import build.raft.app.network.sync.ThreadDurablePageExtender
import build.raft.app.network.sync.ThreadDurableReplyParent
import build.raft.app.network.sync.ThreadDurableRequestStamp
import build.raft.app.network.sync.ThreadDurableTimelineAnchor
import build.raft.app.network.sync.ThreadEnteredScopeSnapshotLoader
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesAuthoritativeSnapshot
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesReadModel
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadReplyScopeProjection
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.network.sync.toThreadMessageItem
import build.raft.app.network.sync.windowEnvelopes
import build.raft.messagesync.core.ScopeGapFetchPlan
import build.raft.messagesync.core.ScopeGapPlanInput
import build.raft.messagesync.core.SyncMessageSegment
import build.raft.messagesync.core.ViewportGapRequest
import build.raft.messagesync.core.planScopeGapFetch
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.threadPayloadOwnerScopeId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.withContext

/**
 * The durable cache paths of [SharedThreadDataSource] (the `sync-core.messages.v2` first frame and
 * pages, the write-through of fetched pages, reply-preview windows, lost-access eviction and which
 * scopes they may use), moved out of it unchanged; the data source forwards to them. Holds no state
 * of its own; takes the lock owned by [ThreadReplyCacheProvenanceOwner] at the same point as before.
 */
internal class ThreadDurableCacheGateway(
    private val provenanceOwner: ThreadReplyCacheProvenanceOwner,
    private val payloadCache: SharedThreadPayloadStore,
    private val durableLastKnownReader: ThreadDurableLastKnownReader?,
    private val enteredScopeSnapshotLoader: ThreadEnteredScopeSnapshotLoader?,
    private val durablePageExtender: ThreadDurablePageExtender?,
    private val durableAccessEvictor: ThreadDurableAccessEvictor?,
    private val durableDbDispatcher: CoroutineDispatcher,
    private val diagnosticsLogger: (String) -> Unit,
    private val readReplyResolutionScope: suspend () -> ReplyResolutionScope?,
    private val threadPageSize: (String?) -> Int,
    private val isUnifiedMessageStoreEnabled: (serverId: String?) -> Boolean = { false },
    private val isDurableReadBlockedByReLoginReconcile: (environmentId: String, serverId: String, principalId: String) -> Boolean = { _, _, _ -> false },
    private val onIngestChannelSummaries: ((ReplyCacheProvenance, Collection<ThreadRepliesAcceptedProjection>) -> Unit)? = null,
    private val resolveLocalMemberProfile: (serverId: String, memberId: String) -> UnifiedLocalMemberProfile? = { _, _ -> null },
    private val prewarmDurableMessageCards: (suspend (ReplyCacheProvenance, RaftThreadScreenPayload) -> Unit)? = null,
) {
    private val replyCacheProvenanceLock: SynchronizedObject get() = provenanceOwner.replyCacheProvenanceLock
    private val replyCacheProvenance: StateFlow<ReplyCacheProvenance?> get() = provenanceOwner.replyCacheProvenanceState

    private fun currentReplyCacheProvenance(): ReplyCacheProvenance? = provenanceOwner.currentReplyCacheProvenance()

    private fun isCurrentReplyCacheProvenanceForLocalSend(expected: ReplyCacheProvenance): Boolean =
        provenanceOwner.isCurrentReplyCacheProvenanceForLocalSend(expected)

    /**
     * Phase 3b: the durable partition's head epoch, read BEFORE a page's HTTP request and handed to the durable
     * writer with that page: a horizonReset in between voids the page's head claim (never its facts).
     */
    internal fun durableHeadEpochOrNull(provenance: ReplyCacheProvenance): Long? {
        val partition = provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID) ?: return null
        return durablePageExtender?.headEpoch(partition) ?: enteredScopeSnapshotLoader?.headEpoch(partition)
    }

    /** Phase 2c: the durable write revision of [provenance]'s partition, read BEFORE a page fetch (`revAtRequest`). */
    internal suspend fun durableLocalRevOrNull(provenance: ReplyCacheProvenance): Long? {
        val extender = durablePageExtender ?: return null
        val partition = provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID) ?: return null
        return RaftStoreThreading.runOffStoreDispatcher { extender.currentLocalRev(partition) }
    }

    /**
     * Durable last-known first frame for a top-level route (channel / DM) or, task #168 step 3, a
     * reply-thread route with its typed parent, read from the `sync-core.messages.v2` partition of
     * [context]'s identity. Returns `null` for every non-positive case (no reader, reply route
     * without its typed parent or whose stored parent differs, unrenderable route, incomplete identity,
     * identity moved during the disk read, flag off, no baseline, projection produced nothing) so the
     * caller falls through to the ordinary loading shell. The returned payload is a stand-in, not an
     * authority: paging is closed and `durableLastKnown` is set so the first network content slice
     * replaces it wholesale.
     */
    /**
     * Offline cache write entry (task #1124; message storage Phase 2b): called BEFORE the thread store's own page
     * request for [routeIdentity]. Same admission as [durableLastKnownPayloadIfCurrent] (renderable route, resolvable
     * channel id, an owning partition, current provenance). Returns the writer's ticket for
     * [persistEnteredPageIfCurrent], or `null` (nothing will be written for this request).
     */
    internal suspend fun beginEnteredPageIfCurrent(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        replyParent: ThreadDurableReplyParent? = null,
    ): ThreadDurableEnterTicket? {
        val loader = enteredScopeSnapshotLoader ?: return null
        if (!routeIdentity.canRenderTimelineCandidates) return null
        val admission = durableScopeAdmission(routeIdentity, replyParent) ?: return null
        val channelId = routeIdentity.timelineChannelId ?: return null
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        return RaftStoreThreading.runOffStoreDispatcher {
            loader.beginEnter(partition, channelId, (admission as? DurableScopeAdmission.ReplyThread)?.parent)
        }
    }

    /** Phase 2b: whether a durable page writer is wired (the write-through is attempted at all). */
    internal val hasEnteredPageWriter: Boolean get() = enteredScopeSnapshotLoader != null

    /** Phase 2b: the partition generation and write revision, read before a request that cannot take a ticket yet. */
    internal suspend fun durableRequestStampIfCurrent(context: ReplyCacheProducerContext): ThreadDurableRequestStamp? {
        val loader = enteredScopeSnapshotLoader ?: return null
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        return RaftStoreThreading.runOffStoreDispatcher { loader.requestStamp(partition) }
    }

    /**
     * Phase 2b: write the page the thread store fetched through to the durable partition. With [ticket] (taken
     * before the request) the page is that request's; without one (a reply thread whose stream the request itself
     * resolved) a ticket without a realtime baseline is taken now for [routeIdentity]'s resolved channel, from
     * [stamp] ([durableRequestStampIfCurrent], read before the request). Without a ticket and without a stamp of
     * the same partition nothing is written: a stamp read now, after the request, would miss a horizonReset during
     * it and let the page claim the head (#3875).
     */
    internal suspend fun persistEnteredPageIfCurrent(
        ticket: ThreadDurableEnterTicket?,
        stamp: ThreadDurableRequestStamp?,
        page: ThreadDurableEnteredPage,
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        replyParent: ThreadDurableReplyParent? = null,
    ) {
        val loader = enteredScopeSnapshotLoader ?: return
        RaftStoreThreading.runOffStoreDispatcher {
            val stillCurrent = { isCurrentReplyCacheProvenanceForLocalSend(context.provenance) }
            val effective =
                ticket ?: run {
                    // Never read at write time: the stamp must predate the request (see above).
                    if (stamp == null) return@runOffStoreDispatcher
                    if (!routeIdentity.canRenderTimelineCandidates) return@runOffStoreDispatcher
                    val admission = durableScopeAdmission(routeIdentity, replyParent) ?: return@runOffStoreDispatcher
                    val partition =
                        context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                            ?: return@runOffStoreDispatcher
                    if (stamp.partition != partition) return@runOffStoreDispatcher
                    if (!stillCurrent()) return@runOffStoreDispatcher
                    loader.beginEnter(
                        partition,
                        page.channelId,
                        (admission as? DurableScopeAdmission.ReplyThread)?.parent,
                        registerBaseline = false,
                        stamp = stamp,
                    ) ?: return@runOffStoreDispatcher
                }
            loader.persistEnteredPage(effective, page, stillCurrent)
        }
    }

    /** Phase 2b: [ticket]'s request produced no page to write. */
    internal suspend fun abandonEnteredPage(ticket: ThreadDurableEnterTicket) {
        enteredScopeSnapshotLoader?.abandonEnter(ticket)
    }

    /**
     * Which durable V2 scope family a route may use (task #168 step 3): channel / DM routes the
     * top-level window; a reply-thread route its `thread` scope, and only with its typed parent
     * (parent channel + root message). Anything else has no durable scope (`null`).
     */
    private fun durableScopeAdmission(
        routeIdentity: ThreadRouteIdentity,
        replyParent: ThreadDurableReplyParent?,
    ): DurableScopeAdmission? =
        when (routeIdentity.surfaceKind) {
            RaftThreadSurfaceKind.Channel, RaftThreadSurfaceKind.DirectMessage -> DurableScopeAdmission.TopLevel
            RaftThreadSurfaceKind.ReplyThread ->
                replyParent
                    ?.takeIf { it.parentChannelId != routeIdentity.timelineChannelId }
                    ?.let(DurableScopeAdmission::ReplyThread)
            else -> null
        }

    private sealed interface DurableScopeAdmission {
        data object TopLevel : DurableScopeAdmission

        data class ReplyThread(val parent: ThreadDurableReplyParent) : DurableScopeAdmission
    }

    /**
     * Offline cache paging entry (task #168): hand a fetched older / newer page to the durable window
     * extender, which appends it only when it is exactly adjacent to the stored window. Same admission
     * as [beginEnteredPageIfCurrent]; `stillCurrent` is re-read by the extender after its own
     * network round trip. Returns whether the extender was asked at all (diagnostics only).
     */
    internal suspend fun extendDurableWindowIfCurrent(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        direction: ThreadDurablePageDirection,
        anchorSeq: Long,
        rawPage: RawMessagePage,
        replyParent: ThreadDurableReplyParent? = null,
        headEpochAtRequest: Long? = null,
        revAtRequest: Long? = null,
    ): Boolean {
        val extender = durablePageExtender ?: return false
        if (!routeIdentity.canRenderTimelineCandidates) return false
        val admission = durableScopeAdmission(routeIdentity, replyParent) ?: return false
        val channelId = routeIdentity.timelineChannelId ?: return false
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return false
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return false
        RaftStoreThreading.runOffStoreDispatcher {
            extender.extendWithAdjacentPage(
                partition = partition,
                channelId = channelId,
                direction = direction,
                anchorSeq = anchorSeq,
                rawMessages = rawPage.messages,
                requestedLimit = rawPage.requestedLimit,
                replyParent = (admission as? DurableScopeAdmission.ReplyThread)?.parent,
                requestHeadEpoch = headEpochAtRequest,
                messageWindow = rawPage.messageWindow,
                historyLimited = rawPage.historyLimited,
                revAtRequest = revAtRequest,
                replyCountByParentId = rawPage.replyCountsByParentId,
            ) { isCurrentReplyCacheProvenanceForLocalSend(context.provenance) }
        }
        return true
    }

    /**
     * Task #14 part C ("every fact source must not be wasted"): hand the anchor context page an anchored open
     * fetched to the durable writer, which joins it to the stored window when it provably can (see
     * [ThreadDurablePageExtender.persistContextPage]). Same admission as [extendDurableWindowIfCurrent]; a
     * refusal on this side logs one `canonical_v2_context_page outcome=skipped` line, the writer logs its own.
     * Returns whether the writer was asked at all (diagnostics only).
     */
    internal suspend fun persistDurableContextPageIfCurrent(page: SharedThreadDurableContextPage): Boolean {
        val extender = durablePageExtender ?: return false
        val routeIdentity = page.routeIdentity
        val channelId = routeIdentity.timelineChannelId
        fun skip(reason: String): Boolean {
            diagnosticsLogger(
                "canonical_v2_context_page server=${page.context.provenance.serverId} scope=${channelId.orEmpty()} " +
                    "anchor=${page.anchorMessageId} outcome=skipped reason=$reason facts=0"
            )
            return false
        }
        if (!routeIdentity.canRenderTimelineCandidates || channelId == null) return skip("not_renderable")
        val admission =
            durableScopeAdmission(routeIdentity, page.replyParent)
                ?: return skip(
                    if (routeIdentity.surfaceKind == RaftThreadSurfaceKind.ReplyThread) "no_reply_parent" else "not_top_level"
                )
        val partition =
            page.context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return skip("no_partition")
        if (!isCurrentReplyCacheProvenanceForLocalSend(page.context.provenance)) return skip("identity_changed")
        // The scope key is the response's, which may be a thread of this route's channel; never the route's by default.
        val response = page.rawPage.context ?: return skip("no_response_channel")
        val routeParent = (admission as? DurableScopeAdmission.ReplyThread)?.parent
        val targetParent = response.threadParentChannelId?.let { parentChannelId ->
            response.threadRootMessageId?.let { root -> ThreadDurableReplyParent(parentChannelId, root) }
        }
        RaftStoreThreading.runOffStoreDispatcher {
            extender.persistContextPage(
                partition = partition,
                channelId = response.channelId,
                anchorMessageId = response.targetMessageId ?: page.anchorMessageId,
                rawMessages = page.rawPage.messages,
                hasOlder = page.hasOlder,
                hasNewer = page.hasNewer,
                replyParent = targetParent ?: routeParent?.takeIf { response.channelId == channelId },
                requestHeadEpoch = page.headEpochAtRequest,
                historyLimited = page.rawPage.historyLimited,
                revAtRequest = page.revAtRequest,
                replyCountByParentId = page.rawPage.replyCountsByParentId,
            ) { isCurrentReplyCacheProvenanceForLocalSend(page.context.provenance) }
        }
        return true
    }

    /**
     * Offline cache gap catch-up entry (task #168 step 1): hand the latest page fetched by the gap
     * catch-up to the durable writer. It extends the stored window's newest edge when the page
     * overlaps it (a stored fact is on the page) and otherwise replaces the window with the page
     * (`window_replaced`). Same admission as [extendDurableWindowIfCurrent]. Returns whether the
     * writer was asked at all (diagnostics only).
     */
    internal suspend fun applyDurableLatestPageIfCurrent(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        rawPage: RawMessagePage,
        replyParent: ThreadDurableReplyParent? = null,
        baseline: CanonicalMessageV2EnterBaseline? = null,
        headEpochAtRequest: Long? = null,
        revAtRequest: Long? = null,
    ): Boolean =
        try {
            applyDurableLatestPage(routeIdentity, context, rawPage, replyParent, baseline, headEpochAtRequest, revAtRequest)
        } finally {
            // No-op once the page committed under it; otherwise the frames it buffered were never written.
            baseline?.let { abandonDurableLatestPageBaseline(it) }
        }

    private suspend fun applyDurableLatestPage(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        rawPage: RawMessagePage,
        replyParent: ThreadDurableReplyParent?,
        baseline: CanonicalMessageV2EnterBaseline?,
        headEpochAtRequest: Long?,
        revAtRequest: Long?,
    ): Boolean {
        val extender = durablePageExtender ?: return false
        if (!routeIdentity.canRenderTimelineCandidates) return false
        val admission = durableScopeAdmission(routeIdentity, replyParent) ?: return false
        val channelId = routeIdentity.timelineChannelId ?: return false
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return false
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return false
        RaftStoreThreading.runOffStoreDispatcher {
            extender.applyLatestPageAfterBaseline(
                partition = partition,
                channelId = channelId,
                rawMessages = rawPage.messages,
                requestedLimit = rawPage.requestedLimit,
                replyParent = (admission as? DurableScopeAdmission.ReplyThread)?.parent,
                // The writer uses it only for this exact partition + top-level channel.
                baseline = baseline,
                messageWindow = rawPage.messageWindow,
                historyLimited = rawPage.historyLimited,
                requestHeadEpoch = headEpochAtRequest,
                revAtRequest = revAtRequest,
            ) { isCurrentReplyCacheProvenanceForLocalSend(context.provenance) }
        }
        return true
    }

    /**
     * Task #168 step 3: the realtime baseline of a gap catch-up of the viewed channel / DM, registered
     * BEFORE its latest-page fetch (frames of the channel during the fetch are buffered, then replayed when
     * the page commits). `null` = none (no durable scope, no identity, or the writer refused: not a
     * member, or the connection has not seen `rooms:joined`): the catch-up commits as before. Task #14c: a
     * reply-thread route with its typed parent registers its thread scope's baseline the same way.
     */
    /**
     * Message storage Phase 2b: the current identity's durable write revision, read BEFORE a page fetch and handed to
     * the page's writer as `revAtRequest`. `null` = no writer / no identity (the writer then reads it itself).
     */
    internal suspend fun durableLocalRevIfCurrent(): Long? {
        val extender = durablePageExtender ?: return null
        val resolution = readReplyResolutionScope() ?: return null
        val partition =
            resolution.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        return RaftStoreThreading.runOffStoreDispatcher { extender.currentLocalRev(partition) }
    }

    internal suspend fun beginDurableLatestPageBaselineIfCurrent(
        routeIdentity: ThreadRouteIdentity,
        replyParent: ThreadDurableReplyParent? = null,
    ): CanonicalMessageV2EnterBaseline? {
        val extender = durablePageExtender ?: return null
        if (!routeIdentity.canRenderTimelineCandidates) return null
        val admission = durableScopeAdmission(routeIdentity, replyParent) ?: return null
        val channelId = routeIdentity.timelineChannelId ?: return null
        val resolution = readReplyResolutionScope() ?: return null
        val partition =
            resolution.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(resolution.provenance)) return null
        return RaftStoreThreading.runOffStoreDispatcher {
            extender.beginLatestPageBaseline(
                partition,
                channelId,
                (admission as? DurableScopeAdmission.ReplyThread)?.parent,
            )
        }
    }

    /**
     * Task #14c: the late-ack catch-up requests for this reply-thread route's own thread scope (same admission and
     * partition as [beginEnteredPageIfCurrent]); `null` for any other route or without a writer.
     */
    internal fun threadJoinConfirmationsIfCurrent(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        replyParent: ThreadDurableReplyParent?,
    ): Flow<CanonicalMessageV2ThreadJoinConfirmed>? {
        val extender = durablePageExtender ?: return null
        if (!routeIdentity.canRenderTimelineCandidates) return null
        val admission = durableScopeAdmission(routeIdentity, replyParent) as? DurableScopeAdmission.ReplyThread ?: return null
        val channelId = routeIdentity.timelineChannelId ?: return null
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        return extender.threadJoinConfirmations().filter { confirmed ->
            confirmed.partition == partition &&
                confirmed.threadScopeId == channelId &&
                confirmed.replyParentScopeId == admission.parent.parentChannelId
        }
    }

    internal suspend fun abandonDurableLatestPageBaseline(baseline: CanonicalMessageV2EnterBaseline) {
        withContext(NonCancellable) { durablePageExtender?.abandonLatestPageBaseline(baseline) }
    }

    /**
     * Last known reply-preview windows of [page] (Hands dd79da45), or empty. Same identity rule as
     * the durable frame: the provenance must still be current after the disk read.
     */
    internal fun peekCachedReplyWindowsIfCurrent(
        page: ThreadRepliesPageIdentity,
        context: ReplyCacheProducerContext,
    ): Map<String, RaftCachedThreadReplyWindow> {
        val cache = durableLastKnownReader?.replyWindowCache ?: return emptyMap()
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return emptyMap()
        return cache.peekLoaded(page)
    }

    internal suspend fun cachedReplyWindowsIfCurrent(
        page: ThreadRepliesPageIdentity,
        context: ReplyCacheProducerContext,
        parentMessageIds: Collection<String> = emptyList(),
    ): Map<String, RaftCachedThreadReplyWindow> {
        val cache = durableLastKnownReader?.replyWindowCache ?: return emptyMap()
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return emptyMap()
        val windows = RaftStoreThreading.runOffStoreDispatcher { cache.load(page, parentMessageIds) }
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return emptyMap()
        return windows
    }

    /**
     * The stored reply summaries of [parentMessageIds] (dm:@artin:#209): a page read from disk takes
     * its parents' inline replies from here, with no request. Same identity rule as the durable pages.
     */
    internal suspend fun storedReplyWindowsForParentsIfCurrent(
        page: ThreadRepliesPageIdentity,
        context: ReplyCacheProducerContext,
        parentMessageIds: Collection<String>,
    ): Map<String, RaftCachedThreadReplyWindow> {
        if (parentMessageIds.isEmpty()) return emptyMap()
        val cache = durableLastKnownReader?.replyWindowCache ?: return emptyMap()
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return emptyMap()
        val windows = RaftStoreThreading.runOffStoreDispatcher { cache.loadParents(page, parentMessageIds) }
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return emptyMap()
        return windows
    }

    /**
     * Monotonically folds a live reply frame into the durable reply-window cache for the current
     * principal, even when the parent channel is off-page or has never expanded this thread yet.
     */
    internal fun foldLiveReplyWindow(
        identity: ThreadRepliesScopeIdentity,
        reply: ReplyPreview,
        replyCount: Int,
    ) {
        val cache = durableLastKnownReader?.replyWindowCache ?: return
        val provenance = currentReplyCacheProvenance() ?: return
        if (identity.page.principalId != provenance.principalId || identity.page.serverId != provenance.serverId) {
            return
        }
        cache.foldLiveReply(identity, reply, replyCount)
    }

    /**
     * Synthesizes/enriches missing or stale inline reply previews on parent messages from Sync
     * Core's local child thread scopes (`messageEntity` + `messagePreviewEntity`) when
     * `mobile_unified_message_store_v0` is enabled.
     */
    internal suspend fun enrichUnifiedInlineRepliesIfCurrent(
        payload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
    ): RaftThreadScreenPayload {
        val reader = durableLastKnownReader ?: return payload
        if (!isUnifiedMessageStoreEnabled(context.provenance.serverId)) return payload
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return payload
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return payload
        val enriched =
            withContext(durableDbDispatcher) {
                payload.withUnifiedLocalChildThreadInlineReplies(
                    reader = reader,
                    partition = partition,
                    unifiedMessageStoreEnabled = true,
                    memberResolver = { memberId -> resolveLocalMemberProfile(context.provenance.serverId, memberId) },
                )
            }
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return payload
        return enriched
    }

    /**
     * Pre-warms disk-cached App-link cards and Artifact summaries into memory before publishing a
     * durable first frame, fenced on provenance currency.
     */
    internal suspend fun prewarmDurableMessageCardsIfCurrent(
        payload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
    ) {
        val prewarm = prewarmDurableMessageCards ?: return
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return
        withContext(durableDbDispatcher) {
            if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return@withContext
            prewarm(context.provenance, payload)
        }
    }

    /** Persists accepted reply-preview windows for the next cold start. */
    internal fun recordReplyWindows(projections: Collection<ThreadRepliesAcceptedProjection>) {
        val cache = durableLastKnownReader?.replyWindowCache ?: return
        // Only the current principal's windows are written: a summary that lands after a sign-out
        // or account switch must not re-create content the auth cleanup just wiped.
        val provenance = currentReplyCacheProvenance() ?: return
        val current =
            projections.filter { projection ->
                projection.identity.page.principalId == provenance.principalId &&
                    projection.identity.page.serverId == provenance.serverId
            }
        cache.record(current)
        if (current.isNotEmpty() && isUnifiedMessageStoreEnabled(provenance.serverId)) {
            onIngestChannelSummaries?.invoke(provenance, current)
        }
    }

    internal val threadRepliesSyncStore: SyncCoreThreadRepliesStore?
        get() = durableLastKnownReader?.threadRepliesSyncStore

    /**
     * Step 1 (`#raft-architecture:#87`, write-only): ingests authoritative embedded or targeted
     * reply summaries into the session-scoped [SyncCoreThreadRepliesStore] and writes through to
     * [RaftThreadReplyWindowCache], strictly fenced on [expectedProvenance].
     */
    internal fun ingestAuthoritativeReplySummariesIfCurrent(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
        snapshots: List<ThreadRepliesAuthoritativeSnapshot>,
    ) {
        if (snapshots.isEmpty() || !page.isValid()) return
        if (page.principalId != expectedProvenance.principalId || page.serverId != expectedProvenance.serverId) return
        if (!isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) return
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore
        if (syncStore != null) {
            syncStore.ingestAuthoritativeSummaries(
                environmentId = expectedProvenance.environmentId,
                page = page,
                snapshots = snapshots,
                onAcceptedChanges =
                    if (isUnifiedMessageStoreEnabled(expectedProvenance.serverId)) {
                        { accepted -> onIngestChannelSummaries?.invoke(expectedProvenance, accepted) }
                    } else {
                        null
                    },
            )
            return
        }
        // Fallback when only replyWindowCache is wired (e.g., standalone cache test fakes).
        val cache = durableLastKnownReader?.replyWindowCache ?: return
        val accepted =
            snapshots.mapNotNull { snapshot ->
                if (!snapshot.identity.isValid() || snapshot.identity.page != page) return@mapNotNull null
                ThreadRepliesAcceptedProjection(
                    identity = snapshot.identity,
                    model =
                        initialThreadRepliesReadModel(
                            replies = snapshot.replies,
                            replyCount = snapshot.replyCount.coerceAtLeast(0),
                            limit = InlineThreadReplyPreviewLimit,
                        ),
                    revision = 0L,
                    fromLocalCache = false,
                )
            }
        if (accepted.isNotEmpty()) {
            cache.record(accepted)
            if (isUnifiedMessageStoreEnabled(expectedProvenance.serverId)) {
                onIngestChannelSummaries?.invoke(expectedProvenance, accepted)
            }
        }
    }

    internal fun beginSyncCoreReplyRebaseline(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
    ): Long? {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) return null
        return syncStore.beginAuthoritativeRebaseline(expectedProvenance.environmentId, page)
    }

    internal fun abortSyncCoreReplyRebaseline(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
        generation: Long,
    ) {
        durableLastKnownReader?.threadRepliesSyncStore?.abortAuthoritativeRebaseline(
            expectedProvenance.environmentId,
            page,
            generation,
        )
    }

    internal fun commitSyncCoreReplyRebaseline(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
        generation: Long,
        snapshots: List<ThreadRepliesAuthoritativeSnapshot>,
    ): Boolean {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return false
        if (!isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) {
            syncStore.abortAuthoritativeRebaseline(expectedProvenance.environmentId, page, generation)
            return false
        }
        return syncStore.commitAuthoritativeRebaseline(
            environmentId = expectedProvenance.environmentId,
            page = page,
            generation = generation,
            snapshots = snapshots,
            onAcceptedChanges =
                if (isUnifiedMessageStoreEnabled(expectedProvenance.serverId)) {
                    { accepted -> onIngestChannelSummaries?.invoke(expectedProvenance, accepted) }
                } else {
                    null
                },
        ) != null
    }

    internal fun mirrorLiveThreadUpdatedToSyncCore(
        page: ThreadRepliesPageIdentity,
        event: ThreadUpdated,
        writeThrough: Boolean = false,
        expectedProvenance: ReplyCacheProvenance? = null,
    ) {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return
        val provenance = currentReplyCacheProvenance() ?: return
        if (expectedProvenance != null && !provenance.isCurrentOrSuccessorForLocalSend(expectedProvenance)) return
        if (page.principalId != provenance.principalId || page.serverId != provenance.serverId) return
        syncStore.ingestLiveThreadUpdated(
            environmentId = provenance.environmentId,
            page = page,
            event = event,
            writeThrough = writeThrough,
        )
    }

    internal fun mirrorLiveThreadReplyUpdatedToSyncCore(
        page: ThreadRepliesPageIdentity,
        event: ThreadReplyUpdated,
        writeThrough: Boolean = false,
        expectedProvenance: ReplyCacheProvenance? = null,
    ) {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return
        val provenance = currentReplyCacheProvenance() ?: return
        if (expectedProvenance != null && !provenance.isCurrentOrSuccessorForLocalSend(expectedProvenance)) return
        if (page.principalId != provenance.principalId || page.serverId != provenance.serverId) return
        syncStore.ingestLiveThreadReplyUpdated(
            environmentId = provenance.environmentId,
            page = page,
            event = event,
            writeThrough = writeThrough,
        )
    }

    internal fun ingestConfirmedLocalReplyToSyncCore(
        provenance: ReplyCacheProvenance,
        page: ThreadRepliesPageIdentity,
        parentMessageId: String,
        threadChannelId: String,
        reply: ReplyPreview,
        replyCountAtLeast: Int,
    ) {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore
        if (syncStore != null) {
            if (!provenanceOwner.isCurrentReplyCacheProvenanceForLocalSend(provenance)) return
            syncStore.ingestConfirmedLocalReply(
                environmentId = provenance.environmentId,
                page = page,
                parentMessageId = parentMessageId,
                threadChannelId = threadChannelId,
                reply = reply,
                replyCountAtLeast = replyCountAtLeast,
                writeThrough = true,
            )
            return
        }
        val identity =
            ThreadRepliesScopeIdentity(page, parentMessageId, threadChannelId)
                .takeIf(ThreadRepliesScopeIdentity::isValid)
                ?: return
        foldLiveReplyWindow(identity, reply, replyCountAtLeast)
    }

    internal fun seedLocalCacheReplyWindowsIfCurrent(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
        windows: Map<String, RaftCachedThreadReplyWindow>,
    ) {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return
        if (windows.isEmpty() || !isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) return
        syncStore.seedLocalCacheWindows(expectedProvenance.environmentId, page, windows)
    }

    internal fun seedLocalChildSynthesizedRepliesIfCurrent(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
        parentMessageId: String,
        threadChannelId: String,
        model: ThreadRepliesReadModel,
    ) {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return
        if (model.replies.isEmpty() || !isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) return
        syncStore.seedLocalChildSynthesized(
            environmentId = expectedProvenance.environmentId,
            page = page,
            parentMessageId = parentMessageId,
            threadChannelId = threadChannelId,
            model = model,
        )
    }

    internal fun peekSyncCoreReplyProjectionsIfCurrent(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
    ): Map<String, ThreadReplyScopeProjection> {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return emptyMap()
        if (!isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) return emptyMap()
        return syncStore.peekPageProjections(expectedProvenance.environmentId, page)
    }

    internal fun observeSyncCoreReplyProjectionsIfCurrent(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
    ): StateFlow<Map<String, ThreadReplyScopeProjection>>? {
        val syncStore = durableLastKnownReader?.threadRepliesSyncStore ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) return null
        return syncStore.observePageProjections(expectedProvenance.environmentId, page)
    }

    internal suspend fun touchDurableUserAccess(scope: SyncScopeKey) {
        val reader = durableLastKnownReader ?: return
        withContext(durableDbDispatcher) {
            reader.touchUserAccess(scope)
        }
    }

    internal suspend fun touchDurableConversationUserAccessIfCurrent(
        routePayload: RaftThreadScreenPayload,
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
    ) {
        val reader = durableLastKnownReader ?: return
        if (!routeIdentity.canRenderTimelineCandidates) return
        if (durableScopeAdmission(routeIdentity, routePayload.durableReplyParentOrNull()) == null) return
        val channelId = routeIdentity.timelineChannelId ?: return
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return
        val allowedScopeKinds = routeIdentity.durableScopeKinds()
        withContext(durableDbDispatcher) {
            if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return@withContext
            reader.touchConversationUserAccess(
                partition = partition,
                channelId = channelId,
                allowedScopeKinds = allowedScopeKinds,
            )
        }
    }

    internal suspend fun durableLastKnownPayloadIfCurrent(
        routePayload: RaftThreadScreenPayload,
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        allowNewestFallbackForMissingAnchor: Boolean = true,
    ): RaftThreadScreenPayload? =
        durableLastKnownResultIfCurrent(
            routePayload = routePayload,
            routeIdentity = routeIdentity,
            context = context,
            allowNewestFallbackForMissingAnchor = allowNewestFallbackForMissingAnchor,
        )?.payload

    internal suspend fun durableLastKnownResultIfCurrent(
        routePayload: RaftThreadScreenPayload,
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        allowNewestFallbackForMissingAnchor: Boolean = true,
        fallbackKnownReplyCount: Int? = null,
    ): SharedThreadDurableLastKnownResult? {
        val reader = durableLastKnownReader ?: return null
        if (!routeIdentity.canRenderTimelineCandidates) return null
        val admission = durableScopeAdmission(routeIdentity, routePayload.durableReplyParentOrNull()) ?: return null
        val allowedScopeKinds = routeIdentity.durableScopeKinds()
        val channelId = routeIdentity.timelineChannelId ?: return null
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        // RFC v9 §6.3 Guardrail 3: on same-account re-login, block cached conversation display
        // until the server's authoritative channel list reconciles & evicts revoked scopes.
        if (isDurableReadBlockedByReLoginReconcile(partition.environmentId, partition.serverId, partition.principalId)) {
            diagnosticsLogger(
                "thread_durable_last_known threadId=$channelId outcome=blocked_relogin_reconcile server=${partition.serverId}"
            )
            return null
        }
        val unifiedEnabled = isUnifiedMessageStoreEnabled(partition.serverId)
        val memberResolver: (String) -> UnifiedLocalMemberProfile? = { memberId ->
            resolveLocalMemberProfile(partition.serverId, memberId)
        }
        return RaftStoreThreading.runOffStoreDispatcher {
            val canonicalResult =
                readCanonicalDurableLastKnownResultIfCurrent(
                    reader = reader,
                    routePayload = routePayload,
                    routeIdentity = routeIdentity,
                    admission = admission,
                    allowedScopeKinds = allowedScopeKinds,
                    channelId = channelId,
                    partition = partition,
                    context = context,
                    allowNewestFallbackForMissingAnchor = allowNewestFallbackForMissingAnchor,
                    unifiedMessageStoreEnabled = unifiedEnabled,
                    memberResolver = memberResolver,
                )
            if (!unifiedEnabled) {
                return@runOffStoreDispatcher canonicalResult
            }
            val unifiedPayload =
                applyUnifiedLocalThreadOpen(
                    routePayload = routePayload,
                    baseDurablePayload = canonicalResult?.payload,
                    reader = reader,
                    partition = partition,
                    threadChannelId = channelId,
                    currentUserId = context.provenance.principalId,
                    unifiedMessageStoreEnabled = true,
                    fallbackKnownReplyCount = fallbackKnownReplyCount,
                    memberResolver = memberResolver,
                    diagnostics = diagnosticsLogger,
                ) ?: return@runOffStoreDispatcher null
            if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return@runOffStoreDispatcher null
            SharedThreadDurableLastKnownResult(
                payload = unifiedPayload,
                scope = canonicalResult?.scope,
            )
        }
    }

    private suspend fun readCanonicalDurableLastKnownResultIfCurrent(
        reader: ThreadDurableLastKnownReader,
        routePayload: RaftThreadScreenPayload,
        routeIdentity: ThreadRouteIdentity,
        admission: DurableScopeAdmission,
        allowedScopeKinds: Set<String>,
        channelId: String,
        partition: build.raft.app.network.sync.DurablePartitionKey,
        context: ReplyCacheProducerContext,
        allowNewestFallbackForMissingAnchor: Boolean,
        unifiedMessageStoreEnabled: Boolean = false,
        memberResolver: (String) -> UnifiedLocalMemberProfile? = { null },
    ): SharedThreadDurableLastKnownResult? {
        val pageSize = threadPageSize(partition.serverId)
        val focusedId =
            routePayload.focusedMessageId
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.isLocalPendingSendMessageId() }
        // Phase 2d: prefer bounded SQLite timeline reads (newest page or anchored island window),
        // falling back to newest / legacy `read` only when allowed (cold offline opens so
        // `anchorPendingStandIn` stays available when the target message is not stored yet).
        suspend fun readTimelineFor(anchor: ThreadDurableTimelineAnchor) =
            when (admission) {
                DurableScopeAdmission.TopLevel ->
                    reader.readTimeline(partition, channelId, anchor, touchUserAccess = false)
                is DurableScopeAdmission.ReplyThread ->
                    reader.readReplyThreadTimeline(partition, channelId, admission.parent, anchor, touchUserAccess = false)
            }
        val primaryAnchor =
            if (focusedId != null) {
                val beforeCount = (pageSize / 2).coerceAtLeast(1)
                ThreadDurableTimelineAnchor.AroundMessageId(
                    messageId = focusedId,
                    beforeCount = beforeCount,
                    afterCount = (pageSize - beforeCount).coerceAtLeast(1),
                )
            } else {
                ThreadDurableTimelineAnchor.Newest(limit = pageSize)
            }
        val anchoredTimelinePage = readTimelineFor(primaryAnchor)
        val fellBackToNewestForMissingAnchor =
            focusedId != null && anchoredTimelinePage == null && allowNewestFallbackForMissingAnchor
        val timelinePage =
            anchoredTimelinePage
                ?: if (fellBackToNewestForMissingAnchor) {
                    readTimelineFor(ThreadDurableTimelineAnchor.Newest(limit = pageSize))
                } else {
                    null
                }
        if (timelinePage != null) {
            if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
            if (timelinePage.scope.scopeKind !in allowedScopeKinds) {
                diagnosticsLogger(
                    "thread_durable_last_known threadId=$channelId outcome=surface_mismatch " +
                        "surface=${routeIdentity.surfaceKind} scopeKind=${timelinePage.scope.scopeKind}"
                )
                return null
            }
            if (timelinePage.envelopes.isEmpty()) {
                if (focusedId != null && !fellBackToNewestForMissingAnchor) return null
                diagnosticsLogger(
                    "thread_durable_last_known threadId=$channelId outcome=empty_frame scopeKind=${timelinePage.scope.scopeKind}"
                )
                return SharedThreadDurableLastKnownResult(
                    payload =
                        routePayload.asRefreshEmpty(routePayload).copy(
                            durableLastKnown = true,
                            durableReachedOldest = timelinePage.reachesOldest,
                            durableHasOlderStored = false,
                            durableHasNewerStored = false,
                        ),
                    scope = timelinePage.scope,
                )
            }
            // First-principles monotonic cold open (Hands f8ac7fc2): when opening from Activity onto
            // a newly arrived loose realtime message (not inside a proven segment yet), include the
            // stored proven head segment strictly below it so Frame 1 renders full history + anchor
            // instead of flashing 1 -> 30 messages when the network refresh completes.
            val supplementedHeadPage =
                if (
                    unifiedMessageStoreEnabled &&
                    focusedId != null &&
                    !fellBackToNewestForMissingAnchor &&
                    !timelinePage.insideProvenSegment &&
                    timelinePage.envelopes.size < pageSize
                ) {
                    val anchorMinSeq = timelinePage.envelopes.minOf { it.fact.seq }
                    readTimelineFor(ThreadDurableTimelineAnchor.Newest(limit = pageSize))
                        ?.takeIf { headPage ->
                            headPage.scope.scopeKind in allowedScopeKinds &&
                                headPage.insideProvenSegment &&
                                headPage.envelopes.isNotEmpty() &&
                                headPage.envelopes.maxOf { it.fact.seq } < anchorMinSeq
                        }
                } else {
                    null
                }
            val effectiveEnvelopes =
                if (supplementedHeadPage != null) {
                    val combined = LinkedHashMap<String, build.raft.app.network.sync.CanonicalMessageEnvelopeV2>()
                    supplementedHeadPage.envelopes.forEach { combined[it.fact.id] = it }
                    timelinePage.envelopes.forEach { combined[it.fact.id] = it }
                    val sorted = combined.values.sortedBy { it.fact.seq }
                    val maxRenderCount = (pageSize + timelinePage.envelopes.size).coerceAtLeast(pageSize)
                    if (sorted.size > maxRenderCount) sorted.takeLast(maxRenderCount) else sorted
                } else {
                    timelinePage.envelopes
                }
            val messages =
                effectiveEnvelopes
                    .mapNotNull { envelope ->
                        envelope.toThreadMessageItem(
                            currentUserId = context.provenance.principalId,
                            diagnostics = diagnosticsLogger,
                        )?.withUnifiedLocalMemberFallback(
                            sourceSenderNameBlank = envelope.fact.senderName.isBlank(),
                            memberResolver = memberResolver,
                        )
                    }
                    .sortedByThreadTimeline()
            if (messages.isEmpty()) return null
            val effectiveHasOlderStored =
                if (supplementedHeadPage != null) {
                    false
                } else {
                    timelinePage.hasOlderStored
                }
            val effectiveReachesOldest =
                if (supplementedHeadPage != null) {
                    supplementedHeadPage.reachesOldest && !supplementedHeadPage.hasOlderStored
                } else {
                    timelinePage.reachesOldest
                }
            val canLoadMoreBefore = effectiveHasOlderStored || !effectiveReachesOldest
            val canLoadMoreAfter =
                if (focusedId != null && !fellBackToNewestForMissingAnchor) {
                    timelinePage.hasNewerStored || !timelinePage.reachesHead
                } else {
                    false
                }
            diagnosticsLogger(
                "thread_durable_last_known threadId=$channelId outcome=${if (focusedId != null && !fellBackToNewestForMissingAnchor) "anchored_frame" else "frame"} " +
                    "scopeKind=${timelinePage.scope.scopeKind} messages=${messages.size} " +
                    "latestSeq=${timelinePage.cursor.latestSeq} canLoadMoreBefore=$canLoadMoreBefore canLoadMoreAfter=$canLoadMoreAfter"
            )
            return SharedThreadDurableLastKnownResult(
                payload =
                    routePayload.copy(
                        status = "content",
                        backgroundRefreshing = false,
                        durableLastKnown = true,
                        messages = messages,
                        canLoadMoreBefore = canLoadMoreBefore,
                        durableReachedOldest = !canLoadMoreBefore,
                        durableHasOlderStored = effectiveHasOlderStored,
                        durableHasNewerStored =
                            if (focusedId != null && !fellBackToNewestForMissingAnchor) {
                                timelinePage.hasNewerStored
                            } else {
                                false
                            },
                        canLoadMoreAfter = canLoadMoreAfter,
                        olderMessagesStatus = "idle",
                        newerMessagesStatus = "idle",
                        errorCode = null,
                    ),
                scope = timelinePage.scope,
            )
        }
        if (reader.supportsTimelineReads || (focusedId != null && !allowNewestFallbackForMissingAnchor)) {
            return null
        }
        val frame =
            when (admission) {
                DurableScopeAdmission.TopLevel -> reader.read(partition, channelId)
                is DurableScopeAdmission.ReplyThread -> reader.readReplyThread(partition, channelId, admission.parent)
            } ?: return null
        // The disk read suspended; a sign-out / account switch in between must not let identity A's
        // rows act under identity B's route. Rendering is ALSO refused by the commit gate in start()
        // (`withCurrentReplyCacheProvenanceForLocalSend`), but `seedThreadAuthorProfiles` runs upstream of that
        // gate: without this check A's author profiles would be written into the process-wide
        // `serverMembersStore` before the frame is rejected. This line guards the write, not the display.
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        if (frame.scope.scopeKind !in allowedScopeKinds) {
            diagnosticsLogger(
                "thread_durable_last_known threadId=$channelId outcome=surface_mismatch " +
                    "surface=${routeIdentity.surfaceKind} scopeKind=${frame.scope.scopeKind}"
            )
            return null
        }
        if (frame.envelopes.isEmpty()) {
            // Task #1137: the channel was empty when last seen. Stand in with the ordinary empty
            // state (flagged as last-known) rather than falling through to "cannot load".
            diagnosticsLogger(
                "thread_durable_last_known threadId=$channelId outcome=empty_frame scopeKind=${frame.scope.scopeKind}"
            )
            return SharedThreadDurableLastKnownResult(
                payload = routePayload.asRefreshEmpty(routePayload).copy(durableLastKnown = true),
                scope = null,
            )
        }
        // Stand in with the newest page only, the same size the network's first page has: projecting,
        // laying out and drawing the whole stored scope (up to 500 facts) held the first frame behind a
        // loading state for over a second on a cold open (artin, Hands 2d15915b: 147 rows ⇒ ~1.3 s).
        val window = frame.windowEnvelopes()
        val shownEnvelopes = window.sortedByDescending { it.fact.seq }.take(pageSize)
        val messages =
            shownEnvelopes
                .mapNotNull { envelope ->
                    envelope.toThreadMessageItem(
                        currentUserId = context.provenance.principalId,
                        diagnostics = diagnosticsLogger,
                    )
                }
                .sortedByThreadTimeline()
        if (messages.isEmpty()) return null
        // Task #168 step 2b: older paging stays open while the window holds older facts than the ones
        // shown, or the window itself does not reach the channel's start (an online retry may still
        // fetch them). Loading older on the stand-in reads the window first (`durableOlderPageIfCurrent`).
        val hasOlderInWindow = window.size > shownEnvelopes.size
        val canLoadMoreBefore = hasOlderInWindow || !frame.cursor.hasLoadedOldest
        diagnosticsLogger(
            "thread_durable_last_known threadId=$channelId outcome=frame scopeKind=${frame.scope.scopeKind} " +
                "messages=${messages.size} stored=${frame.envelopes.size} latestSeq=${frame.cursor.latestSeq} " +
                "canLoadMoreBefore=$canLoadMoreBefore"
        )
        return SharedThreadDurableLastKnownResult(
            payload =
                routePayload.copy(
                    status = "content",
                    backgroundRefreshing = false,
                    durableLastKnown = true,
                    messages = messages,
                    canLoadMoreBefore = canLoadMoreBefore,
                    durableReachedOldest = !canLoadMoreBefore,
                    durableHasOlderStored = hasOlderInWindow,
                    durableHasNewerStored = false,
                    canLoadMoreAfter = false,
                    olderMessagesStatus = "idle",
                    newerMessagesStatus = "idle",
                    errorCode = null,
                ),
            scope = null,
        )
    }

    /**
     * Older page from the durable V2 timeline (Phase 2d / #proj-mobile:#388):
     * serves strictly from inside a proven contiguous SQLite segment (`insideProvenSegment == true`)
     * without bridging across unproven gaps into disconnected lower islands.
     */
    internal suspend fun durableOlderPageIfCurrent(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        beforeSeq: Long,
        expectedOwnerScopeId: String?,
        replyParent: ThreadDurableReplyParent? = null,
        allowLegacyStandIn: Boolean = false,
    ): SharedThreadDurableOlderPage? {
        val channelId = routeIdentity.timelineChannelId
        fun refuse(reason: String): SharedThreadDurableOlderPage? {
            diagnosticsLogger(
                "thread_durable_older_page threadId=${channelId.orEmpty()} served=0 reason=$reason beforeSeq=$beforeSeq"
            )
            return null
        }
        val reader = durableLastKnownReader ?: return refuse("no_reader")
        val ownerScopeId = context.provenance.threadPayloadOwnerScopeId
        if (ownerScopeId == null || ownerScopeId != expectedOwnerScopeId) return refuse("owner_changed")
        if (!routeIdentity.canRenderTimelineCandidates) return refuse("not_renderable")
        val admission =
            durableScopeAdmission(routeIdentity, replyParent)
                ?: return refuse(
                    if (routeIdentity.surfaceKind == RaftThreadSurfaceKind.ReplyThread) "no_reply_parent" else "not_top_level"
                )
        val allowedScopeKinds = routeIdentity.durableScopeKinds()
        if (channelId == null) return refuse("no_channel")
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return refuse("no_partition")
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return refuse("identity_changed")
        val pageSize = threadPageSize(partition.serverId)
        val timelineAnchor =
            ThreadDurableTimelineAnchor.Before(
                beforeSeq = beforeSeq,
                limit = pageSize,
            )
        return RaftStoreThreading.runOffStoreDispatcher {
            val timelinePage =
                when (admission) {
                    DurableScopeAdmission.TopLevel ->
                        reader.readTimeline(partition, channelId, timelineAnchor, touchUserAccess = false)
                    is DurableScopeAdmission.ReplyThread ->
                        reader.readReplyThreadTimeline(partition, channelId, admission.parent, timelineAnchor, touchUserAccess = false)
                }
            if (timelinePage != null) {
                if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return@runOffStoreDispatcher refuse("identity_changed")
                if (timelinePage.scope.scopeKind !in allowedScopeKinds) return@runOffStoreDispatcher refuse("surface_mismatch")
                if (!timelinePage.insideProvenSegment) return@runOffStoreDispatcher refuse("segment_edge")
                val messages =
                    timelinePage.envelopes.mapNotNull { envelope ->
                        envelope.toThreadMessageItem(
                            currentUserId = context.provenance.principalId,
                            diagnostics = diagnosticsLogger,
                        )
                    }.sortedByThreadTimeline()
                if (messages.isEmpty()) {
                    if (timelinePage.envelopes.isEmpty() && timelinePage.insideProvenSegment && timelinePage.reachesOldest) {
                        diagnosticsLogger(
                            "thread_durable_older_page threadId=$channelId served=0 reason=proven_reached_oldest " +
                                "beforeSeq=$beforeSeq scopeKind=${timelinePage.scope.scopeKind}"
                        )
                        return@runOffStoreDispatcher SharedThreadDurableOlderPage(
                            messages = emptyList(),
                            pageSize = pageSize,
                            canLoadMoreBefore = false,
                            reachedOldest = true,
                            hasOlderStored = false,
                            insideProvenSegment = true,
                            scope = timelinePage.scope,
                        )
                    }
                    return@runOffStoreDispatcher refuse(if (timelinePage.reachesOldest) "exhausted_at_oldest" else "exhausted")
                }
                val canLoadMoreBefore = timelinePage.hasOlderStored || !timelinePage.reachesOldest
                diagnosticsLogger(
                    "thread_durable_older_page threadId=$channelId served=${messages.size} reason=" +
                        (if (timelinePage.hasOlderStored) "more_stored" else if (timelinePage.reachesOldest) "reached_oldest" else "window_end") +
                        " beforeSeq=$beforeSeq canLoadMoreBefore=$canLoadMoreBefore scopeKind=${timelinePage.scope.scopeKind}"
                )
                return@runOffStoreDispatcher SharedThreadDurableOlderPage(
                    messages = messages,
                    pageSize = pageSize,
                    canLoadMoreBefore = canLoadMoreBefore,
                    reachedOldest = !canLoadMoreBefore,
                    hasOlderStored = timelinePage.hasOlderStored,
                    insideProvenSegment = timelinePage.insideProvenSegment,
                    scope = timelinePage.scope,
                )
            }
            if (reader.supportsTimelineReads) return@runOffStoreDispatcher refuse("no_frame")
            if (!allowLegacyStandIn) return@runOffStoreDispatcher refuse("no_timeline_reader")
            val page =
                when (admission) {
                    DurableScopeAdmission.TopLevel -> reader.readBefore(partition, channelId, beforeSeq, pageSize)
                    is DurableScopeAdmission.ReplyThread ->
                        reader.readReplyThreadBefore(partition, channelId, admission.parent, beforeSeq, pageSize)
                } ?: return@runOffStoreDispatcher refuse("no_frame")
            if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return@runOffStoreDispatcher refuse("identity_changed")
            if (page.scope.scopeKind !in allowedScopeKinds) return@runOffStoreDispatcher refuse("surface_mismatch")
            val messages =
                page.envelopes.mapNotNull { envelope ->
                    envelope.toThreadMessageItem(
                        currentUserId = context.provenance.principalId,
                        diagnostics = diagnosticsLogger,
                    )
                }.sortedByThreadTimeline()
            if (messages.isEmpty()) {
                return@runOffStoreDispatcher refuse(if (page.hasLoadedOldest) "exhausted_at_oldest" else "exhausted")
            }
            // More stored below this page ⇒ keep paging from disk; window exhausted but it does not reach
            // the channel's start ⇒ keep paging open for an online retry; otherwise this is the beginning.
            val canLoadMoreBefore = page.hasOlderStored || !page.hasLoadedOldest
            diagnosticsLogger(
                "thread_durable_older_page threadId=$channelId served=${messages.size} reason=" +
                    (if (page.hasOlderStored) "more_stored" else if (page.hasLoadedOldest) "reached_oldest" else "window_end") +
                    " beforeSeq=$beforeSeq canLoadMoreBefore=$canLoadMoreBefore scopeKind=${page.scope.scopeKind}"
            )
            SharedThreadDurableOlderPage(
                messages = messages,
                pageSize = pageSize,
                canLoadMoreBefore = canLoadMoreBefore,
                reachedOldest = !canLoadMoreBefore,
                hasOlderStored = page.hasOlderStored,
                insideProvenSegment = true,
            )
        }
    }

    /**
     * Newer page from the durable V2 timeline (Phase 2d / #proj-mobile:#388): symmetric mirror of
     * [durableOlderPageIfCurrent], serving strictly inside a proven contiguous SQLite segment.
     */
    internal suspend fun durableNewerPageIfCurrent(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        afterSeq: Long,
        expectedOwnerScopeId: String?,
        replyParent: ThreadDurableReplyParent? = null,
    ): SharedThreadDurableNewerPage? {
        val channelId = routeIdentity.timelineChannelId
        fun refuse(reason: String): SharedThreadDurableNewerPage? {
            diagnosticsLogger(
                "thread_durable_newer_page threadId=${channelId.orEmpty()} served=0 reason=$reason afterSeq=$afterSeq"
            )
            return null
        }
        val reader = durableLastKnownReader ?: return refuse("no_reader")
        val ownerScopeId = context.provenance.threadPayloadOwnerScopeId
        if (ownerScopeId == null || ownerScopeId != expectedOwnerScopeId) return refuse("owner_changed")
        if (!routeIdentity.canRenderTimelineCandidates) return refuse("not_renderable")
        val admission =
            durableScopeAdmission(routeIdentity, replyParent)
                ?: return refuse(
                    if (routeIdentity.surfaceKind == RaftThreadSurfaceKind.ReplyThread) "no_reply_parent" else "not_top_level"
                )
        val allowedScopeKinds = routeIdentity.durableScopeKinds()
        if (channelId == null) return refuse("no_channel")
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return refuse("no_partition")
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return refuse("identity_changed")
        val pageSize = threadPageSize(partition.serverId)
        val timelineAnchor =
            ThreadDurableTimelineAnchor.After(
                afterSeq = afterSeq,
                limit = pageSize,
            )
        return RaftStoreThreading.runOffStoreDispatcher {
            val timelinePage =
                when (admission) {
                    DurableScopeAdmission.TopLevel ->
                        reader.readTimeline(partition, channelId, timelineAnchor, touchUserAccess = false)
                    is DurableScopeAdmission.ReplyThread ->
                        reader.readReplyThreadTimeline(partition, channelId, admission.parent, timelineAnchor, touchUserAccess = false)
                } ?: return@runOffStoreDispatcher refuse("no_timeline_reader")
            if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return@runOffStoreDispatcher refuse("identity_changed")
            if (timelinePage.scope.scopeKind !in allowedScopeKinds) return@runOffStoreDispatcher refuse("surface_mismatch")
            if (!timelinePage.insideProvenSegment) return@runOffStoreDispatcher refuse("segment_edge")
            val messages =
                timelinePage.envelopes.mapNotNull { envelope ->
                    envelope.toThreadMessageItem(
                        currentUserId = context.provenance.principalId,
                        diagnostics = diagnosticsLogger,
                    )
                }.sortedByThreadTimeline()
            if (messages.isEmpty()) {
                // Unlike `reachesOldest` (history start is immutable), `reachesHead` only records that
                // highSeq was head when last verified. Online callers always fall through to the network
                // when no newer messages exist locally so server messages posted since then are never hidden.
                return@runOffStoreDispatcher refuse(if (timelinePage.reachesHead) "exhausted_at_head" else "exhausted")
            }
            diagnosticsLogger(
                "thread_durable_newer_page threadId=$channelId served=${messages.size} afterSeq=$afterSeq " +
                    "hasNewerStored=${timelinePage.hasNewerStored} scopeKind=${timelinePage.scope.scopeKind}"
            )
            SharedThreadDurableNewerPage(
                messages = messages,
                pageSize = pageSize,
                canLoadMoreAfter = true,
                reachedHead = timelinePage.reachesHead,
                hasNewerStored = timelinePage.hasNewerStored,
                insideProvenSegment = timelinePage.insideProvenSegment,
                scope = timelinePage.scope,
            )
        }
    }

    /**
     * Tenny rule 2: a background validation of [payload]'s conversation proved the account lost
     * access (see [isConversationAccessLost]). Evicts the in-memory timeline under the requesting
     * account's key and, when wired, the conversation's durable V2 window. The account fence is
     * the same as a write's: another account's cache is never touched.
     */
    internal suspend fun evictLostConversationAccess(
        payload: RaftThreadScreenPayload,
        expectedProvenance: ReplyCacheProvenance,
    ): Boolean {
        val threadId = payload.resolveThreadRouteIdentity().timelineChannelId ?: return false
        val ownerScopeId = expectedProvenance.threadPayloadOwnerScopeId ?: return false
        val sameAccount =
            synchronized(replyCacheProvenanceLock) {
                replyCacheProvenance.value?.isSameTimelineCacheAccount(expectedProvenance) == true
            }
        if (!sameAccount) return false
        payloadCache.evictConversation(expectedProvenance.serverId, threadId, ownerScopeId)
        val evictor = durableAccessEvictor ?: return true
        val partition =
            expectedProvenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return true
        try {
            RaftStoreThreading.runOffStoreDispatcher {
                evictor.evictConversation(partition, threadId)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            diagnosticsLogger(
                "thread_access_lost_durable_evict_failed server=${expectedProvenance.serverId} " +
                    "threadId=$threadId reason=${failure.message ?: failure::class.simpleName.orEmpty()}"
            )
        }
        return true
    }

    /**
     * Task #14b ("every authoritative page is persisted"): hand the reply page an Activity prewarm just
     * fetched to the durable V2 writer as the thread scope's window, so opening the thread later renders
     * `thread_durable_last_known` even after the in-memory prewarm was invalidated or the process restarted.
     * Same admission as [persistEnteredPageIfCurrent] for the prewarm's reply route (renderable reply
     * route with its typed parent, an owning partition, current provenance); additionally the page must be
     * the one the server resolved for exactly this thread. The parent named here is only the route's claim —
     * the writer has the server confirm it. Every refusal on this side logs one `canonical_v2_prewarm_page`
     * line; the writer logs its own.
     */
    internal suspend fun persistReplyThreadPrewarmPageIfCurrent(
        basePayload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
        resolvedThreadChannelId: String?,
        rawPage: RawMessagePage?,
        expectedCommitGeneration: Long,
        headEpochAtRequest: Long?,
        revAtRequest: Long?,
    ) {
        val loader = enteredScopeSnapshotLoader ?: return
        val threadChannelId = basePayload.streamChannelId.orEmpty()
        fun skip(reason: String) =
            diagnosticsLogger(
                "canonical_v2_prewarm_page server=${context.provenance.serverId} scope=$threadChannelId " +
                    "scopeKind=thread outcome=skipped reason=$reason facts=0"
            )
        if (rawPage == null) return skip("no_raw_page")
        if (resolvedThreadChannelId != threadChannelId) return skip("thread_mismatch")
        val routeIdentity = basePayload.resolveThreadRouteIdentity()
        if (!routeIdentity.canRenderTimelineCandidates || routeIdentity.timelineChannelId != threadChannelId) {
            return skip("not_renderable")
        }
        val replyParent =
            basePayload.durableReplyParentOrNull()
                ?: return skip("no_reply_parent")
        val admission =
            durableScopeAdmission(routeIdentity, replyParent) as? DurableScopeAdmission.ReplyThread
                ?: return skip("no_reply_parent")
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return skip("no_partition")
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return skip("identity_changed")
        RaftStoreThreading.runOffStoreDispatcher {
            loader.persistReplyThreadPrewarmPage(
                partition = partition,
                threadChannelId = threadChannelId,
                replyParent = admission.parent,
                rawMessages = rawPage.messages,
                requestedLimit = rawPage.requestedLimit,
                expectedCommitGeneration = expectedCommitGeneration,
                messageWindow = rawPage.messageWindow,
                historyLimited = rawPage.historyLimited,
                requestHeadEpoch = headEpochAtRequest,
                revAtRequest = revAtRequest,
            ) { isCurrentReplyCacheProvenanceForLocalSend(context.provenance) }
        }
    }

    /**
     * Unified Message Sync Engine Phase 2a: opens a reactive local projection stream for the active
     * conversation scope (and for a reply thread, also watches updates to its parent message).
     * Strictly gated on `mobile_unified_message_store_v0`: returns `null` when disabled.
     */
    internal fun observeUnifiedScopeProjectionIfCurrent(
        routePayload: RaftThreadScreenPayload,
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
    ): Flow<UnifiedScopeProjection>? {
        if (!isUnifiedMessageStoreEnabled(context.provenance.serverId)) return null
        val observer = durableLastKnownReader?.scopeObserver ?: return null
        if (!routeIdentity.canRenderTimelineCandidates) return null
        val admission = durableScopeAdmission(routeIdentity, routePayload.durableReplyParentOrNull()) ?: return null
        val channelId = routeIdentity.timelineChannelId ?: return null
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        val allowedScopeKinds = routeIdentity.durableScopeKinds()
        val fallbackScopeKind =
            when (routeIdentity.surfaceKind) {
                RaftThreadSurfaceKind.ReplyThread -> "thread"
                RaftThreadSurfaceKind.DirectMessage -> "dm"
                else -> "channel"
            }
        val parentWatch =
            (admission as? DurableScopeAdmission.ReplyThread)?.parent?.let { parent ->
                MessageSyncParentWatch(
                    parentChannelId = parent.parentChannelId,
                    parentMessageId = parent.rootMessageId,
                )
            }
        val historyLimited = RaftHiddenHistoryStore.byChannel.value.containsKey(channelId)
        return observer.observeConversationProjection(
            partition = partition,
            scopeId = channelId,
            allowedScopeKinds = allowedScopeKinds,
            fallbackScopeKind = fallbackScopeKind,
            unifiedMessageStoreEnabled = true,
            parentWatch = parentWatch,
            historyLimited = historyLimited,
            dbDispatcher = durableDbDispatcher,
            isSessionCurrent = { isCurrentReplyCacheProvenanceForLocalSend(context.provenance) },
            // SharedThreadStore.watchUnifiedScopeProjection drops initial baseline emissions
            // (`lastChangeReason == null && !evicted`) because startRoute already loaded the
            // first-frame payload; skip the redundant full SQLite snapshot read on route open.
            emitInitialSnapshot = false,
        )
    }

    /**
     * Unified Message Sync Engine Phase 2a: consults `:message-sync-core`'s [planScopeGapFetch]
     * against the scope's proven SQLite segments to decide whether an older/newer page or anchor
     * jump is already covered locally. Strictly gated on `mobile_unified_message_store_v0`: returns
     * `null` when disabled so the legacy OFF path is completely untouched.
     */
    internal suspend fun planUnifiedScopeGapFetchIfCurrent(
        routePayload: RaftThreadScreenPayload,
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        request: ViewportGapRequest,
        hasPendingNewerHint: Boolean = false,
    ): ScopeGapFetchPlan? {
        if (!isUnifiedMessageStoreEnabled(context.provenance.serverId)) return null
        val reader = durableLastKnownReader ?: return null
        if (!routeIdentity.canRenderTimelineCandidates) return null
        if (durableScopeAdmission(routeIdentity, routePayload.durableReplyParentOrNull()) == null) return null
        val channelId = routeIdentity.timelineChannelId ?: return null
        val partition =
            context.provenance.durableMessagePartitionOrNull(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
                ?: return null
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        val allowedScopeKinds = routeIdentity.durableScopeKinds()
        val (rawSegments, latestStoredSeq) =
            withContext(durableDbDispatcher) {
                val segs = reader.readSegments(partition, channelId, allowedScopeKinds)
                val latest =
                    if (request is ViewportGapRequest.Newer) {
                        reader.readLatestStoredSeq(partition, channelId, allowedScopeKinds)
                    } else {
                        null
                    }
                segs to latest
            }
        if (!isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        val syncSegments =
            rawSegments.map { segment ->
                SyncMessageSegment(
                    lowSeq = segment.lowSeq,
                    highSeq = segment.highSeq,
                    reachesOldest = segment.reachesOldest,
                    headAtVerify = segment.headAtVerify,
                )
            }
        val historyLimited = RaftHiddenHistoryStore.byChannel.value.containsKey(channelId)
        val effectiveNewerHint =
            hasPendingNewerHint ||
                (request is ViewportGapRequest.Newer && latestStoredSeq != null && latestStoredSeq > request.newestLoadedSeq)
        return planScopeGapFetch(
            ScopeGapPlanInput(
                segments = syncSegments,
                request = request,
                localCanonicalCount = routePayload.messages.count { !it.activityPreviewSeed },
                localPreviewCount = routePayload.messages.count { it.activityPreviewSeed },
                historyLimited = historyLimited,
                hasPendingNewerHint = effectiveNewerHint,
            ),
        )
    }
}
