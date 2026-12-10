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
    val resolvedTargets: Map<String, ThreadAttachmentOpenTarget> = emptyMap(),
    val failedAttachmentIds: Set<String> = emptySet(),
    val refreshingAttachmentIds: Set<String> = emptySet(),
    val resolutionAttempts: Map<String, Int> = emptyMap(),
) {
    fun resolvedTarget(attachmentId: String): ThreadAttachmentOpenTarget? {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return null
        return resolvedTargets[cleanId]
            ?: resolvedUrls[cleanId]?.let { ThreadAttachmentOpenTarget(url = it, expiresAt = null) }
    }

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
        val currentTarget = resolvedTarget(cleanId)
        val cleanExpected = expectedUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanExpected != null && currentTarget != null && !currentTarget.matchesUrl(cleanExpected)) {
            return this to false
        }
        return copy(
            requestedAttachmentIds = requestedAttachmentIds + cleanId,
            resolvedUrls = resolvedUrls - cleanId,
            resolvedTargets = resolvedTargets - cleanId,
            failedAttachmentIds = failedAttachmentIds - cleanId,
            refreshingAttachmentIds = refreshingAttachmentIds + cleanId,
        ) to true
    }

    fun resolve(attachmentId: String, url: String): ThreadInlineImageFallbackState =
        resolveAll(mapOf(attachmentId to url))

    fun resolveTarget(attachmentId: String, target: ThreadAttachmentOpenTarget): ThreadInlineImageFallbackState =
        resolveTargets(mapOf(attachmentId to target))

    fun resolveAll(urlsByAttachmentId: Map<String, String>): ThreadInlineImageFallbackState =
        resolveTargets(
            urlsByAttachmentId.mapValues { (_, url) -> ThreadAttachmentOpenTarget(url = url, expiresAt = null) }
        )

    fun resolveTargets(targetsByAttachmentId: Map<String, ThreadAttachmentOpenTarget>): ThreadInlineImageFallbackState {
        if (targetsByAttachmentId.isEmpty()) return this
        val nextUrls = LinkedHashMap(resolvedUrls)
        val nextTargets = LinkedHashMap(resolvedTargets)
        val nextAttempts = LinkedHashMap(resolutionAttempts)
        var nextFailed = failedAttachmentIds
        var nextRefreshing = refreshingAttachmentIds
        var changed = false
        targetsByAttachmentId.forEach { (id, rawTarget) ->
            val cleanId = id.trim()
            val cleanUrl = rawTarget.url.trim()
            if (cleanId.isNotEmpty() && cleanUrl.isNotEmpty()) {
                val normalized =
                    rawTarget.copy(
                        url = cleanUrl,
                        thumbnailUrl = rawTarget.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() },
                        rasterPreviewUrl = rawTarget.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() },
                    )
                val targetChanged = nextTargets[cleanId] != normalized || nextUrls[cleanId] != cleanUrl
                val wasFailed = cleanId in nextFailed
                val wasRefreshing = cleanId in nextRefreshing
                if (targetChanged) {
                    nextUrls[cleanId] = cleanUrl
                    nextTargets[cleanId] = normalized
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
                if (targetChanged || wasFailed || wasRefreshing) {
                    nextAttempts[cleanId] = (nextAttempts[cleanId] ?: 0) + 1
                    changed = true
                }
            }
        }
        return if (changed) {
            copy(
                resolvedUrls = nextUrls,
                resolvedTargets = nextTargets,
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
        val currentTarget = resolvedTarget(cleanId)
        val cleanExpected = expectedUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanExpected != null && currentTarget != null && !currentTarget.matchesUrl(cleanExpected)) {
            return this
        }
        return copy(
            requestedAttachmentIds = requestedAttachmentIds - cleanId,
            resolvedUrls = resolvedUrls - cleanId,
            resolvedTargets = resolvedTargets - cleanId,
            failedAttachmentIds = failedAttachmentIds - cleanId,
            refreshingAttachmentIds = refreshingAttachmentIds - cleanId,
        )
    }
}

private fun ThreadAttachmentOpenTarget.matchesUrl(candidate: String): Boolean =
    url == candidate || thumbnailUrl == candidate || rasterPreviewUrl == candidate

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
    private val thumbnailUpgradedIds = mutableSetOf<String>()
    private var pendingDebounceMillis: Long = debounceMillis
    private var flight: Job? = null

    fun request(attachmentId: String) {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return
        val owner = ownerProvider()?.normalizedOrNull()
        if (owner != null) {
            val cacheKey = RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline")
            val cachedTarget = urlCache.getTarget(cacheKey)
            if (cachedTarget != null) {
                val (begun, _) = readState().beginRequest(cleanId)
                writeState(begun.resolveTarget(cleanId, cachedTarget))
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
    fun peekCachedUrl(attachmentId: String): String? =
        peekCachedTarget(attachmentId)?.url

    /** Synchronous full target cache peek (`{ url, expiresAt, thumbnailUrl?, rasterPreviewUrl? }`). */
    fun peekCachedTarget(attachmentId: String): ThreadAttachmentOpenTarget? {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return null
        val owner = ownerProvider()?.normalizedOrNull() ?: return null
        return urlCache.getTarget(RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline"))
    }

    /** Clears a failed/stale inline fallback state and re-requests the URL (explicit tap-to-retry). */
    fun retry(attachmentId: String) {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return
        synchronized(lock) {
            retriedIds.remove(cleanId)
            thumbnailUpgradedIds.remove(cleanId)
        }
        ownerProvider()?.normalizedOrNull()?.let { owner ->
            urlCache.invalidate(RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline"))
        }
        writeState(readState().invalidate(cleanId))
        request(cleanId)
    }

    /**
     * #raft-architecture:#56: called when `message:updated` flips `hasThumbnail` to `true` after
     * async direct-upload thumbnail generation finishes. Drops a stale no-thumbnail cache entry
     * once and fetches the fresh `{ url, thumbnailUrl?, rasterPreviewUrl? }` bundle in a coalesced batch.
     */
    fun upgradeToThumbnail(attachmentId: String): Boolean {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return false
        val currentState = readState()
        if (cleanId in currentState.refreshingAttachmentIds) return false
        val currentTarget = currentState.resolvedTarget(cleanId) ?: peekCachedTarget(cleanId)
        if (currentTarget != null && (!currentTarget.thumbnailUrl.isNullOrBlank() || !currentTarget.rasterPreviewUrl.isNullOrBlank())) {
            return false
        }
        val canUpgrade = synchronized(lock) { thumbnailUpgradedIds.add(cleanId) }
        if (!canUpgrade) return false
        ownerProvider()?.normalizedOrNull()?.let { owner ->
            urlCache.invalidate(RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline"))
        }
        val (nextState, started) = readState().beginRefresh(cleanId)
        if (!started) return false
        writeState(nextState)
        enqueue(cleanId, waitMillis = refreshCoalesceMillis)
        return true
    }

    /**
     * Drops a cached inline or signed-thumbnail URL that failed to load (e.g. expired signature)
     * and schedules one coalesced refetch. Returns `true` when a refresh was started (or is already
     * in flight) so callers keep their loading appearance instead of flashing the failed placeholder.
     */
    fun invalidateAndRetry(attachmentId: String, failedUrl: String): Boolean {
        val cleanId = attachmentId.trim()
        val cleanFailed = failedUrl.trim()
        if (cleanId.isEmpty() || cleanFailed.isEmpty()) return false
        val currentState = readState()
        if (cleanId in currentState.refreshingAttachmentIds) return true
        val currentTarget = currentState.resolvedTarget(cleanId)
        if (currentTarget != null && !currentTarget.matchesUrl(cleanFailed)) return false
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
                    val cacheHits = LinkedHashMap<String, ThreadAttachmentOpenTarget>()
                    val missing = ArrayList<String>(chunk.size)
                    chunk.forEach { id ->
                        val cached = owner?.let { urlCache.getTarget(RaftFilePreviewAttachmentUrlCacheKey(it, id, "inline")) }
                        if (cached != null) cacheHits[id] = cached else missing += id
                    }
                    if (cacheHits.isNotEmpty()) {
                        writeState(readState().resolveTargets(cacheHits))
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
                            val resolvedTargets = LinkedHashMap<String, ThreadAttachmentOpenTarget>()
                            response.data.forEach { (id, target) ->
                                val cleanId = id.trim()
                                val cleanUrl = target.url.trim()
                                if (cleanId.isNotEmpty() && cleanUrl.isNotEmpty()) {
                                    val normalized =
                                        target.copy(
                                            url = cleanUrl,
                                            thumbnailUrl = target.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() },
                                            rasterPreviewUrl = target.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() },
                                        )
                                    resolvedTargets[cleanId] = normalized
                                    if (currentOwner != null) {
                                        urlCache.putTarget(
                                            key = RaftFilePreviewAttachmentUrlCacheKey(currentOwner, cleanId, "inline"),
                                            target = normalized,
                                            expiresAtEpochMillis = parseRaftTimestampEpochMillisOrNull(normalized.expiresAt),
                                            fallbackTtlMillis = RaftFilePreviewAttachmentUrlCache.DefaultInlineFallbackUrlTtlMillis,
                                        )
                                    }
                                }
                            }
                            val unresolved = missing.filter { id -> id !in resolvedTargets }
                            val before = readState()
                            val after = before.resolveTargets(resolvedTargets).markFailed(unresolved)
                            if (after != before) {
                                writeState(after)
                            }
                            logger(
                                "thread_inline_image_fallback status=batch_resolved " +
                                    "requested=${missing.size} resolved=${resolvedTargets.size} unresolved=${unresolved.size}"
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
 * Returns `true` when [url] carries expiring signature query parameters from either Raft's edge
 * media Worker (`exp=` + `sig=`) or S3/R2 presigning (`X-Amz-Signature=` / `X-Amz-Expires=`).
 */
internal fun isSignedExpiringMediaUrl(url: String?): Boolean {
    val clean = url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val queryIndex = clean.indexOf('?')
    if (queryIndex < 0) return false
    val query = clean.substring(queryIndex + 1).substringBefore('#')
    if (query.isEmpty()) return false
    var hasExp = false
    var hasSig = false
    query.split('&').forEach { part ->
        val name = part.substringBefore('=').trim().lowercase()
        when (name) {
            "x-amz-signature", "x-amz-expires" -> return true
            "exp" -> hasExp = true
            "sig" -> hasSig = true
        }
    }
    return hasExp && hasSig
}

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
    val sourceIsThumbnail: Boolean = false,
    /** [source] is the server-rasterized preview (e.g. SVG / HEIC) rather than a 320px thumbnail. */
    val sourceIsRasterPreview: Boolean = false,
)

internal fun threadInlineImageSourcePlan(
    thumbnailUrl: String?,
    fallbackUrl: String?,
    localModel: String?,
    mayAnimate: Boolean = false,
    rasterPreviewUrl: String? = null,
): ThreadInlineImageSourcePlan {
    val thumbnail = thumbnailUrl?.takeIf { it.isNotBlank() }
    val rasterPreview = rasterPreviewUrl?.takeIf { it.isNotBlank() }
    val previewSource = thumbnail ?: rasterPreview
    val previewIsRaster = thumbnail == null && rasterPreview != null
    val fallback = fallbackUrl?.takeIf { it.isNotBlank() }
    val local = localModel?.takeIf { it.isNotBlank() }
    if (local != null) {
        // Only the server thumbnail (a bounded animated WebP) plays. A pending row's thumbnail is
        // the picked file itself: that row shows the local copy, as its sent message does, so the
        // pending -> sent handoff keeps one source (dm:@artin:#210).
        if (mayAnimate && thumbnail != null && !thumbnail.isThreadInlineImagePickedDeviceFile()) {
            return ThreadInlineImageSourcePlan(
                source = thumbnail,
                fallbackSource = local,
                requestRemoteFallback = false,
                sourceIsThumbnail = true,
            )
        }
        return ThreadInlineImageSourcePlan(
            source = local,
            fallbackSource = previewSource ?: fallback,
            requestRemoteFallback = false,
        )
    }
    return ThreadInlineImageSourcePlan(
        source = previewSource,
        fallbackSource = fallback,
        requestRemoteFallback = shouldRequestThreadInlineImageFallbackForMissingThumbnail(previewSource, fallback),
        sourceIsThumbnail = previewSource != null,
        sourceIsRasterPreview = previewIsRaster,
    )
}

/**
 * Largest original an inline image loads by itself when the server has no thumbnail (nor raster
 * preview) for it. Above this the row shows a file-style tile and loads the original on a tap.
 */
internal const val ThreadInlineImageOriginalAutoLoadMaxBytes: Long = 2L * 1024L * 1024L

/**
 * slock#18750: an image the server could not thumbnail (HEIC/HEIF since 12-09, or an upload whose
 * thumbnail failed) must not pull its multi-megabyte original into every message list it scrolls
 * through. True when nothing small can stand in for the original: no local copy on this device,
 * no thumbnail or raster preview (on the message or from the resolved URLs), the message does
 * not say a thumbnail exists ([hasThumbnail] is sent only when one does), and the original is
 * larger than [ThreadInlineImageOriginalAutoLoadMaxBytes]. An unknown size (0) loads as before.
 */
internal fun threadInlineImageDefersLargeOriginal(
    sizeBytes: Long,
    hasThumbnail: Boolean?,
    localModel: String?,
    thumbnailUrl: String?,
    rasterPreviewUrl: String?,
    maxAutoLoadBytes: Long = ThreadInlineImageOriginalAutoLoadMaxBytes,
): Boolean =
    sizeBytes > maxAutoLoadBytes &&
        hasThumbnail != true &&
        localModel.isNullOrBlank() &&
        thumbnailUrl.isNullOrBlank() &&
        rasterPreviewUrl.isNullOrBlank()

/** A file on this device (a pending row's picked / edited image), not a server thumbnail. */
private fun String.isThreadInlineImagePickedDeviceFile(): Boolean {
    val clean = trim().lowercase()
    return clean.startsWith("file:") || clean.startsWith("content:") || clean.startsWith("/") || clean.startsWith("ph:")
}

/**
 * Whether an inline image load error belongs to an expiring signed URL (either a batch-resolved
 * original/thumbnail/raster URL or a message-embedded signed thumbnail URL) and should trigger
 * one cache-invalidating `POST /api/attachments/urls` refresh before showing the failed placeholder.
 *
 * Unsigned legacy public CDN thumbnail URLs keep their immediate placeholder behavior.
 */
internal fun shouldRefetchInlineSignedImageUrlOnError(
    sourcePlan: ThreadInlineImageSourcePlan,
    fallbackUrl: String?,
    failedData: String?,
    resolvedTarget: ThreadAttachmentOpenTarget? = null,
): Boolean {
    val cleanFailed = failedData?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanFailed != null && resolvedTarget != null && resolvedTarget.matchesUrl(cleanFailed)) {
        return true
    }
    if (sourcePlan.sourceIsThumbnail) {
        return cleanFailed != null && isSignedExpiringMediaUrl(cleanFailed)
    }
    val cleanFallback = fallbackUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (sourcePlan.fallbackSource != cleanFallback) return false
    return sourcePlan.source == null || cleanFailed == cleanFallback
}

internal data class ThreadInlineImageFallbackHost(
    val state: ThreadInlineImageFallbackState,
    val requestFallback: (attachmentId: String) -> Unit,
    val onFallbackError: ((attachmentId: String, failedUrl: String) -> Boolean)? = null,
    val retryFallback: ((attachmentId: String) -> Unit)? = null,
    val peekCachedUrl: ((attachmentId: String) -> String?)? = null,
    val peekCachedTarget: ((attachmentId: String) -> ThreadAttachmentOpenTarget?)? = null,
    val upgradeToThumbnail: ((attachmentId: String) -> Boolean)? = null,
)

internal val LocalThreadInlineImageFallbackHost =
    compositionLocalOf<ThreadInlineImageFallbackHost?> { null }
