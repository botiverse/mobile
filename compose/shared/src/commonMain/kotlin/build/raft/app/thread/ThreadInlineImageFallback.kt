package build.raft.app.thread

import androidx.compose.runtime.compositionLocalOf
import build.raft.app.RaftFilePreviewAttachmentUrlCache
import build.raft.app.RaftFilePreviewAttachmentUrlCacheKey
import build.raft.app.canRetry
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.data.normalizedOrNull
import build.raft.app.get
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.raftFilePreviewAttachmentUrlCache
import build.raft.app.resolve
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val ThreadInlineAttachmentUrlBatchMaxSize = 50
internal const val ThreadInlineAttachmentUrlBatchDebounceMillis = 30L
internal const val ThreadInlineAttachmentUrlRefreshCoalesceMillis = 50L

internal data class ThreadInlineImageFallbackState(
    val requestedAttachmentIds: Set<String> = emptySet(),
    val resolvedUrls: Map<String, String> = emptyMap(),
    val failedAttachmentIds: Set<String> = emptySet(),
    val refreshingAttachmentIds: Set<String> = emptySet(),
    val resolutionAttempts: Map<String, Int> = emptyMap(),
) {
    fun beginRequest(attachmentId: String): Pair<ThreadInlineImageFallbackState, Boolean> {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty() || cleanId in requestedAttachmentIds) return this to false
        return copy(
            requestedAttachmentIds = requestedAttachmentIds + cleanId,
            failedAttachmentIds = failedAttachmentIds - cleanId,
        ) to true
    }

    fun beginRefresh(attachmentId: String, expectedUrl: String? = null): Pair<ThreadInlineImageFallbackState, Boolean> {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return this to false
        val current = resolvedUrls[cleanId]
        if (expectedUrl != null && current != null && current != expectedUrl.trim()) return this to false
        return copy(
            requestedAttachmentIds = requestedAttachmentIds + cleanId,
            resolvedUrls = resolvedUrls - cleanId,
            failedAttachmentIds = failedAttachmentIds - cleanId,
            refreshingAttachmentIds = refreshingAttachmentIds + cleanId,
        ) to true
    }

    fun resolve(attachmentId: String, url: String): ThreadInlineImageFallbackState =
        resolveAll(mapOf(attachmentId to url))

    fun resolveAll(urlsByAttachmentId: Map<String, String>): ThreadInlineImageFallbackState {
        if (urlsByAttachmentId.isEmpty()) return this
        val nextUrls = LinkedHashMap(resolvedUrls)
        val nextAttempts = LinkedHashMap(resolutionAttempts)
        var nextFailed = failedAttachmentIds
        var nextRefreshing = refreshingAttachmentIds
        var changed = false
        urlsByAttachmentId.forEach { (id, rawUrl) ->
            val cleanId = id.trim()
            val cleanUrl = rawUrl.trim()
            if (cleanId.isNotEmpty() && cleanUrl.isNotEmpty()) {
                val urlChanged = nextUrls[cleanId] != cleanUrl
                val wasFailed = cleanId in nextFailed
                val wasRefreshing = cleanId in nextRefreshing
                if (urlChanged) {
                    nextUrls[cleanId] = cleanUrl
                    changed = true
                }
                if (wasFailed) {
                    nextFailed = nextFailed - cleanId
                    changed = true
                }
                if (wasRefreshing) {
                    nextRefreshing = nextRefreshing - cleanId
                    changed = true
                }
                if (urlChanged || wasFailed || wasRefreshing) {
                    nextAttempts[cleanId] = (nextAttempts[cleanId] ?: 0) + 1
                    changed = true
                }
            }
        }
        return if (changed) {
            copy(
                resolvedUrls = nextUrls,
                failedAttachmentIds = nextFailed,
                refreshingAttachmentIds = nextRefreshing,
                resolutionAttempts = nextAttempts,
            )
        } else {
            this
        }
    }

    fun markFailed(attachmentIds: Collection<String>): ThreadInlineImageFallbackState {
        if (attachmentIds.isEmpty()) return this
        var nextFailed = failedAttachmentIds
        var nextRefreshing = refreshingAttachmentIds
        var changed = false
        attachmentIds.forEach { id ->
            val cleanId = id.trim()
            if (cleanId.isNotEmpty()) {
                if (cleanId in nextRefreshing) {
                    nextRefreshing = nextRefreshing - cleanId
                    changed = true
                }
                if (cleanId !in resolvedUrls && cleanId !in nextFailed) {
                    nextFailed = nextFailed + cleanId
                    changed = true
                }
            }
        }
        return if (changed) {
            copy(
                failedAttachmentIds = nextFailed,
                refreshingAttachmentIds = nextRefreshing,
            )
        } else {
            this
        }
    }

    fun markFailed(attachmentId: String): ThreadInlineImageFallbackState =
        markFailed(listOf(attachmentId))

    fun clearFailed(attachmentId: String): ThreadInlineImageFallbackState {
        val cleanId = attachmentId.trim()
        if (
            cleanId.isEmpty() ||
            (cleanId !in failedAttachmentIds && cleanId !in requestedAttachmentIds && cleanId !in refreshingAttachmentIds)
        ) {
            return this
        }
        return copy(
            requestedAttachmentIds = requestedAttachmentIds - cleanId,
            failedAttachmentIds = failedAttachmentIds - cleanId,
            refreshingAttachmentIds = refreshingAttachmentIds - cleanId,
        )
    }

    fun invalidate(attachmentId: String, expectedUrl: String? = null): ThreadInlineImageFallbackState {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return this
        val current = resolvedUrls[cleanId]
        if (expectedUrl != null && current != null && current != expectedUrl.trim()) return this
        return copy(
            requestedAttachmentIds = requestedAttachmentIds - cleanId,
            resolvedUrls = resolvedUrls - cleanId,
            failedAttachmentIds = failedAttachmentIds - cleanId,
            refreshingAttachmentIds = refreshingAttachmentIds - cleanId,
        )
    }
}

/**
 * Coalesces missing-thumbnail inline image URL requests on one screen into a single
 * `POST /api/attachments/urls` batch (web `inlineAttachmentUrlCache.ts` parity) and shares
 * the resolved valid URLs with full-screen preview via [urlCache].
 *
 * When a resolved signed URL fails its first image load, [invalidateAndRetry] drops the cached URL
 * and coalesces concurrent refreshes within [refreshCoalesceMillis] (50 ms) into one batch
 * (chunked at [maxBatchSize] = 50), bumping [ThreadInlineImageFallbackState.resolutionAttempts]
 * even if the server re-mints an identical URL within the same second.
 */
internal class ThreadInlineAttachmentUrlBatcher(
    private val coroutineScope: CoroutineScope,
    private val ownerProvider: () -> AuthenticatedRouteOwner?,
    private val urlCache: RaftFilePreviewAttachmentUrlCache = raftFilePreviewAttachmentUrlCache(),
    private val fetchBatch: suspend (List<String>) -> ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>>,
    private val readState: () -> ThreadInlineImageFallbackState,
    private val writeState: (ThreadInlineImageFallbackState) -> Unit,
    private val debounceMillis: Long = ThreadInlineAttachmentUrlBatchDebounceMillis,
    private val refreshCoalesceMillis: Long = ThreadInlineAttachmentUrlRefreshCoalesceMillis,
    private val maxBatchSize: Int = ThreadInlineAttachmentUrlBatchMaxSize,
    private val logger: (String) -> Unit = {},
) {
    private val lock = SynchronizedObject()
    private val pendingIds = LinkedHashSet<String>()
    private val retriedIds = mutableSetOf<String>()
    private var pendingDebounceMillis: Long = debounceMillis
    private var flight: Job? = null

    fun request(attachmentId: String) {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return
        val owner = ownerProvider()?.normalizedOrNull()
        if (owner != null) {
            val cacheKey = RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline")
            val cachedUrl = urlCache.get(cacheKey)
            if (cachedUrl != null) {
                val (begun, _) = readState().beginRequest(cleanId)
                writeState(begun.resolve(cleanId, cachedUrl))
                logger("thread_inline_image_fallback status=cache_hit attachmentId=${cleanId.take(8)}")
                return
            }
        }
        val (nextState, shouldRequest) = readState().beginRequest(cleanId)
        writeState(nextState)
        if (!shouldRequest) return
        enqueue(cleanId, waitMillis = debounceMillis)
    }

    /** Synchronous cache peek safe for Frame 1 composition (avoids 1-frame blank flash on re-entry). */
    fun peekCachedUrl(attachmentId: String): String? {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return null
        val owner = ownerProvider()?.normalizedOrNull() ?: return null
        return urlCache.get(RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline"))
    }

    /** Clears a failed/stale inline fallback state and re-requests the URL (explicit tap-to-retry). */
    fun retry(attachmentId: String) {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return
        synchronized(lock) { retriedIds.remove(cleanId) }
        ownerProvider()?.normalizedOrNull()?.let { owner ->
            urlCache.invalidate(RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline"))
        }
        writeState(readState().invalidate(cleanId))
        request(cleanId)
    }

    /**
     * Drops a cached inline URL that failed to load (e.g. expired signature) and schedules one
     * coalesced refetch. Returns `true` when a refresh was started (or is already in flight) so
     * callers keep their loading appearance instead of flashing the failed placeholder.
     */
    fun invalidateAndRetry(attachmentId: String, failedUrl: String): Boolean {
        val cleanId = attachmentId.trim()
        val cleanFailed = failedUrl.trim()
        if (cleanId.isEmpty() || cleanFailed.isEmpty()) return false
        val currentState = readState()
        if (cleanId in currentState.refreshingAttachmentIds) return true
        val currentUrl = currentState.resolvedUrls[cleanId]
        if (currentUrl != null && currentUrl != cleanFailed) return false
        val canRetry = synchronized(lock) { retriedIds.add(cleanId) }
        if (!canRetry) return false
        ownerProvider()?.normalizedOrNull()?.let { owner ->
            urlCache.invalidate(RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline"), expectedUrl = cleanFailed)
        }
        val (nextState, started) = readState().beginRefresh(cleanId, expectedUrl = cleanFailed)
        if (!started) return false
        writeState(nextState)
        enqueue(cleanId, waitMillis = refreshCoalesceMillis)
        return true
    }

    private fun enqueue(attachmentId: String, waitMillis: Long = debounceMillis) {
        val jobToStart =
            synchronized(lock) {
                pendingIds += attachmentId
                if (flight != null) {
                    if (waitMillis > pendingDebounceMillis) {
                        pendingDebounceMillis = waitMillis
                    }
                    return
                }
                pendingDebounceMillis = waitMillis
                coroutineScope.launch(start = CoroutineStart.LAZY) { runBatchLoop() }.also { flight = it }
            }
        if (!jobToStart.start()) {
            synchronized(lock) {
                if (flight === jobToStart) flight = null
            }
        }
    }

    private suspend fun runBatchLoop() {
        val self = currentCoroutineContext()[Job]
        try {
            while (true) {
                val waitMillis = synchronized(lock) { pendingDebounceMillis }
                if (waitMillis > 0L) delay(waitMillis)
                val batch =
                    synchronized(lock) {
                        if (pendingIds.isEmpty()) {
                            if (flight === self) flight = null
                            return
                        }
                        val next = pendingIds.toList()
                        pendingIds.clear()
                        pendingDebounceMillis = debounceMillis
                        next
                    }
                for (chunk in batch.chunked(maxBatchSize.coerceAtLeast(1))) {
                    val owner = ownerProvider()?.normalizedOrNull()
                    val cacheHits = LinkedHashMap<String, String>()
                    val missing = ArrayList<String>(chunk.size)
                    chunk.forEach { id ->
                        val cached = owner?.let { urlCache.get(RaftFilePreviewAttachmentUrlCacheKey(it, id, "inline")) }
                        if (cached != null) cacheHits[id] = cached else missing += id
                    }
                    if (cacheHits.isNotEmpty()) {
                        writeState(readState().resolveAll(cacheHits))
                    }
                    if (missing.isEmpty()) continue
                    logger("thread_inline_image_fallback status=batch_start count=${missing.size}")
                    val response =
                        try {
                            fetchBatch(missing)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (throwable: Throwable) {
                            if (ownerProvider()?.normalizedOrNull() == owner) {
                                writeState(readState().markFailed(missing))
                            }
                            logger(
                                "thread_inline_image_fallback status=batch_exception count=${missing.size} " +
                                    "reason=${throwable::class.simpleName ?: "unknown"}"
                            )
                            continue
                        }
                    val currentOwner = ownerProvider()?.normalizedOrNull()
                    if (currentOwner != owner) {
                        logger("thread_inline_image_fallback status=batch_dropped reason=owner_changed")
                        continue
                    }
                    when (response) {
                        is ThreadApiResult.Success -> {
                            val resolvedUrls = LinkedHashMap<String, String>()
                            response.data.forEach { (id, target) ->
                                val cleanId = id.trim()
                                val cleanUrl = target.url.trim()
                                if (cleanId.isNotEmpty() && cleanUrl.isNotEmpty()) {
                                    resolvedUrls[cleanId] = cleanUrl
                                    if (currentOwner != null) {
                                        urlCache.put(
                                            key = RaftFilePreviewAttachmentUrlCacheKey(currentOwner, cleanId, "inline"),
                                            url = cleanUrl,
                                            expiresAtEpochMillis = parseRaftTimestampEpochMillisOrNull(target.expiresAt),
                                            fallbackTtlMillis = RaftFilePreviewAttachmentUrlCache.DefaultInlineFallbackUrlTtlMillis,
                                        )
                                    }
                                }
                            }
                            val unresolved = missing.filter { id -> id !in resolvedUrls }
                            val before = readState()
                            val after = before.resolveAll(resolvedUrls).markFailed(unresolved)
                            if (after != before) {
                                writeState(after)
                            }
                            logger(
                                "thread_inline_image_fallback status=batch_resolved " +
                                    "requested=${missing.size} resolved=${resolvedUrls.size} unresolved=${unresolved.size}"
                            )
                        }
                        is ThreadApiResult.Failure -> {
                            writeState(readState().markFailed(missing))
                            logger(
                                "thread_inline_image_fallback status=batch_failed count=${missing.size} " +
                                    "code=${response.code} contractCode=${response.contractCode.orEmpty()}"
                            )
                        }
                    }
                }
                synchronized(lock) {
                    if (pendingIds.isEmpty()) {
                        if (flight === self) flight = null
                        return
                    }
                }
            }
        } finally {
            synchronized(lock) {
                if (flight === self) flight = null
            }
        }
    }
}

internal fun shouldRequestThreadInlineImageFallbackForMissingThumbnail(
    thumbnailUrl: String?,
    fallbackUrl: String?
): Boolean = thumbnailUrl.isNullOrBlank() && fallbackUrl.isNullOrBlank()

/**
 * What a thread inline image loads. An image this device just uploaded ([localModel], see
 * `RaftSentAttachmentLocalImages`) renders from the local copy and never asks for the remote
 * inline URL; the remote thumbnail / fallback stays as the error fallback.
 *
 * One that may animate (`mayAnimate`: GIF / WebP) moves to its server thumbnail once the message
 * has one: that bounded animated WebP (slock #16159) is the only source a tile plays. The
 * full-size local copy shows a still until then, and stays the fallback (and the underlay while
 * the thumbnail loads).
 */
internal data class ThreadInlineImageSourcePlan(
    val source: String?,
    val fallbackSource: String?,
    val requestRemoteFallback: Boolean,
    /** [source] is the server thumbnail: the only source an animated image plays from. */
    val sourceIsThumbnail: Boolean = false
)

internal fun threadInlineImageSourcePlan(
    thumbnailUrl: String?,
    fallbackUrl: String?,
    localModel: String?,
    mayAnimate: Boolean = false
): ThreadInlineImageSourcePlan {
    val thumbnail = thumbnailUrl?.takeIf { it.isNotBlank() }
    val fallback = fallbackUrl?.takeIf { it.isNotBlank() }
    val local = localModel?.takeIf { it.isNotBlank() }
    if (local != null) {
        if (mayAnimate && thumbnail != null) {
            return ThreadInlineImageSourcePlan(
                source = thumbnail,
                fallbackSource = local,
                requestRemoteFallback = false,
                sourceIsThumbnail = true
            )
        }
        return ThreadInlineImageSourcePlan(
            source = local,
            fallbackSource = thumbnail ?: fallback,
            requestRemoteFallback = false
        )
    }
    return ThreadInlineImageSourcePlan(
        source = thumbnail,
        fallbackSource = fallback,
        requestRemoteFallback = shouldRequestThreadInlineImageFallbackForMissingThumbnail(thumbnail, fallback),
        sourceIsThumbnail = thumbnail != null
    )
}

/**
 * Whether an inline image load error belongs to a resolved signed-URL fallback source and should
 * trigger one cache-invalidating URL refresh before showing the failed placeholder.
 *
 * Thumbnail sources keep their immediate placeholder behavior and never request a signed URL.
 */
internal fun shouldRefetchInlineSignedImageUrlOnError(
    sourcePlan: ThreadInlineImageSourcePlan,
    fallbackUrl: String?,
    failedData: String?,
): Boolean {
    if (sourcePlan.sourceIsThumbnail) return false
    val cleanFallback = fallbackUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (sourcePlan.fallbackSource != cleanFallback) return false
    val cleanFailed = failedData?.trim()?.takeIf { it.isNotEmpty() }
    return sourcePlan.source == null || cleanFailed == cleanFallback
}

internal data class ThreadInlineImageFallbackHost(
    val state: ThreadInlineImageFallbackState,
    val requestFallback: (attachmentId: String) -> Unit,
    val onFallbackError: ((attachmentId: String, failedUrl: String) -> Boolean)? = null,
    val retryFallback: ((attachmentId: String) -> Unit)? = null,
    val peekCachedUrl: ((attachmentId: String) -> String?)? = null,
)

internal val LocalThreadInlineImageFallbackHost =
    compositionLocalOf<ThreadInlineImageFallbackHost?> { null }
