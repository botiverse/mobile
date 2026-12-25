package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProducerContext
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesSyncHost

/**
 * Result of hydrating a locally read durable timeline slice through the single canonical
 * reply-preview pipeline ([ThreadLocalReplyPreviewHydrator.hydrateDurableSlice]).
 */
internal data class LocalReplyPreviewHydrationResult(
    val payload: RaftThreadScreenPayload,
    val synthesizedFromLocalChildThreadIds: Set<String> = emptySet(),
    val authoritativeReplyParentIds: Set<String> = emptySet(),
)

/**
 * Same hydration result for a durable older/newer page's message list ([ThreadPaging] and
 * [ThreadRealtimeGapRecovery]).
 */
internal data class LocalPageReplyPreviewHydrationResult(
    val messages: List<RaftThreadMessageItem>,
    val synthesizedFromLocalChildThreadIds: Set<String> = emptySet(),
    val authoritativeReplyParentIds: Set<String> = emptySet(),
)

internal fun RaftThreadScreenPayload.hasReplyEnrichmentCandidates(): Boolean =
    originMessage?.let { it.replyCount > 0 || !it.threadChannelId.isNullOrBlank() } == true ||
        messages.any { it.replyCount > 0 || !it.threadChannelId.isNullOrBlank() }

/**
 * True when a top-level timeline (or its [scopedMessageIds] subset, for locally paged older/newer
 * slices) still has a reply parent whose inline reply preview is missing or behind its committed
 * `replyCount` (checked after `applyReplyCountFacts` and `readStateProjection.project(...)`), or
 * when an unread-pill jump target still lacks authoritative / unread metadata.
 *
 * Used across all locally served online timeline paths (durable anchor jumps and local older/newer
 * paging) so no local read path can leave a parent message stuck without inline reply previews
 * while preserving zero-RTT rendering when local previews are already complete.
 */
internal fun RaftThreadScreenPayload.hasMissingOrBehindInlineReplies(
    scopedMessageIds: Set<String>? = null,
    unreadJumpTargetMessageId: String? = null,
    synthesizedFromLocalChildThreadIds: Set<String> = emptySet(),
    authoritativeReplyParentIds: Set<String> = emptySet(),
): Boolean {
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) return false
    return messages.any { message ->
        if (scopedMessageIds != null && message.id !in scopedMessageIds) return@any false
        if (message.hasLocalSendState()) return@any false
        val isUnreadTarget = unreadJumpTargetMessageId != null && message.id == unreadJumpTargetMessageId
        val expectsReplies = message.replyCount > 0 || isUnreadTarget
        if (!expectsReplies) return@any false
        val inline = message.inlineReplies
        if (inline == null || inline.replies.isEmpty() || inline.replyCount < message.replyCount) {
            return@any true
        }
        if (isUnreadTarget && (message.id !in authoritativeReplyParentIds || message.unreadReplyCount <= 0)) {
            return@any true
        }
        if (message.id in synthesizedFromLocalChildThreadIds) {
            val newestReplySeq = inline.replies.fold(inline.snapshotSeq) { newest, reply -> maxOf(newest, reply.seq) }
            val expectedPreviewCount = minOf(message.replyCount, InlineThreadReplyPreviewLimit)
            if (
                message.unreadReplyCount > 0 ||
                inline.replies.size < expectedPreviewCount ||
                newestReplySeq < message.replyCount.toLong()
            ) {
                return@any true
            }
        }
        false
    }
}

/**
 * Single canonical local reply-preview hydration pipeline for every durable SQLite timeline read
 * path in [SharedThreadStore]:
 * 1. Cold / warm open durable first frame (visible + offscreen slices)
 * 2. Mid-channel durable jump islands
 * 3. Local older paging ([ThreadPaging])
 * 4. Local newer paging ([ThreadRealtimeGapRecovery])
 *
 * Every durable read goes through the exact same sequence:
 * 1. Lift fresher reply counts & threadChannelIds via `applyReplyCountFacts` + known thread IDs.
 * 2. Seed disk reply windows and read already-owned in-memory accepted projections via
 *    [ThreadRepliesSyncHost.seedAndReadAcceptedWindows] (never dropping scopes when `seeded == 0`,
 *    and preserving authoritative deletion-lowered counts when `!fromLocalCache`).
 * 3. Enrich missing/behind inline reply previews from local unified child-thread scopes when
 *    `mobile_unified_message_store_v0` is enabled.
 */
internal class ThreadLocalReplyPreviewHydrator(
    private val dataSource: SharedThreadDataSource,
    private val threadRepliesSyncHost: ThreadRepliesSyncHost,
    private val captureThreadRepliesPageIdentity: (RaftThreadScreenPayload, ReplyCacheProducerContext) -> ThreadRepliesPageIdentity?,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
) {
    /**
     * Warms recent cached reply windows for [routePayload] into [threadRepliesSyncHost] and returns
     * accepted projections (used on cold-open paths that did not publish a durable frame yet).
     */
    suspend fun seedRecentWindowsIfCurrent(
        routePayload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
        parentMessageIds: Collection<String> = emptyList(),
    ): Map<String, ThreadRepliesAcceptedProjection> {
        val page = captureThreadRepliesPageIdentity(routePayload, context) ?: return emptyMap()
        val windows = dataSource.cachedReplyWindowsIfCurrent(page, context, parentMessageIds)
        dataSource.seedLocalCacheReplyWindowsIfCurrent(page, context.provenance, windows)
        val result = threadRepliesSyncHost.seedAndReadAcceptedWindows(page, windows, parentMessageIds)
        diagnosticsLogger?.invoke(
            "thread_reply_windows_seed threadId=${routePayload.sourceThreadId.orEmpty()} " +
                "cached=${windows.size} seeded=${result.seededCount} projected=${result.projections.size}"
        )
        return result.projections
    }

    /**
     * Hydrates a durable timeline [slice] with reply-count facts, accepted disk/in-memory reply
     * windows, and local unified child-thread inline replies.
     *
     * Returns `null` when [isStillCurrent] becomes false or the reply-cache provenance rotates
     * while suspended on disk reads.
     */
    suspend fun hydrateDurableSlice(
        routePayload: RaftThreadScreenPayload,
        slice: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
        includeRecentPageWindows: Boolean,
        extraParentIds: Set<String> = emptySet(),
        knownThreadIdByParentId: Map<String, String> = emptyMap(),
        unifiedMessageStoreEnabled: Boolean = dataSource.isUnifiedMessageStoreEnabledFor(context.provenance.serverId),
        isStillCurrent: () -> Boolean = { true },
    ): LocalReplyPreviewHydrationResult? {
        if (!isStillCurrent() || !dataSource.isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        if (routePayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
            return LocalReplyPreviewHydrationResult(payload = slice)
        }
        val sliceWithLedgerFacts =
            routePayload.cacheThreadId()?.let { cacheThreadId ->
                dataSource.applyReplyCountFacts(
                    threadId = cacheThreadId,
                    expected = context.provenance,
                    payload = slice,
                ) ?: return null
            } ?: slice
        val preparedSlice =
            if (knownThreadIdByParentId.isEmpty()) {
                sliceWithLedgerFacts
            } else {
                val patchedMessages =
                    sliceWithLedgerFacts.messages.map { msg ->
                        val knownThreadId = knownThreadIdByParentId[msg.id]
                        if (knownThreadId != null && msg.threadChannelId.isNullOrBlank()) {
                            msg.copy(threadChannelId = knownThreadId)
                        } else {
                            msg
                        }
                    }
                if (patchedMessages == sliceWithLedgerFacts.messages) {
                    sliceWithLedgerFacts
                } else {
                    sliceWithLedgerFacts.copy(messages = patchedMessages)
                }
            }
        val parentIds =
            buildSet {
                addAll(preparedSlice.messages.replyParentIdsForStoredSummaries())
                preparedSlice.messages.forEach { msg ->
                    if (!msg.hasLocalSendState() && msg.id.isNotBlank() && !msg.threadChannelId.isNullOrBlank()) {
                        add(msg.id)
                    }
                }
                if (extraParentIds.isNotEmpty()) {
                    preparedSlice.messages.forEach { msg ->
                        if (!msg.hasLocalSendState() && msg.id in extraParentIds) {
                            add(msg.id)
                        }
                    }
                }
            }
        val page = captureThreadRepliesPageIdentity(routePayload, context)
        val projections =
            if (parentIds.isNotEmpty()) {
                if (page == null) {
                    emptyMap()
                } else if (includeRecentPageWindows) {
                    val windows = dataSource.cachedReplyWindowsIfCurrent(page, context, parentIds)
                    dataSource.seedLocalCacheReplyWindowsIfCurrent(page, context.provenance, windows)
                    val result = threadRepliesSyncHost.seedAndReadAcceptedWindows(page, windows, parentIds)
                    diagnosticsLogger?.invoke(
                        "thread_reply_windows_seed threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "cached=${windows.size} seeded=${result.seededCount} projected=${result.projections.size}"
                    )
                    result.projections
                } else {
                    val windows = dataSource.storedReplyWindowsForParentsIfCurrent(page, context, parentIds)
                    dataSource.seedLocalCacheReplyWindowsIfCurrent(page, context.provenance, windows)
                    val result = threadRepliesSyncHost.seedAndReadAcceptedWindows(page, windows, parentIds)
                    diagnosticsLogger?.invoke(
                        "thread_durable_page_reply_summaries threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "parents=${parentIds.size} stored=${windows.size} projected=${result.projections.size}"
                    )
                    result.projections
                }
            } else {
                emptyMap()
            }
        if (!isStillCurrent() || !dataSource.isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        val withSeeded = preparedSlice.withSeededReplyWindows(projections)
        val withReplies =
            if (unifiedMessageStoreEnabled && withSeeded.hasReplyEnrichmentCandidates()) {
                dataSource.enrichUnifiedInlineRepliesIfCurrent(withSeeded, context)
            } else {
                withSeeded
            }
        if (!isStillCurrent() || !dataSource.isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        val synthesizedFromLocalChildThreadIds =
            if (withReplies === withSeeded) {
                emptySet()
            } else {
                val beforeById = withSeeded.messages.associateBy { it.id }
                buildSet {
                    withReplies.messages.forEach { msg ->
                        if (msg.inlineReplies != null && msg.inlineReplies != beforeById[msg.id]?.inlineReplies) {
                            add(msg.id)
                            val threadId = msg.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
                            if (page != null && threadId != null) {
                                dataSource.seedLocalChildSynthesizedRepliesIfCurrent(
                                    page = page,
                                    expectedProvenance = context.provenance,
                                    parentMessageId = msg.id,
                                    threadChannelId = threadId,
                                    model = msg.inlineReplies,
                                )
                            }
                        }
                    }
                }
            }
        val authoritativeReplyParentIds =
            buildSet {
                projections.forEach { (parentId, projection) ->
                    if (!projection.fromLocalCache && projection.model.replies.isNotEmpty()) {
                        add(parentId)
                    }
                }
            }
        return LocalReplyPreviewHydrationResult(
            payload = withReplies,
            synthesizedFromLocalChildThreadIds = synthesizedFromLocalChildThreadIds,
            authoritativeReplyParentIds = authoritativeReplyParentIds,
        )
    }

    /**
     * Hydrates a durable older or newer page's [messages] through the exact same [hydrateDurableSlice]
     * pipeline so local paging never diverges from cold open or mid-channel jumps.
     */
    suspend fun hydrateDurablePageMessages(
        routePayload: RaftThreadScreenPayload,
        messages: List<RaftThreadMessageItem>,
        context: ReplyCacheProducerContext,
        unifiedMessageStoreEnabled: Boolean = dataSource.isUnifiedMessageStoreEnabledFor(context.provenance.serverId),
        isStillCurrent: () -> Boolean = { true },
    ): LocalPageReplyPreviewHydrationResult? {
        if (!isStillCurrent() || !dataSource.isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) return null
        if (routePayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread || messages.isEmpty()) {
            return LocalPageReplyPreviewHydrationResult(messages = messages)
        }
        val pageSlice = routePayload.copy(messages = messages, originMessage = null)
        val result =
            hydrateDurableSlice(
                routePayload = routePayload,
                slice = pageSlice,
                context = context,
                includeRecentPageWindows = false,
                unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
                isStillCurrent = isStillCurrent,
            ) ?: return null
        return LocalPageReplyPreviewHydrationResult(
            messages = result.payload.messages,
            synthesizedFromLocalChildThreadIds = result.synthesizedFromLocalChildThreadIds,
            authoritativeReplyParentIds = result.authoritativeReplyParentIds,
        )
    }
}
