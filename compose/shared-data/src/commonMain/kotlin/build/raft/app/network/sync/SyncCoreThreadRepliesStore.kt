package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Partitioned page identity for [SyncCoreThreadRepliesStore]: binds [ThreadRepliesPageIdentity] to
 * its API environment so staging/production switches never share in-memory reply projections.
 */
@RaftCoreInternalApi
data class SyncCoreThreadRepliesPageKey(
    val environmentId: String,
    val page: ThreadRepliesPageIdentity,
) {
    val normalizedEnvironmentId: String = environmentId.trim().trimEnd('/')
    val storageKey: String = "$normalizedEnvironmentId\u001f${page.key}"

    fun isValid(): Boolean = normalizedEnvironmentId.isNotBlank() && page.isValid()
}

/**
 * Session-scoped SyncCore store for normalized thread reply-preview projections
 * (`#raft-architecture:#87`).
 *
 * Single write ingress and write-through owner for all thread reply sources:
 * - Embedded HTTP `threadSummariesByParentMessageId` (initial, context, older/newer paging, prefetch)
 * - Targeted `/channels/:id/threads?parentMessageIds=...` responses
 * - Open-page and off-page realtime `thread:updated` and `thread:reply_updated`
 * - Viewer-confirmed local reply sends
 * - Durable cold-start [RaftThreadReplyWindowCache] seeds and local unified child-thread synthesis
 *
 * Guarantees:
 * - Strict `(environmentId, serverId, principalId, parentScopeKind, parentScopeId)` isolation.
 * - Authority precedence (`LocalChildSynthesized < LocalCache < Authoritative`) and same-tier
 *   monotonicity via [mergeThreadReplyProjection].
 * - Per-key reference stability on [observePageProjections]: updating parent A keeps the exact
 *   [ThreadReplyScopeProjection] instance for every untouched parent B, and no-op writes emit
 *   nothing.
 * - Zero-I/O synchronous [peekPageProjections] merging in-memory state with
 *   [RaftThreadReplyWindowCache.peekLoaded] for 0-RTT cold-start first frames.
 */
@RaftCoreInternalApi
class SyncCoreThreadRepliesStore(
    private val replyWindowCache: RaftThreadReplyWindowCache? = null,
    private val maxRetainedPages: Int = DefaultMaxRetainedPages,
    private val maxParentsPerPage: Int = DefaultMaxParentsPerPage,
    private val diagnosticsLogger: (String) -> Unit = {},
) {
    private data class ParkedLiveReply(
        val identity: ThreadRepliesScopeIdentity,
        val reply: ReplyPreview,
        val replyCount: Int,
    )

    private data class PendingRebaseline(
        val key: SyncCoreThreadRepliesPageKey,
        val generation: Long,
        val parkedByParentId: MutableMap<String, MutableList<ParkedLiveReply>> = mutableMapOf(),
    )

    private class PageBucket(
        val key: SyncCoreThreadRepliesPageKey,
        val flow: MutableStateFlow<Map<String, ThreadReplyScopeProjection>> = MutableStateFlow(emptyMap()),
    )

    private val lock = SynchronizedObject()
    private val pages = LinkedHashMap<String, PageBucket>()
    private val pendingRebaselines = mutableMapOf<String, PendingRebaseline>()
    private var nextRebaselineGeneration: Long = 0L

    private fun normalizeEnv(environmentId: String): String = environmentId.trim().trimEnd('/')

    private fun pageKeyOrNull(environmentId: String, page: ThreadRepliesPageIdentity): SyncCoreThreadRepliesPageKey? {
        val env = normalizeEnv(environmentId)
        if (env.isEmpty() || !page.isValid()) return null
        return SyncCoreThreadRepliesPageKey(env, page)
    }

    private fun bucketLocked(key: SyncCoreThreadRepliesPageKey): PageBucket {
        val existing = pages.remove(key.storageKey)
        if (existing != null) {
            pages[key.storageKey] = existing
            return existing
        }
        val created = PageBucket(key)
        pages[key.storageKey] = created
        trimInactivePagesLocked()
        return created
    }

    private fun putParentBounded(
        map: LinkedHashMap<String, ThreadReplyScopeProjection>,
        parentMessageId: String,
        projection: ThreadReplyScopeProjection,
    ) {
        map.remove(parentMessageId)
        map[parentMessageId] = projection
        if (maxParentsPerPage > 0 && map.size > maxParentsPerPage) {
            val iterator = map.entries.iterator()
            var excess = map.size - maxParentsPerPage
            while (excess > 0 && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
                excess -= 1
            }
        }
    }

    private fun trimInactivePagesLocked() {
        if (pages.size <= maxRetainedPages) return
        val iterator = pages.entries.iterator()
        var excess = pages.size - maxRetainedPages
        while (excess > 0 && iterator.hasNext()) {
            val (storageKey, bucket) = iterator.next()
            if (bucket.flow.subscriptionCount.value > 0 || storageKey in pendingRebaselines) continue
            iterator.remove()
            excess -= 1
        }
    }

    /**
     * Zero-I/O synchronous snapshot of [page]'s known projections, combining in-memory SyncCore
     * state with any warm [RaftThreadReplyWindowCache.peekLoaded] windows (never letting local
     * cache overwrite an authoritative in-memory projection).
     */
    fun peekPageProjections(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
    ): Map<String, ThreadReplyScopeProjection> {
        val key = pageKeyOrNull(environmentId, page) ?: return emptyMap()
        val inMemory =
            synchronized(lock) {
                pages[key.storageKey]?.flow?.value.orEmpty()
            }
        val cached = replyWindowCache?.peekLoaded(page).orEmpty()
        if (cached.isEmpty()) return inMemory
        var merged: LinkedHashMap<String, ThreadReplyScopeProjection>? = null
        cached.forEach { (parentId, window) ->
            if (parentId in inMemory) return@forEach
            val identity =
                ThreadRepliesScopeIdentity(page, parentId, window.threadChannelId)
                    .takeIf(ThreadRepliesScopeIdentity::isValid)
                    ?: return@forEach
            if (window.model.replies.isEmpty()) return@forEach
            val target = merged ?: LinkedHashMap(inMemory).also { merged = it }
            target[parentId] =
                ThreadReplyScopeProjection(
                    identity = identity,
                    model = window.model,
                    authority = ThreadReplyProjectionAuthority.LocalCache,
                    authoritativeConfirmedReplyCount = null,
                    revision = 0L,
                )
        }
        return merged ?: inMemory
    }

    /**
     * Reactive per-page projection flow. Untouched `parentMessageId` keys keep their exact
     * [ThreadReplyScopeProjection] reference across updates.
     */
    fun observePageProjections(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
    ): StateFlow<Map<String, ThreadReplyScopeProjection>> {
        val key =
            pageKeyOrNull(environmentId, page)
                ?: return EmptyPageProjectionsFlow
        return synchronized(lock) {
            bucketLocked(key).flow.asStateFlow()
        }
    }

    /**
     * Starts a store-owned monotonically increasing authoritative rebaseline generation for [page].
     * Safe across multiple [SharedThreadStore] lifecycles because generation numbers never reset.
     */
    fun beginAuthoritativeRebaseline(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
    ): Long? {
        val key = pageKeyOrNull(environmentId, page) ?: return null
        return synchronized(lock) {
            nextRebaselineGeneration += 1L
            val generation = nextRebaselineGeneration
            pendingRebaselines[key.storageKey] = PendingRebaseline(key, generation)
            generation
        }
    }

    fun beginAuthoritativeRebaseline(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        generation: Long,
    ): Boolean {
        val key = pageKeyOrNull(environmentId, page) ?: return false
        if (generation <= 0L) return false
        return synchronized(lock) {
            val current = pendingRebaselines[key.storageKey]
            if (current != null && generation <= current.generation) {
                false
            } else {
                if (generation > nextRebaselineGeneration) nextRebaselineGeneration = generation
                pendingRebaselines[key.storageKey] = PendingRebaseline(key, generation)
                true
            }
        }
    }

    fun abortAuthoritativeRebaseline(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        generation: Long,
    ) {
        val key = pageKeyOrNull(environmentId, page) ?: return
        synchronized(lock) {
            if (pendingRebaselines[key.storageKey]?.generation == generation) {
                pendingRebaselines.remove(key.storageKey)
            }
        }
    }

    /**
     * Commits a generation-fenced authoritative summary batch started via
     * [beginAuthoritativeRebaseline], replaying any live frames parked while the request was in
     * flight before merging and writing through to [replyWindowCache].
     *
     * Returns `null` if the generation is stale or was retired by [clearMemory] / [dropServer].
     */
    fun commitAuthoritativeRebaseline(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        generation: Long,
        snapshots: List<ThreadRepliesAuthoritativeSnapshot>,
        onAcceptedChanges: ((List<ThreadRepliesAcceptedProjection>) -> Unit)? = null,
    ): Map<String, ThreadReplyScopeProjection>? {
        val key = pageKeyOrNull(environmentId, page) ?: return null
        if (snapshots.any { !it.identity.isValid() || it.identity.page != page }) return null
        var changedForCallback: List<ThreadRepliesAcceptedProjection> = emptyList()
        val committed =
            synchronized(lock) {
                val pending =
                    pendingRebaselines[key.storageKey]
                        ?.takeIf { it.generation == generation }
                        ?: return@synchronized null
                pendingRebaselines.remove(key.storageKey)
                val bucket = bucketLocked(key)
                val current = bucket.flow.value
                var nextMap: LinkedHashMap<String, ThreadReplyScopeProjection>? = null
                val result = LinkedHashMap<String, ThreadReplyScopeProjection>(snapshots.size)
                val cacheWrites = mutableListOf<ThreadRepliesAcceptedProjection>()
                for (snapshot in snapshots) {
                    val identity = snapshot.identity
                    val cleanCount = snapshot.replyCount.coerceAtLeast(0)
                    val baseModel =
                        initialThreadRepliesReadModel(
                            replies = snapshot.replies,
                            replyCount = cleanCount,
                            limit = InlineThreadReplyPreviewLimit,
                        )
                    var replacement =
                        ThreadReplyScopeProjection(
                            identity = identity,
                            model = baseModel,
                            authority = ThreadReplyProjectionAuthority.Authoritative,
                            authoritativeConfirmedReplyCount = cleanCount,
                            revision = 1L,
                        )
                    val parked =
                        pending.parkedByParentId[identity.parentMessageId]
                            .orEmpty()
                            .filter { it.identity.threadChannelId == identity.threadChannelId }
                            .sortedBy { it.reply.seq }
                    for (frame in parked) {
                        replacement =
                            applyLiveReplyFrameToProjection(
                                held = replacement,
                                identity = identity,
                                reply = frame.reply,
                                frameReplyCount = frame.replyCount,
                                limit = InlineThreadReplyPreviewLimit,
                            )
                    }
                    val held = (nextMap ?: current)[identity.parentMessageId]
                    val merged =
                        mergeThreadReplyProjection(
                            held = held,
                            incoming = replacement,
                            rebaseline = true,
                            limit = InlineThreadReplyPreviewLimit,
                        )
                    result[identity.parentMessageId] = merged
                    if (merged !== held) {
                        val map = nextMap ?: LinkedHashMap(current).also { nextMap = it }
                        putParentBounded(map, identity.parentMessageId, merged)
                        cacheWrites += merged.toAcceptedProjection()
                    }
                }
                nextMap?.let { bucket.flow.value = it }
                if (cacheWrites.isNotEmpty()) {
                    replyWindowCache?.record(cacheWrites)
                }
                changedForCallback = cacheWrites
                result
            } ?: return null
        if (changedForCallback.isNotEmpty()) {
            onAcceptedChanges?.invoke(changedForCallback)
        }
        return committed
    }

    /**
     * Folds unordered authoritative server summaries (embedded `threadSummariesByParentMessageId`
     * on message/context/paging/prefetch responses or targeted `/channels/:id/threads` responses)
     * monotonically into the store and writes accepted changes through to [replyWindowCache].
     */
    fun ingestAuthoritativeSummaries(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        snapshots: List<ThreadRepliesAuthoritativeSnapshot>,
        onAcceptedChanges: ((List<ThreadRepliesAcceptedProjection>) -> Unit)? = null,
    ): Map<String, ThreadReplyScopeProjection> {
        val key = pageKeyOrNull(environmentId, page) ?: return emptyMap()
        if (snapshots.isEmpty()) return emptyMap()
        var changedForCallback: List<ThreadRepliesAcceptedProjection> = emptyList()
        val result =
            synchronized(lock) {
                val bucket = bucketLocked(key)
                val current = bucket.flow.value
                var nextMap: LinkedHashMap<String, ThreadReplyScopeProjection>? = null
                val projections = LinkedHashMap<String, ThreadReplyScopeProjection>(snapshots.size)
                val cacheWrites = mutableListOf<ThreadRepliesAcceptedProjection>()
                for (snapshot in snapshots) {
                    val identity = snapshot.identity
                    if (!identity.isValid() || identity.page != page) continue
                    val cleanCount = snapshot.replyCount.coerceAtLeast(0)
                    val incomingModel =
                        initialThreadRepliesReadModel(
                            replies = snapshot.replies,
                            replyCount = cleanCount,
                            limit = InlineThreadReplyPreviewLimit,
                        )
                    val incoming =
                        ThreadReplyScopeProjection(
                            identity = identity,
                            model = incomingModel,
                            authority = ThreadReplyProjectionAuthority.Authoritative,
                            authoritativeConfirmedReplyCount = cleanCount,
                            revision = 1L,
                        )
                    val held = (nextMap ?: current)[identity.parentMessageId]
                    val merged =
                        mergeThreadReplyProjection(
                            held = held,
                            incoming = incoming,
                            rebaseline = false,
                            limit = InlineThreadReplyPreviewLimit,
                        )
                    projections[identity.parentMessageId] = merged
                    if (merged !== held) {
                        val map = nextMap ?: LinkedHashMap(current).also { nextMap = it }
                        putParentBounded(map, identity.parentMessageId, merged)
                        cacheWrites += merged.toAcceptedProjection()
                    }
                }
                nextMap?.let { bucket.flow.value = it }
                if (cacheWrites.isNotEmpty()) {
                    replyWindowCache?.record(cacheWrites)
                }
                changedForCallback = cacheWrites
                projections
            }
        if (changedForCallback.isNotEmpty()) {
            onAcceptedChanges?.invoke(changedForCallback)
        }
        return result
    }

    /**
     * Folds a live `thread:updated` event (open-page or off-page) through the SyncCore reply rules,
     * parks it on any pending rebaseline for [page], and writes through safely to [replyWindowCache]
     * without clobbering un-loaded disk windows with a lone reply frame.
     */
    fun ingestLiveThreadUpdated(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        event: ThreadUpdated,
        writeThrough: Boolean = true,
    ): ThreadReplyScopeProjection? {
        val key = pageKeyOrNull(environmentId, page) ?: return null
        val cleanCount = event.replyCount.coerceAtLeast(0)
        val latestReply = event.latestReply
        if (latestReply == null) {
            if (cleanCount != 0) return null
            val validatedIdentity = event.validatedScopeIdentityOrNull(page)
            return synchronized(lock) {
                val bucket =
                    if (validatedIdentity != null) {
                        bucketLocked(key)
                    } else {
                        pages[key.storageKey] ?: return@synchronized null
                    }
                val current = bucket.flow.value
                val held = current[event.parentMessageId.value]
                val identity =
                    validatedIdentity
                        ?: held?.identity?.takeIf { it.threadChannelId == event.threadChannelId.value }
                        ?: return@synchronized null
                val alreadyCleared =
                    held != null &&
                        held.identity == identity &&
                        held.authority == ThreadReplyProjectionAuthority.Authoritative &&
                        held.authoritativeConfirmedReplyCount == 0 &&
                        held.model.replyCount == 0 &&
                        held.model.replies.isEmpty()
                if (alreadyCleared) {
                    return@synchronized held
                }
                val cleared =
                    ThreadReplyScopeProjection(
                        identity = identity,
                        model = initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit),
                        authority = ThreadReplyProjectionAuthority.Authoritative,
                        authoritativeConfirmedReplyCount = 0,
                        revision = (held?.revision ?: 0L) + 1L,
                    )
                val nextMap = LinkedHashMap(current)
                putParentBounded(nextMap, identity.parentMessageId, cleared)
                bucket.flow.value = nextMap
                pendingRebaselines[key.storageKey]?.parkedByParentId?.remove(identity.parentMessageId)
                if (writeThrough && replyWindowCache != null) {
                    replyWindowCache.record(listOf(cleared.toAcceptedProjection()))
                }
                cleared
            }
        }
        val identity = event.validatedScopeIdentityOrNull(page) ?: return null
        return synchronized(lock) {
            val bucket = bucketLocked(key)
            val current = bucket.flow.value
            val held = current[identity.parentMessageId]
            val hadCompleteOrFullBaseline =
                held != null &&
                    (
                        (held.authority == ThreadReplyProjectionAuthority.Authoritative &&
                            held.authoritativeConfirmedReplyCount != null &&
                            held.authoritativeConfirmedReplyCount >= held.model.replyCount) ||
                            (held.authority != ThreadReplyProjectionAuthority.LocalChildSynthesized &&
                                held.model.replies.size >= InlineThreadReplyPreviewLimit)
                        )
            val merged =
                applyLiveReplyFrameToProjection(
                    held = held,
                    identity = identity,
                    reply = latestReply,
                    frameReplyCount = cleanCount,
                    limit = InlineThreadReplyPreviewLimit,
                )
            val changed = merged !== held
            if (changed) {
                val nextMap = LinkedHashMap(current)
                putParentBounded(nextMap, identity.parentMessageId, merged)
                bucket.flow.value = nextMap
            }
            pendingRebaselines[key.storageKey]
                ?.parkedByParentId
                ?.getOrPut(identity.parentMessageId) { mutableListOf() }
                ?.add(ParkedLiveReply(identity, latestReply, cleanCount))
            if (writeThrough && changed && replyWindowCache != null) {
                if (hadCompleteOrFullBaseline) {
                    replyWindowCache.record(listOf(merged.toAcceptedProjection()))
                } else {
                    replyWindowCache.foldLiveReply(identity, latestReply, cleanCount)
                }
            }
            merged
        }
    }

    /**
     * Folds an edited reply (`thread:reply_updated`) into an active scope (when held) and writes
     * through to [replyWindowCache] so unopened pages on disk reflect the edit too.
     */
    fun ingestLiveThreadReplyUpdated(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        event: ThreadReplyUpdated,
        writeThrough: Boolean = true,
    ): ThreadReplyScopeProjection? {
        val key = pageKeyOrNull(environmentId, page) ?: return null
        if (
            event.parentChannelType != page.parentScopeKind ||
            event.parentChannelId.value != page.parentScopeId
        ) {
            return null
        }
        val identity =
            ThreadRepliesScopeIdentity(
                page = page,
                parentMessageId = event.parentMessageId.value,
                threadChannelId = event.threadChannelId.value,
            ).takeIf(ThreadRepliesScopeIdentity::isValid)
                ?: return null
        return synchronized(lock) {
            val bucket = pages[key.storageKey]
            val current = bucket?.flow?.value
            val held = current?.get(identity.parentMessageId)
            var updatedProjection: ThreadReplyScopeProjection? = null
            if (held != null && held.identity.threadChannelId == identity.threadChannelId) {
                val updated =
                    applyLiveReplyEditToProjection(
                        held = held,
                        messageId = event.messageId.value,
                        seq = event.seq,
                        content = event.content,
                        updatedAt = event.updatedAt,
                        attachmentCount = event.attachmentCount,
                    )
                if (updated != null && updated !== held) {
                    val nextMap = LinkedHashMap(current)
                    putParentBounded(nextMap, identity.parentMessageId, updated)
                    bucket.flow.value = nextMap
                    updatedProjection = updated
                }
            }
            if (writeThrough && replyWindowCache != null) {
                // Always forward to disk cache when writeThrough=true because the parent may live
                // on disk even if this process hasn't loaded its page into memory yet.
                replyWindowCache.applyReplyUpdate(
                    identity = identity,
                    messageId = event.messageId.value,
                    seq = event.seq,
                    content = event.content,
                    updatedAt = event.updatedAt,
                    attachmentCount = event.attachmentCount,
                )
            }
            updatedProjection
        }
    }

    /**
     * Folds a viewer's HTTP-confirmed reply onto the parent conversation's projection and writes
     * through monotonically to [replyWindowCache].
     */
    fun ingestConfirmedLocalReply(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        parentMessageId: String,
        threadChannelId: String,
        reply: ReplyPreview,
        replyCountAtLeast: Int,
        writeThrough: Boolean = true,
    ): ThreadReplyScopeProjection? {
        val key = pageKeyOrNull(environmentId, page) ?: return null
        val identity =
            ThreadRepliesScopeIdentity(
                page = page,
                parentMessageId = parentMessageId,
                threadChannelId = threadChannelId,
            ).takeIf(ThreadRepliesScopeIdentity::isValid)
                ?: return null
        return synchronized(lock) {
            val bucket = bucketLocked(key)
            val current = bucket.flow.value
            val held = current[identity.parentMessageId]
            val hadCompleteOrFullBaseline =
                held != null &&
                    (
                        (held.authority == ThreadReplyProjectionAuthority.Authoritative &&
                            held.authoritativeConfirmedReplyCount != null &&
                            held.authoritativeConfirmedReplyCount >= held.model.replyCount) ||
                            (held.authority != ThreadReplyProjectionAuthority.LocalChildSynthesized &&
                                held.model.replies.size >= InlineThreadReplyPreviewLimit)
                        )
            val merged =
                applyConfirmedLocalReplyToProjection(
                    held = held,
                    identity = identity,
                    reply = reply,
                    replyCountAtLeast = replyCountAtLeast,
                    limit = InlineThreadReplyPreviewLimit,
                )
            val changed = merged !== held
            if (changed) {
                val nextMap = LinkedHashMap(current)
                putParentBounded(nextMap, identity.parentMessageId, merged)
                bucket.flow.value = nextMap
            }
            if (writeThrough && changed && replyWindowCache != null) {
                if (hadCompleteOrFullBaseline) {
                    replyWindowCache.record(listOf(merged.toAcceptedProjection()))
                } else {
                    replyWindowCache.foldLiveReply(identity, reply, merged.model.replyCount)
                }
            }
            merged
        }
    }

    /**
     * Seeds durable [RaftThreadReplyWindowCache] windows into memory at
     * [ThreadReplyProjectionAuthority.LocalCache]. Strictly NEVER overwrites an
     * [ThreadReplyProjectionAuthority.Authoritative] projection and never writes back to disk.
     */
    fun seedLocalCacheWindows(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        windows: Map<String, RaftCachedThreadReplyWindow>,
    ): Map<String, ThreadReplyScopeProjection> {
        val key = pageKeyOrNull(environmentId, page) ?: return emptyMap()
        if (windows.isEmpty()) return emptyMap()
        return synchronized(lock) {
            val bucket = bucketLocked(key)
            val current = bucket.flow.value
            var nextMap: LinkedHashMap<String, ThreadReplyScopeProjection>? = null
            val projections = LinkedHashMap<String, ThreadReplyScopeProjection>(windows.size)
            windows.forEach { (parentId, window) ->
                if (window.model.replies.isEmpty()) return@forEach
                val identity =
                    ThreadRepliesScopeIdentity(page, parentId, window.threadChannelId)
                        .takeIf(ThreadRepliesScopeIdentity::isValid)
                        ?: return@forEach
                val incoming =
                    ThreadReplyScopeProjection(
                        identity = identity,
                        model = window.model,
                        authority = ThreadReplyProjectionAuthority.LocalCache,
                        authoritativeConfirmedReplyCount = null,
                        revision = 0L,
                    )
                val held = (nextMap ?: current)[parentId]
                val merged =
                    mergeThreadReplyProjection(
                        held = held,
                        incoming = incoming,
                        rebaseline = false,
                        limit = InlineThreadReplyPreviewLimit,
                    )
                projections[parentId] = merged
                if (merged !== held) {
                    val map = nextMap ?: LinkedHashMap(current).also { nextMap = it }
                    putParentBounded(map, parentId, merged)
                }
            }
            nextMap?.let { bucket.flow.value = it }
            projections
        }
    }

    /**
     * Seeds a locally synthesized child-thread preview window at
     * [ThreadReplyProjectionAuthority.LocalChildSynthesized]. Strictly NEVER overwrites
     * [ThreadReplyProjectionAuthority.LocalCache] or [ThreadReplyProjectionAuthority.Authoritative].
     */
    fun seedLocalChildSynthesized(
        environmentId: String,
        page: ThreadRepliesPageIdentity,
        parentMessageId: String,
        threadChannelId: String,
        model: ThreadRepliesReadModel,
    ): ThreadReplyScopeProjection? {
        val key = pageKeyOrNull(environmentId, page) ?: return null
        if (model.replies.isEmpty()) return null
        val identity =
            ThreadRepliesScopeIdentity(page, parentMessageId, threadChannelId)
                .takeIf(ThreadRepliesScopeIdentity::isValid)
                ?: return null
        val incoming =
            ThreadReplyScopeProjection(
                identity = identity,
                model = model,
                authority = ThreadReplyProjectionAuthority.LocalChildSynthesized,
                authoritativeConfirmedReplyCount = null,
                revision = 0L,
            )
        return synchronized(lock) {
            val bucket = bucketLocked(key)
            val current = bucket.flow.value
            val held = current[parentMessageId]
            val merged =
                mergeThreadReplyProjection(
                    held = held,
                    incoming = incoming,
                    rebaseline = false,
                    limit = InlineThreadReplyPreviewLimit,
                )
            if (merged !== held) {
                val nextMap = LinkedHashMap(current)
                putParentBounded(nextMap, parentMessageId, merged)
                bucket.flow.value = nextMap
            }
            merged
        }
    }

    /**
     * Sign-out / local cache clear fence: synchronously invalidates all in-memory projections,
     * resets every observed page flow to empty, and aborts pending rebaselines.
     */
    fun clearMemory() {
        synchronized(lock) {
            pendingRebaselines.clear()
            pages.values.forEach { bucket ->
                if (bucket.flow.value.isNotEmpty()) {
                    bucket.flow.value = emptyMap()
                }
            }
            pages.entries.removeAll { (_, bucket) -> bucket.flow.subscriptionCount.value == 0 }
        }
        diagnosticsLogger("sync_core_thread_replies action=clear_memory")
    }

    /**
     * Lost access to [serverId] (or account-scoped cache wipe): drops matching server/principal
     * pages from memory while leaving other servers and accounts untouched.
     */
    fun dropServer(serverId: String, principalId: String? = null) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanPrincipal = principalId?.trim()?.takeIf { it.isNotEmpty() }
        var dropped = 0
        synchronized(lock) {
            pendingRebaselines.entries.removeAll { (_, pending) ->
                val page = pending.key.page
                page.serverId == cleanServer && (cleanPrincipal == null || page.principalId == cleanPrincipal)
            }
            val iterator = pages.entries.iterator()
            while (iterator.hasNext()) {
                val (_, bucket) = iterator.next()
                val page = bucket.key.page
                val matches =
                    page.serverId == cleanServer &&
                        (cleanPrincipal == null || page.principalId == cleanPrincipal)
                if (!matches) continue
                dropped += 1
                if (bucket.flow.value.isNotEmpty()) {
                    bucket.flow.value = emptyMap()
                }
                if (bucket.flow.subscriptionCount.value == 0) {
                    iterator.remove()
                }
            }
        }
        diagnosticsLogger("sync_core_thread_replies action=drop_server server=$cleanServer droppedPages=$dropped")
    }

    private fun ThreadReplyScopeProjection.toAcceptedProjection(): ThreadRepliesAcceptedProjection =
        ThreadRepliesAcceptedProjection(
            identity = identity,
            model = model,
            revision = revision,
            fromLocalCache = authority != ThreadReplyProjectionAuthority.Authoritative,
        )

    private fun ThreadUpdated.validatedScopeIdentityOrNull(
        page: ThreadRepliesPageIdentity,
    ): ThreadRepliesScopeIdentity? {
        val envelope = syncCoreReplyWindow ?: return null
        if (envelope.producer != ThreadRepliesSyncWindowProducer) return null
        if (envelope.rootKind != "message" || envelope.rootServerId != page.serverId) return null
        if (envelope.rootMessageId != parentMessageId.value) return null
        if (envelope.relationKind != "replies" || envelope.backing != "sync-scope") return null
        if (envelope.parentScopeServerId != page.serverId) return null
        if (envelope.parentScopeKind != page.parentScopeKind || envelope.parentScopeId != page.parentScopeId) return null
        if (envelope.windowKind != "sync-scope-window") return null
        return ThreadRepliesScopeIdentity(
            page = page,
            parentMessageId = parentMessageId.value,
            threadChannelId = threadChannelId.value,
        ).takeIf(ThreadRepliesScopeIdentity::isValid)
    }

    @RaftCoreInternalApi companion object {
        const val DefaultMaxRetainedPages: Int = 128
        const val DefaultMaxParentsPerPage: Int = RaftThreadReplyWindowCache.DefaultMaxParentsPerPage
        private val EmptyPageProjectionsFlow: StateFlow<Map<String, ThreadReplyScopeProjection>> =
            MutableStateFlow<Map<String, ThreadReplyScopeProjection>>(emptyMap()).asStateFlow()
    }
}
