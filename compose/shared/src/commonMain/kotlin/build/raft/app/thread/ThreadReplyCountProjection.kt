package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProvenance
import build.raft.app.SharedThreadReplyCountFact
import build.raft.app.data.ThreadReplySummariesSnapshot
import build.raft.app.get
import build.raft.app.isCurrentOrSuccessorForLocalSend
import build.raft.app.messages
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SyncCoreThreadRepliesStore
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadRepliesSyncWindowProducer
import build.raft.app.threadPayloadOwnerScopeId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.TimeSource

/**
 * The reply-count projection of [SharedThreadDataSource] (reply-count fact writes, `thread:updated`
 * and the sender's own reply landing on the parent conversation's cached payload), moved out of it
 * unchanged; the data source forwards to it. Takes the lock owned by [ThreadReplyCacheProvenanceOwner]
 * at the same points as before and holds no state of its own.
 */
internal class ThreadReplyCountProjection(
    private val provenanceOwner: ThreadReplyCacheProvenanceOwner,
    private val payloadCache: SharedThreadPayloadStore,
    private val recordReplyWindows: (Collection<ThreadRepliesAcceptedProjection>) -> Unit,
    private val foldLiveReplyWindow: (ThreadRepliesScopeIdentity, ReplyPreview, Int) -> Unit = { _, _, _ -> },
    private val mirrorOffPageThreadUpdated: (ThreadRepliesPageIdentity, ThreadUpdated, Boolean) -> Unit = { _, _, _ -> },
    private val ingestConfirmedLocalReply: (ReplyCacheProvenance, ThreadRepliesPageIdentity, String, String, ReplyPreview, Int) -> Unit = { _, _, _, _, _, _ -> },
) {
    private val replyCacheProvenanceLock: SynchronizedObject get() = provenanceOwner.replyCacheProvenanceLock
    private val replyCacheProvenance: StateFlow<ReplyCacheProvenance?> get() = provenanceOwner.replyCacheProvenanceState

    private fun currentReplyCacheProvenance(): ReplyCacheProvenance? = provenanceOwner.currentReplyCacheProvenance()

    /**
     * Linearizes the matching Store publication and reply-count fact write under
     * the same exact owner. `null` means owner rejection; `false` means the Store
     * declined a stale route; `true` means the owner-bound commit was admitted.
     */
    fun cacheReplyCountProjection(
        threadId: String,
        snapshot: ThreadReplySummariesSnapshot,
        observedAt: TimeSource.Monotonic.ValueTimeMark,
        serverId: String,
        principalId: String,
        expectedProvenance: ReplyCacheProvenance,
        commit: () -> Boolean,
    ): Boolean? {
        // The caller supplies the instant the canonical summaries request was
        // issued; the response reflects the server-side snapshot at request
        // time, so facts newer than that mark must not be overwritten.
        val facts =
            snapshot.threads.mapNotNull { summary ->
                val parentMessageId = summary.parentMessageId?.value ?: return@mapNotNull null
                parentMessageId to
                    SharedThreadReplyCountFact(
                        threadChannelId = (summary.threadChannelId ?: summary.channelId).value,
                        replyCount = summary.replyCount,
                        observedAt = observedAt
                    )
            }
        if (serverId != expectedProvenance.serverId || principalId != expectedProvenance.principalId) {
            return null
        }
        return synchronized(replyCacheProvenanceLock) {
            if (replyCacheProvenance.value?.isCurrentOrSuccessorForLocalSend(expectedProvenance) != true) {
                return@synchronized null
            }
            if (!commit()) return@synchronized false
            if (facts.isNotEmpty()) {
                payloadCache.recordReplyCountFacts(
                    serverId = serverId,
                    threadId = threadId,
                    environmentId = expectedProvenance.environmentId,
                    principalId = principalId,
                    facts = facts
                )
            }
            true
        }
    }

    internal data class AuthoritativeReplyCountFactsOutcome(
        val provenanceCurrent: Boolean,
        val supersededByNewerReplyCount: Map<String, Int> = emptyMap(),
    )

    /**
     * Records authoritative reply-count facts (restricted to `snapshot.channelSummaryParentIds`
     * when authoritative, plus zero-reply reconciliations for requested parents omitted by the
     * server) under [expectedProvenance] at [observedAt]. Returns which parents were superseded
     * by a newer realtime observation (`existing.observedAt > observedAt`) so callers avoid
     * resurrecting live delete-to-zero threads or clobbering newer live unread counts.
     */
    fun recordAuthoritativeReplyCountFactsIfCurrent(
        threadId: String,
        snapshot: ThreadReplySummariesSnapshot,
        omittedZeroReplyParents: List<Pair<String, String?>>,
        observedAt: TimeSource.Monotonic.ValueTimeMark,
        expectedProvenance: ReplyCacheProvenance,
    ): AuthoritativeReplyCountFactsOutcome {
        val allowedParents =
            if (snapshot.channelSummariesAuthoritative) {
                snapshot.channelSummaryParentIds
            } else {
                null
            }
        val summaryFacts =
            snapshot.threads.mapNotNull { summary ->
                val parentMessageId =
                    summary.parentMessageId?.value?.trim()?.takeIf(String::isNotEmpty)
                        ?: return@mapNotNull null
                if (allowedParents != null && parentMessageId !in allowedParents) {
                    return@mapNotNull null
                }
                parentMessageId to
                    SharedThreadReplyCountFact(
                        threadChannelId = (summary.threadChannelId ?: summary.channelId).value,
                        replyCount = summary.replyCount.coerceAtLeast(0),
                        observedAt = observedAt,
                    )
            }
        val zeroFacts =
            omittedZeroReplyParents.mapNotNull { (parentMessageId, threadChannelId) ->
                val cleanParentId = parentMessageId.trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
                cleanParentId to
                    SharedThreadReplyCountFact(
                        threadChannelId = threadChannelId?.trim()?.takeIf(String::isNotEmpty),
                        replyCount = 0,
                        observedAt = observedAt,
                    )
            }
        val facts = summaryFacts + zeroFacts
        return synchronized(replyCacheProvenanceLock) {
            if (replyCacheProvenance.value?.isCurrentOrSuccessorForLocalSend(expectedProvenance) != true) {
                return@synchronized AuthoritativeReplyCountFactsOutcome(provenanceCurrent = false)
            }
            val superseded =
                if (facts.isNotEmpty()) {
                    payloadCache.recordReplyCountFactsReturningSuperseded(
                        serverId = expectedProvenance.serverId,
                        threadId = threadId,
                        environmentId = expectedProvenance.environmentId,
                        principalId = expectedProvenance.principalId,
                        facts = facts,
                    )
                } else {
                    emptyMap()
                }
            AuthoritativeReplyCountFactsOutcome(
                provenanceCurrent = true,
                supersededByNewerReplyCount = superseded,
            )
        }
    }

    /**
     * Best-effort reply-count fact write for a realtime [ThreadUpdated] event.
     * Keeps the fact ledger fresh so a later canonical reprojection cannot
     * clobber a newer realtime reply count. Silently no-ops when the
     * provenance is unavailable or rotates mid-call.
     */
    fun recordReplyCountRealtimeFact(
        threadId: String,
        parentMessageId: String,
        fact: SharedThreadReplyCountFact,
    ) {
        val provenance = currentReplyCacheProvenance() ?: return
        synchronized(replyCacheProvenanceLock) {
            if (replyCacheProvenance.value?.isCurrentOrSuccessorForLocalSend(provenance) != true) return@synchronized
            payloadCache.recordReplyCountFacts(
                serverId = provenance.serverId,
                threadId = threadId,
                environmentId = provenance.environmentId,
                principalId = provenance.principalId,
                facts = listOf(parentMessageId to fact)
            )
        }
    }

    /**
     * Hands bc6e392e: a [ThreadUpdated] whose parent lives in another conversation than the open
     * page (the server sends DM / private parents to `user:<id>`, so it reaches whichever page is in
     * the foreground). The open page's own handling keys its facts by the open page, so the parent's
     * conversation kept its old reply count and preview until a refetch.
     *
     * This lands the event on the parent's own conversation, named by the reply-window envelope's
     * `parentScopeId` (server: `parentMsgForThread.channelId`): the reply-count fact is recorded
     * under it, and its cached payload is patched in place at the current freshness generation.
     * Returns `null` when the event names no other conversation of the current server (the open
     * page owns it), otherwise whether a cached payload was patched.
     */
    internal fun applyThreadUpdatedToParentConversation(
        event: ThreadUpdated,
        openPageThreadId: String?,
    ): Boolean? {
        val envelope = event.syncCoreReplyWindow ?: return null
        val parentScopeId = envelope.parentScopeId.trim().takeIf { it.isNotBlank() } ?: return null
        if (parentScopeId == openPageThreadId) return null
        if (envelope.rootMessageId != event.parentMessageId.value) return null
        val provenance = currentReplyCacheProvenance() ?: return null
        if (envelope.parentScopeServerId != provenance.serverId) return null
        val parentMessageId = event.parentMessageId.value
        val observedAt = TimeSource.Monotonic.markNow()
        val latestReply =
            event.latestReply?.takeIf { envelope.producer == ThreadRepliesSyncWindowProducer }
        val durableScopeIdentity =
            if (latestReply != null) {
                ThreadRepliesScopeIdentity(
                    page =
                        ThreadRepliesPageIdentity(
                            serverId = provenance.serverId,
                            principalId = provenance.principalId,
                            parentScopeKind = envelope.parentScopeKind,
                            parentScopeId = parentScopeId,
                        ),
                    parentMessageId = parentMessageId,
                    threadChannelId = event.threadChannelId.value,
                ).takeIf(ThreadRepliesScopeIdentity::isValid)
            } else {
                null
            }
        var acceptedWindow: ThreadRepliesAcceptedProjection? = null
        val patched =
            synchronized(replyCacheProvenanceLock) {
                if (replyCacheProvenance.value?.isCurrentOrSuccessorForLocalSend(provenance) != true) {
                    return@synchronized false
                }
                payloadCache.recordReplyCountFacts(
                    serverId = provenance.serverId,
                    threadId = parentScopeId,
                    environmentId = provenance.environmentId,
                    principalId = provenance.principalId,
                    facts =
                        listOf(
                            parentMessageId to
                                SharedThreadReplyCountFact(
                                    threadChannelId = event.threadChannelId.value,
                                    replyCount = event.replyCount,
                                    observedAt = observedAt,
                                )
                        ),
                )
                val ownerScopeId = provenance.threadPayloadOwnerScopeId ?: return@synchronized false
                val generation = payloadCache.captureGeneration(provenance.serverId, parentScopeId, ownerScopeId)
                val cached =
                    payloadCache.get(
                        provenance.serverId,
                        parentScopeId,
                        provenance.environmentId,
                        provenance.principalId,
                        ownerScopeId,
                    ) ?: return@synchronized false
                val next = cached.withOffPageThreadUpdated(event)
                if (next == cached) return@synchronized false
                if (!payloadCache.putIfCurrent(generation, next, ownerScopeId)) return@synchronized false
                val before = (cached.messages + listOfNotNull(cached.originMessage)).firstOrNull { it.id == parentMessageId }
                val after = (next.messages + listOfNotNull(next.originMessage)).firstOrNull { it.id == parentMessageId }
                val model = after?.inlineReplies
                if (model != null && before?.inlineReplies?.replies?.isNotEmpty() == true) {
                    acceptedWindow =
                        ThreadRepliesAcceptedProjection(
                            identity =
                                ThreadRepliesScopeIdentity(
                                    page =
                                        ThreadRepliesPageIdentity(
                                            serverId = provenance.serverId,
                                            principalId = provenance.principalId,
                                            parentScopeKind = envelope.parentScopeKind,
                                            parentScopeId = parentScopeId,
                                        ),
                                    parentMessageId = parentMessageId,
                                    threadChannelId = event.threadChannelId.value,
                                ),
                            model = model,
                            revision = 0L,
                        )
                }
                true
            }
        // Always fold into the durable reply-window cache monotonically (even on first reply or
        // when the parent channel was not in memory: cachePatched=false), so reopening the parent
        // channel renders the expanded inline thread on Frame 1 without waiting for reply-summaries.
        if (acceptedWindow != null) {
            acceptedWindow.takeIf { it.identity.isValid() }?.let { recordReplyWindows(listOf(it)) }
            durableScopeIdentity?.let { id ->
                mirrorOffPageThreadUpdated(id.page, event, false)
            }
        } else if (durableScopeIdentity != null && latestReply != null) {
            foldLiveReplyWindow(durableScopeIdentity, latestReply, event.replyCount)
            mirrorOffPageThreadUpdated(durableScopeIdentity.page, event, false)
        }
        return patched
    }

    /**
     * #proj-mobile #120 / #wg-mobile-sync #88: the sender's own reply, confirmed by the send's HTTP
     * answer, lands on the parent conversation's cached payload (reply count, inline preview) the way
     * web's thread panel updates the parent summary when a send resolves. Until now the parent only
     * moved on `thread:updated`; a joint channel's frame is fanned out per server projection to that
     * server's `channel:<local parent>` room, and mobile holds a socket for the current server only,
     * so a reply sent from a window whose server is not the socket's (or whose projection frame never
     * reached it) left the parent's reply count and preview stale.
     *
     * Keyed by the reply page's own parent channel under [provenance] (the server that page belongs to),
     * not by the realtime envelope. [replyCountAtLeast] is what the reply page itself proves; the
     * parent's count also grows by one when its inline window shows this reply is newer than anything
     * it has counted. A later `thread:updated` still overwrites with the server's total.
     */
    internal fun applySentReplyToParentConversation(
        provenance: ReplyCacheProvenance,
        parentScopeId: String,
        parentMessageId: String,
        threadChannelId: String,
        reply: ReplyPreview,
        replyCountAtLeast: Int,
        parentScopeKind: String? = null,
    ): Boolean {
        var resolvedProvenance: ReplyCacheProvenance? = null
        var resolvedReplyCountAtLeast = replyCountAtLeast
        var cachedScopeKind: String? = null
        val patched =
            synchronized(replyCacheProvenanceLock) {
                if (replyCacheProvenance.value?.isCurrentOrSuccessorForLocalSend(provenance) != true) {
                    return@synchronized false
                }
                val current = replyCacheProvenance.value ?: return@synchronized false
                resolvedProvenance = current
                val ownerScopeId = current.threadPayloadOwnerScopeId ?: return@synchronized false
                val generation = payloadCache.captureGeneration(current.serverId, parentScopeId, ownerScopeId)
                val cached =
                    payloadCache.get(
                        current.serverId,
                        parentScopeId,
                        current.environmentId,
                        current.principalId,
                        ownerScopeId,
                    ) ?: return@synchronized false
                cachedScopeKind =
                    (
                        if (cached.surfaceKind == RaftThreadSurfaceKind.DirectMessage) {
                            cached.surfaceKind
                        } else {
                            cached.channelKind.ifBlank { cached.surfaceKind }
                        }
                    ).toThreadRepliesParentScopeKind()
                val next = cached.withSentReplyOnParent(parentMessageId, threadChannelId, reply, replyCountAtLeast)
                if (next == cached) return@synchronized false
                if (!payloadCache.putIfCurrent(generation, next, ownerScopeId)) return@synchronized false
                // The cache read re-applies reply-count facts; record the new total as the newest one so an
                // older summary/realtime fact cannot pull the parent back to its pre-send count.
                val nextParent = (next.messages + listOfNotNull(next.originMessage)).firstOrNull { it.id == parentMessageId }
                if (nextParent != null) {
                    resolvedReplyCountAtLeast = maxOf(resolvedReplyCountAtLeast, nextParent.replyCount)
                    payloadCache.recordReplyCountFacts(
                        serverId = current.serverId,
                        threadId = parentScopeId,
                        environmentId = current.environmentId,
                        principalId = current.principalId,
                        facts =
                            listOf(
                                parentMessageId to
                                    SharedThreadReplyCountFact(
                                        threadChannelId = nextParent.threadChannelId ?: threadChannelId,
                                        replyCount = nextParent.replyCount,
                                        observedAt = TimeSource.Monotonic.markNow(),
                                    )
                            ),
                    )
                }
                true
            }
        val activeProvenance = resolvedProvenance
        val cleanScopeKind = (cachedScopeKind ?: parentScopeKind)?.trim()?.takeIf { it.isNotEmpty() }
        if (activeProvenance != null && cleanScopeKind != null) {
            val page =
                ThreadRepliesPageIdentity(
                    serverId = activeProvenance.serverId,
                    principalId = activeProvenance.principalId,
                    parentScopeKind = cleanScopeKind,
                    parentScopeId = parentScopeId,
                ).takeIf(ThreadRepliesPageIdentity::isValid)
            if (page != null) {
                ingestConfirmedLocalReply(
                    activeProvenance,
                    page,
                    parentMessageId,
                    threadChannelId,
                    reply,
                    resolvedReplyCountAtLeast,
                )
            }
        }
        return patched
    }
}

/**
 * Process-wide `thread:updated` projection used from the app-shell realtime owner (e.g. while the
 * user is on Home or Activity with no `SharedThreadStore` mounted): monotonically updates both
 * any in-memory parent conversation payload and the durable [RaftThreadReplyWindowCache] so
 * navigating to the parent channel expands the thread on Frame 1.
 */
internal fun foldProcessWideThreadUpdatedIntoReplyCaches(
    event: ThreadUpdated,
    serverId: String,
    principalId: String,
    environmentId: String,
    ownerScopeId: String?,
    payloadCache: SharedThreadPayloadStore,
    replyWindowCache: RaftThreadReplyWindowCache?,
    threadRepliesSyncStore: SyncCoreThreadRepliesStore? = null,
): Boolean {
    val envelope = event.syncCoreReplyWindow ?: return false
    if (envelope.producer != ThreadRepliesSyncWindowProducer) return false
    val parentScopeId = envelope.parentScopeId.trim().takeIf { it.isNotBlank() } ?: return false
    if (envelope.rootMessageId != event.parentMessageId.value) return false
    if (envelope.parentScopeServerId != serverId) return false
    val latestReply = event.latestReply ?: return false
    val identity =
        ThreadRepliesScopeIdentity(
            page =
                ThreadRepliesPageIdentity(
                    serverId = serverId,
                    principalId = principalId,
                    parentScopeKind = envelope.parentScopeKind,
                    parentScopeId = parentScopeId,
                ),
            parentMessageId = event.parentMessageId.value,
            threadChannelId = event.threadChannelId.value,
        ).takeIf(ThreadRepliesScopeIdentity::isValid) ?: return false

    payloadCache.recordReplyCountFacts(
        serverId = serverId,
        threadId = parentScopeId,
        environmentId = environmentId,
        principalId = principalId,
        facts =
            listOf(
                event.parentMessageId.value to
                    SharedThreadReplyCountFact(
                        threadChannelId = event.threadChannelId.value,
                        replyCount = event.replyCount,
                        observedAt = TimeSource.Monotonic.markNow(),
                    )
            ),
    )
    if (!ownerScopeId.isNullOrBlank()) {
        val generation = payloadCache.captureGeneration(serverId, parentScopeId, ownerScopeId)
        val cached = payloadCache.get(serverId, parentScopeId, environmentId, principalId, ownerScopeId)
        if (cached != null) {
            val next = cached.withOffPageThreadUpdated(event)
            if (next != cached) {
                payloadCache.putIfCurrent(generation, next, ownerScopeId)
            }
        }
    }
    if (threadRepliesSyncStore != null) {
        threadRepliesSyncStore.ingestLiveThreadUpdated(
            environmentId = environmentId,
            page = identity.page,
            event = event,
            writeThrough = true,
        )
    } else {
        replyWindowCache?.foldLiveReply(identity, latestReply, event.replyCount)
    }
    return true
}

/**
 * dm:@artin:#209: an edited reply (`thread:reply_updated`) rewrites its row in the stored reply summary
 * of its parent, whichever page is open, so the parent's conversation read from disk later shows the
 * edit. Only a window that holds the reply changes ([RaftThreadReplyWindowCache.applyReplyUpdate]).
 */
internal fun foldProcessWideThreadReplyUpdatedIntoReplyCache(
    event: ThreadReplyUpdated,
    serverId: String,
    principalId: String,
    replyWindowCache: RaftThreadReplyWindowCache?,
    environmentId: String = "",
    threadRepliesSyncStore: SyncCoreThreadRepliesStore? = null,
): Boolean {
    if (threadRepliesSyncStore == null && replyWindowCache == null) return false
    val identity =
        ThreadRepliesScopeIdentity(
            page =
                ThreadRepliesPageIdentity(
                    serverId = serverId,
                    principalId = principalId,
                    parentScopeKind = event.parentChannelType,
                    parentScopeId = event.parentChannelId.value,
                ),
            parentMessageId = event.parentMessageId.value,
            threadChannelId = event.threadChannelId.value,
        ).takeIf(ThreadRepliesScopeIdentity::isValid) ?: return false
    if (threadRepliesSyncStore != null && environmentId.isNotBlank()) {
        threadRepliesSyncStore.ingestLiveThreadReplyUpdated(
            environmentId = environmentId,
            page = identity.page,
            event = event,
            writeThrough = true,
        )
        return true
    }
    val cache = replyWindowCache ?: return false
    cache.applyReplyUpdate(
        identity = identity,
        messageId = event.messageId.value,
        seq = event.seq,
        content = event.content,
        updatedAt = event.updatedAt,
        attachmentCount = event.attachmentCount,
    )
    return true
}
