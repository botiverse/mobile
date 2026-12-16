package build.raft.app

import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.image.parseRaftHttpCacheControl
import build.raft.app.image.raftAttachmentOriginalImageCacheKey
import build.raft.app.image.raftAttachmentRasterPreviewImageCacheKey
import build.raft.app.image.raftAttachmentThumbnailImageCacheKey
import build.raft.app.image.raftImageDiskEntryFresh
import build.raft.app.image.raftImageDiskKeyIsImmutable
import build.raft.app.image.raftImageDiskMetadataFromHttpHeaders
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadInlineAttachmentUrlBatcher
import build.raft.app.thread.ThreadInlineAttachmentUrlRefreshCoalesceMillis
import build.raft.app.thread.ThreadInlineImageFallbackState
import build.raft.app.thread.isSignedExpiringMediaUrl
import build.raft.app.thread.key
import build.raft.app.thread.shouldRefetchInlineSignedImageUrlOnError
import build.raft.app.thread.threadInlineImageShowsFailure
import build.raft.app.thread.threadInlineImageSourcePlan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Product-hypothesis tests for #proj-mobile:#293 (Hands 5971e9ea):
 * 1. Missing-thumbnail image attachments on the same screen issue ONE `POST /api/attachments/urls`
 *    batch request, share the valid signed URL with full-screen preview, and pass the inline image
 *    as preview placeholder so opening preview never black-screens or re-signs.
 * 2. Original attachment images key on attachment id (stable across 5-minute presigned R2 URLs),
 *    and HTTP disk cache honors `Cache-Control` (`max-age`, `immutable`, `no-cache`, `no-store`)
 *    and `ETag` (`304 Not Modified`).
 */
class ThreadInlineImageWebParityTest {
    private val owner =
        AuthenticatedRouteOwner(
            environmentId = "https://api.raft.build",
            accountId = "user-1",
            serverId = "server-1",
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun missingThumbnailAttachmentsInOneScreenSendOneBatchRequestAndShareUrlWithPreview() = runTest {
        val urlCache = RaftFilePreviewAttachmentUrlCache()
        var state = ThreadInlineImageFallbackState()
        val batches = mutableListOf<List<String>>()
        val batcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { owner },
                urlCache = urlCache,
                fetchBatch = { ids ->
                    batches += ids
                    ThreadApiResult.Success(
                        ids.associateWith { id ->
                            ThreadAttachmentOpenTarget(
                                url = "https://r2.example/$id.png?X-Amz-Signature=sig-$id",
                                expiresAt = null,
                            )
                        }
                    )
                },
                readState = { state },
                writeState = { state = it },
                debounceMillis = 30L,
            )

        // Four missing-thumbnail images mount on the same screen: must coalesce into ONE batch call.
        listOf("att-1", "att-2", "att-3", "att-4").forEach(batcher::request)
        advanceUntilIdle()

        assertEquals(1, batches.size, "same-screen missing-thumbnail images must issue one batch request")
        assertEquals(listOf("att-1", "att-2", "att-3", "att-4"), batches.single())

        // The shared preview URL cache holds the exact signed inline URL (zero re-sign on tap).
        val cachedUrl = urlCache.get(RaftFilePreviewAttachmentUrlCacheKey(owner, "att-1", "inline"))
        assertEquals("https://r2.example/att-1.png?X-Amz-Signature=sig-att-1", cachedUrl)

        // Opening full-screen preview starts on the inline image as placeholder instead of blank,
        // and gallery resolution accepts the same URL on cache hit instead of discarding it.
        val attachment =
            RaftThreadAttachmentItem(
                id = "att-1",
                name = "screenshot.png",
                mimeType = "image/png",
                sizeLabel = "1.2 MB",
                thumbnailUrl = null,
            )
        val previewPayload =
            attachment.toThreadAttachmentLazyPreviewPayload(
                kind = "image",
                imageGallery = listOf(attachment),
                imageGalleryIndex = 0,
                inlineImageUrlsByAttachmentId = state.resolvedUrls,
            )
        assertEquals(cachedUrl, previewPayload.imageUrl)
        assertEquals(cachedUrl, previewPayload.currentImageThumbnailUrl())
        assertTrue(previewPayload.raftFilePreviewShowsImage())

        val resolvedPayload = previewPayload.copy(kind = "image", imageUrl = cachedUrl, error = null)
        val galleryState =
            RaftFilePreviewImageGalleryResolutionState()
                .completeResolution(requestPayload = previewPayload, resolvedPayload = resolvedPayload)
        assertEquals(resolvedPayload, galleryState.resolvedPayloadByAttachmentId["att-1"])

        // An expired inline URL load failure invalidates the cache and triggers one fresh re-sign.
        batcher.invalidateAndRetry("att-1", cachedUrl!!)
        advanceUntilIdle()
        assertEquals(2, batches.size)
        assertEquals(listOf("att-1"), batches.last())

        // Owner sign-out / account switch while a batch POST is in flight drops the stale result.
        var activeOwner: AuthenticatedRouteOwner? = owner
        val fencedCache = RaftFilePreviewAttachmentUrlCache()
        var fencedState = ThreadInlineImageFallbackState()
        val fencedBatcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { activeOwner },
                urlCache = fencedCache,
                fetchBatch = { ids ->
                    activeOwner = null
                    ThreadApiResult.Success(
                        ids.associateWith { id -> ThreadAttachmentOpenTarget("https://r2.example/$id.png", null) }
                    )
                },
                readState = { fencedState },
                writeState = { fencedState = it },
                debounceMillis = 10L,
            )
        fencedBatcher.request("att-signed-out")
        advanceUntilIdle()
        assertNull(fencedCache.get(RaftFilePreviewAttachmentUrlCacheKey(owner, "att-signed-out", "inline")))
        assertNull(fencedState.resolvedUrls["att-signed-out"])
    }

    @Test
    fun originalAttachmentKeySurvivesUrlResignAndDiskPolicyHonorsHttpCacheHeaders() {
        val key = assertNotNull(raftAttachmentOriginalImageCacheKey("4239508c-1111-4222-8333-444444444444"))
        assertTrue(raftImageDiskKeyIsImmutable(key))
        assertEquals(key, raftAttachmentOriginalImageCacheKey("4239508c-1111-4222-8333-444444444444"))

        // Cache-Control: no-store must never persist on disk.
        assertNull(
            raftImageDiskMetadataFromHttpHeaders(
                mimeType = "image/png",
                cacheControlHeader = "private, no-store",
                eTag = "\"v1\"",
                lastModified = null,
                ageSeconds = null,
                nowEpochMillis = 1_000_000L,
            )
        )

        // Cache-Control: max-age + ETag honors freshness window and refreshes on 304 without re-download.
        val parsed = parseRaftHttpCacheControl("public, max-age=600, immutable")
        assertTrue(parsed.immutable)
        assertEquals(600L, parsed.maxAgeSeconds)

        val meta =
            assertNotNull(
                raftImageDiskMetadataFromHttpHeaders(
                    mimeType = "image/webp",
                    cacheControlHeader = "public, max-age=120",
                    eTag = "\"etag-1\"",
                    lastModified = null,
                    ageSeconds = 20L,
                    nowEpochMillis = 1_000_000L,
                )
            )
        assertTrue(raftImageDiskEntryFresh(meta, expires = true, nowEpochMillis = 1_050_000L))
        assertFalse(raftImageDiskEntryFresh(meta, expires = true, nowEpochMillis = 1_100_001L))
        assertFalse(raftImageDiskEntryFresh(meta, expires = true, nowEpochMillis = 999_999L), "backwards clock jump must revalidate")

        // Very large max-age saturates without overflowing negative.
        val hugeMeta =
            assertNotNull(
                raftImageDiskMetadataFromHttpHeaders(
                    mimeType = "image/png",
                    cacheControlHeader = "public, max-age=9223372036854775807",
                    eTag = null,
                    lastModified = null,
                    ageSeconds = 0L,
                    nowEpochMillis = 1_000_000L,
                )
            )
        assertTrue(raftImageDiskEntryFresh(hugeMeta, expires = true, nowEpochMillis = 2_000_000L))

        val refreshed =
            meta.refreshedOnNotModified(
                cacheControlHeader = "public, max-age=300",
                eTag = null,
                lastModified = null,
                ageSeconds = 0L,
                nowEpochMillis = 1_200_000L,
            )
        assertEquals("\"etag-1\"", refreshed.eTag)
        assertTrue(raftImageDiskEntryFresh(refreshed, expires = true, nowEpochMillis = 1_400_000L))

        // Cache-Control: no-cache always requires conditional revalidation.
        val noCacheMeta =
            assertNotNull(
                raftImageDiskMetadataFromHttpHeaders(
                    mimeType = "image/png",
                    cacheControlHeader = "no-cache",
                    eTag = "\"etag-2\"",
                    lastModified = null,
                    ageSeconds = null,
                    nowEpochMillis = 1_000_000L,
                )
            )
        assertFalse(raftImageDiskEntryFresh(noCacheMeta, expires = true, nowEpochMillis = 1_000_001L))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun batchFailuresExceptionsAndOmissionsMarkFailedWithRetryAndSyncPeekWorksOnFrame1() = runTest {
        val urlCache = RaftFilePreviewAttachmentUrlCache()
        var state = ThreadInlineImageFallbackState()
        var mode = "partial"
        var batchCalls = 0
        val batcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { owner },
                urlCache = urlCache,
                fetchBatch = { ids ->
                    batchCalls += 1
                    when (mode) {
                        "partial" ->
                            ThreadApiResult.Success(
                                mapOf(
                                    "att-ok" to ThreadAttachmentOpenTarget("https://r2.example/att-ok.png", null),
                                    "att-blank" to ThreadAttachmentOpenTarget("   ", null),
                                )
                            )
                        "failure" -> ThreadApiResult.Failure(code = 500, contractCode = "internal")
                        "throw" -> throw IllegalStateException("network boom")
                        else ->
                            ThreadApiResult.Success(
                                ids.associateWith { id ->
                                    ThreadAttachmentOpenTarget("https://r2.example/$id-recovered.png", null)
                                }
                            )
                    }
                },
                readState = { state },
                writeState = { state = it },
                debounceMillis = 10L,
            )

        // 1. Success omitting att-missing and returning blank url for att-blank marks both failed.
        listOf("att-ok", "att-blank", "att-missing").forEach(batcher::request)
        advanceUntilIdle()
        assertEquals("https://r2.example/att-ok.png", state.resolvedUrls["att-ok"])
        assertEquals("https://r2.example/att-ok.png", batcher.peekCachedUrl("att-ok"))
        assertFalse("att-ok" in state.failedAttachmentIds)
        assertTrue("att-blank" in state.failedAttachmentIds)
        assertTrue("att-missing" in state.failedAttachmentIds)
        assertTrue(
            threadInlineImageShowsFailure(
                sourceCount = 0,
                failedSources = 0,
                awaitingRemoteFallback = false,
            ),
            "failed attachment must show failed placeholder instead of blank forever",
        )

        // 2. API Failure marks requested IDs failed.
        mode = "failure"
        batcher.request("att-fail")
        advanceUntilIdle()
        assertTrue("att-fail" in state.failedAttachmentIds)

        // 3. Non-cancellation exception marks requested IDs failed instead of hanging blank forever.
        mode = "throw"
        batcher.request("att-throw")
        advanceUntilIdle()
        assertTrue("att-throw" in state.failedAttachmentIds)

        // 4. Explicit retry clears failed state and resolves when backend recovers.
        mode = "recover"
        batcher.retry("att-throw")
        advanceUntilIdle()
        assertFalse("att-throw" in state.failedAttachmentIds)
        assertEquals("https://r2.example/att-throw-recovered.png", state.resolvedUrls["att-throw"])
        assertEquals("https://r2.example/att-throw-recovered.png", batcher.peekCachedUrl("att-throw"))
        assertEquals(4, batchCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun firstLoadErrorRefetchesSignedUrlOnceEvenWhenIdenticalAndStopsOnSecondFailure() = runTest {
        val urlCache = RaftFilePreviewAttachmentUrlCache()
        var state = ThreadInlineImageFallbackState()
        val batches = mutableListOf<List<String>>()
        val holdRefresh = CompletableDeferred<Unit>()
        var mode = "initial"
        val batcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { owner },
                urlCache = urlCache,
                fetchBatch = { ids ->
                    batches += ids
                    if (mode == "held_fresh" || mode == "same") {
                        holdRefresh.await()
                    }
                    val suffix = if (mode == "held_fresh") "v2" else "v1"
                    ThreadApiResult.Success(
                        ids.associateWith { id ->
                            ThreadAttachmentOpenTarget(
                                url = "https://r2.example/$id-$suffix.png",
                                expiresAt = null,
                            )
                        }
                    )
                },
                readState = { state },
                writeState = { state = it },
                debounceMillis = 10L,
                refreshCoalesceMillis = ThreadInlineAttachmentUrlRefreshCoalesceMillis,
            )

        // Initial load resolves v1.
        batcher.request("att-1")
        advanceUntilIdle()
        assertEquals("https://r2.example/att-1-v1.png", state.resolvedUrls["att-1"])
        assertEquals(1, state.resolutionAttempts["att-1"])
        assertEquals(1, batches.size)

        // First load error: cache invalidated, tile enters refreshing state (stays in loading appearance).
        mode = "same"
        assertTrue(batcher.invalidateAndRetry("att-1", "https://r2.example/att-1-v1.png"))
        assertNull(urlCache.get(RaftFilePreviewAttachmentUrlCacheKey(owner, "att-1", "inline")))
        assertTrue("att-1" in state.refreshingAttachmentIds)
        assertNull(state.resolvedUrls["att-1"])
        assertFalse("att-1" in state.failedAttachmentIds)
        assertFalse(
            threadInlineImageShowsFailure(sourceCount = 0, failedSources = 0, awaitingRemoteFallback = true),
            "refreshing tile must keep loading appearance rather than showing failed placeholder",
        )

        // Duplicate error call while refresh is still in flight returns true without a second request.
        assertTrue(batcher.invalidateAndRetry("att-1", "https://r2.example/att-1-v1.png"))

        // Release refetch returning the IDENTICAL URL (minted within the same second):
        // resolutionAttempts must increment so the surface remounts and retries once.
        holdRefresh.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, batches.size)
        assertEquals(listOf("att-1"), batches.last())
        assertFalse("att-1" in state.refreshingAttachmentIds)
        assertEquals("https://r2.example/att-1-v1.png", state.resolvedUrls["att-1"])
        assertEquals(2, state.resolutionAttempts["att-1"], "identical refetched URL must still bump attempt key")

        // Second load error does NOT refetch again and returns false so tile shows placeholder.
        assertFalse(batcher.invalidateAndRetry("att-1", "https://r2.example/att-1-v1.png"))
        advanceUntilIdle()
        assertEquals(2, batches.size, "one automatic refetch only")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedOrEmptyRefreshClearsRefreshingAndMarksFailed() = runTest {
        val urlCache = RaftFilePreviewAttachmentUrlCache()
        var state = ThreadInlineImageFallbackState()
        var mode = "ok"
        val batcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { owner },
                urlCache = urlCache,
                fetchBatch = { ids ->
                    when (mode) {
                        "ok" ->
                            ThreadApiResult.Success(
                                ids.associateWith { id -> ThreadAttachmentOpenTarget("https://r2.example/$id-1.png", null) }
                            )
                        "failure" -> ThreadApiResult.Failure(code = 503, contractCode = "unavailable")
                        "empty" ->
                            ThreadApiResult.Success(
                                ids.associateWith { ThreadAttachmentOpenTarget("   ", null) }
                            )
                        else -> throw IllegalStateException("refetch boom")
                    }
                },
                readState = { state },
                writeState = { state = it },
                debounceMillis = 10L,
                refreshCoalesceMillis = ThreadInlineAttachmentUrlRefreshCoalesceMillis,
            )

        listOf("att-fail", "att-empty", "att-throw").forEach(batcher::request)
        advanceUntilIdle()

        mode = "failure"
        assertTrue(batcher.invalidateAndRetry("att-fail", "https://r2.example/att-fail-1.png"))
        assertTrue("att-fail" in state.refreshingAttachmentIds)
        advanceUntilIdle()
        assertFalse("att-fail" in state.refreshingAttachmentIds)
        assertTrue("att-fail" in state.failedAttachmentIds)
        assertNull(state.resolvedUrls["att-fail"])

        mode = "empty"
        assertTrue(batcher.invalidateAndRetry("att-empty", "https://r2.example/att-empty-1.png"))
        advanceUntilIdle()
        assertFalse("att-empty" in state.refreshingAttachmentIds)
        assertTrue("att-empty" in state.failedAttachmentIds)

        mode = "throw"
        assertTrue(batcher.invalidateAndRetry("att-throw", "https://r2.example/att-throw-1.png"))
        advanceUntilIdle()
        assertFalse("att-throw" in state.refreshingAttachmentIds)
        assertTrue("att-throw" in state.failedAttachmentIds)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentRefreshesCoalesceWithin50msAndChunkAt50IdLimit() = runTest {
        val urlCache = RaftFilePreviewAttachmentUrlCache()
        var state = ThreadInlineImageFallbackState()
        val batches = mutableListOf<List<String>>()
        val batcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { owner },
                urlCache = urlCache,
                fetchBatch = { ids ->
                    batches += ids
                    ThreadApiResult.Success(
                        ids.associateWith { id -> ThreadAttachmentOpenTarget("https://r2.example/$id-fresh.png", null) }
                    )
                },
                readState = { state },
                writeState = { state = it },
                debounceMillis = 10L,
                refreshCoalesceMillis = 50L,
                maxBatchSize = 50,
            )

        // Seed warm cache entries (simulating Frame-1 peekCachedUrl hits that expired on the server).
        val ids = (1..65).map { index -> "att-$index" }
        ids.forEach { id ->
            urlCache.put(
                key = RaftFilePreviewAttachmentUrlCacheKey(owner, id, "inline"),
                url = "https://r2.example/$id-stale.png",
                fallbackTtlMillis = RaftFilePreviewAttachmentUrlCache.DefaultInlineFallbackUrlTtlMillis,
            )
        }

        // First half fails at t=0ms; second half fails at t=35ms (inside the 50ms coalesce window).
        ids.take(30).forEach { id ->
            assertTrue(batcher.invalidateAndRetry(id, "https://r2.example/$id-stale.png"))
        }
        advanceTimeBy(35L)
        runCurrent()
        assertEquals(0, batches.size, "refresh must still be coalescing before 50ms")

        ids.drop(30).forEach { id ->
            assertTrue(batcher.invalidateAndRetry(id, "https://r2.example/$id-stale.png"))
        }
        advanceTimeBy(14L)
        runCurrent()
        assertEquals(0, batches.size, "refresh must still be coalescing at 49ms")

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, batches.size, "65 coalesced refresh IDs must chunk at the 50-id server limit")
        assertEquals(50, batches[0].size)
        assertEquals(15, batches[1].size)
        assertEquals(ids, batches[0] + batches[1])
        ids.forEach { id ->
            assertEquals("https://r2.example/$id-fresh.png", state.resolvedUrls[id])
            assertEquals(1, state.resolutionAttempts[id])
            assertFalse(id in state.refreshingAttachmentIds)
        }
    }

    @Test
    fun thumbnailSourcesNeverTriggerSignedUrlRefetch() {
        val thumbnailPlan =
            threadInlineImageSourcePlan(
                thumbnailUrl = "https://cdn.example/thumb.png",
                fallbackUrl = null,
                localModel = null,
            )
        assertFalse(
            shouldRefetchInlineSignedImageUrlOnError(
                sourcePlan = thumbnailPlan,
                fallbackUrl = null,
                failedData = "https://cdn.example/thumb.png",
            )
        )
        assertFalse(
            shouldRefetchInlineSignedImageUrlOnError(
                sourcePlan =
                    threadInlineImageSourcePlan(
                        thumbnailUrl = "https://cdn.example/thumb.png",
                        fallbackUrl = "https://r2.example/full.png",
                        localModel = null,
                    ),
                fallbackUrl = "https://r2.example/full.png",
                failedData = "https://cdn.example/thumb.png",
            ),
            "thumbnail-backed image must not trigger signed-URL refetch",
        )

        val signedUrlPlan =
            threadInlineImageSourcePlan(
                thumbnailUrl = null,
                fallbackUrl = "https://r2.example/att-1.png",
                localModel = null,
            )
        assertTrue(
            shouldRefetchInlineSignedImageUrlOnError(
                sourcePlan = signedUrlPlan,
                fallbackUrl = "https://r2.example/att-1.png",
                failedData = "https://r2.example/att-1.png",
            )
        )

        val localWithSignedFallbackPlan =
            threadInlineImageSourcePlan(
                thumbnailUrl = null,
                fallbackUrl = "https://r2.example/att-1.png",
                localModel = "raft-sent-attachment:att-1",
            )
        assertFalse(
            shouldRefetchInlineSignedImageUrlOnError(
                sourcePlan = localWithSignedFallbackPlan,
                fallbackUrl = "https://r2.example/att-1.png",
                failedData = "raft-sent-attachment:att-1",
            ),
            "local copy failure should fall back to signed URL first, not invalidate it",
        )
        assertTrue(
            shouldRefetchInlineSignedImageUrlOnError(
                sourcePlan = localWithSignedFallbackPlan,
                fallbackUrl = "https://r2.example/att-1.png",
                failedData = "https://r2.example/att-1.png",
            ),
            "signed URL fallback failure after local copy should refetch once",
        )
    }

    @Test
    fun thumbnailAndRasterPreviewCacheKeysAreStableImmutableAndDistinctFromOriginal() {
        val id = "4239508c-1111-4222-8333-444444444444"
        val origKey = assertNotNull(raftAttachmentOriginalImageCacheKey(id))
        val thumbKey = assertNotNull(raftAttachmentThumbnailImageCacheKey(id))
        val rasterKey = assertNotNull(raftAttachmentRasterPreviewImageCacheKey(id))
        assertTrue(raftImageDiskKeyIsImmutable(origKey))
        assertTrue(raftImageDiskKeyIsImmutable(thumbKey))
        assertTrue(raftImageDiskKeyIsImmutable(rasterKey))
        assertEquals(3, setOf(origKey, thumbKey, rasterKey).size)
    }

    @Test
    fun signedExpiringThumbnailTriggersOneShotRefetchWhileUnsignedCdnDoesNot() {
        val signedThumb = "https://media.raftusercontent.com/t/att-1?kid=k1&exp=1799999999&sig=abc123"
        val presignedR2 = "https://r2.example/t/att-1?X-Amz-Signature=deadbeef&X-Amz-Expires=300"
        val unsignedCdn = "https://cdn.example/thumbs/att-1.webp"

        assertTrue(isSignedExpiringMediaUrl(signedThumb))
        assertTrue(isSignedExpiringMediaUrl(presignedR2))
        assertFalse(isSignedExpiringMediaUrl(unsignedCdn))

        val signedThumbPlan =
            threadInlineImageSourcePlan(
                thumbnailUrl = signedThumb,
                fallbackUrl = null,
                localModel = null,
            )
        assertTrue(
            shouldRefetchInlineSignedImageUrlOnError(
                sourcePlan = signedThumbPlan,
                fallbackUrl = null,
                failedData = signedThumb,
            ),
            "expired signed thumbnail URL must trigger one-shot refresh via POST /api/attachments/urls",
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun batcherResolvesSignedThumbnailBundleRefreshesOnThumbnailErrorAndUpgradesOnceOnHasThumbnail() = runTest {
        val urlCache = RaftFilePreviewAttachmentUrlCache()
        var state = ThreadInlineImageFallbackState()
        val batches = mutableListOf<List<String>>()
        var callCount = 0
        val batcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { owner },
                urlCache = urlCache,
                fetchBatch = { ids ->
                    batches += ids
                    callCount += 1
                    val targets =
                        ids.associateWith { id ->
                            when (callCount) {
                                1 ->
                                    // First fetch: direct upload before async thumbnail finished.
                                    ThreadAttachmentOpenTarget(
                                        url = "https://media.raftusercontent.com/o/$id?exp=100&sig=o1",
                                        expiresAt = null,
                                        thumbnailUrl = null,
                                        rasterPreviewUrl = null,
                                    )
                                2 ->
                                    // Second fetch (hasThumbnail upgrade): signed thumbnail is now ready.
                                    ThreadAttachmentOpenTarget(
                                        url = "https://media.raftusercontent.com/o/$id?exp=200&sig=o2",
                                        expiresAt = null,
                                        thumbnailUrl = "https://media.raftusercontent.com/t/$id?exp=200&sig=t2",
                                        rasterPreviewUrl = null,
                                    )
                                else ->
                                    // Third fetch (403 refresh on expired signed thumbnail).
                                    ThreadAttachmentOpenTarget(
                                        url = "https://media.raftusercontent.com/o/$id?exp=300&sig=o3",
                                        expiresAt = null,
                                        thumbnailUrl = "https://media.raftusercontent.com/t/$id?exp=300&sig=t3",
                                        rasterPreviewUrl = null,
                                    )
                            }
                        }
                    ThreadApiResult.Success(targets)
                },
                readState = { state },
                writeState = { state = it },
                debounceMillis = 10L,
                refreshCoalesceMillis = 10L,
            )

        // 1. Initial missing-thumbnail request resolves original URL.
        batcher.request("att-async")
        advanceUntilIdle()
        assertEquals(1, batches.size)
        assertNull(state.resolvedTarget("att-async")?.thumbnailUrl)
        assertEquals("https://media.raftusercontent.com/o/att-async?exp=100&sig=o1", state.resolvedUrls["att-async"])

        // 2. message:updated flips hasThumbnail=true -> upgrades once to signed thumbnail.
        assertTrue(batcher.upgradeToThumbnail("att-async"))
        advanceUntilIdle()
        assertEquals(2, batches.size)
        assertEquals(
            "https://media.raftusercontent.com/t/att-async?exp=200&sig=t2",
            state.resolvedTarget("att-async")?.thumbnailUrl,
        )
        assertEquals(
            "https://media.raftusercontent.com/t/att-async?exp=200&sig=t2",
            batcher.peekCachedTarget("att-async")?.thumbnailUrl,
        )
        // Repeat upgrade call is a no-op (zero storm on unrelated message:updated).
        assertFalse(batcher.upgradeToThumbnail("att-async"))

        // 3. Expired signed thumbnail errors -> invalidates shared bundle and refreshes once.
        assertTrue(
            batcher.invalidateAndRetry(
                "att-async",
                "https://media.raftusercontent.com/t/att-async?exp=200&sig=t2",
            )
        )
        advanceUntilIdle()
        assertEquals(3, batches.size)
        assertEquals(
            "https://media.raftusercontent.com/t/att-async?exp=300&sig=t3",
            state.resolvedTarget("att-async")?.thumbnailUrl,
        )
        // Second error on the refreshed thumbnail does NOT infinite-loop.
        assertFalse(
            batcher.invalidateAndRetry(
                "att-async",
                "https://media.raftusercontent.com/t/att-async?exp=300&sig=t3",
            )
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun retryFailedRecoversAttachmentsThatFailedWhileOffline() = runTest {
        val urlCache = RaftFilePreviewAttachmentUrlCache()
        var state = ThreadInlineImageFallbackState()
        var online = false
        val batcher =
            ThreadInlineAttachmentUrlBatcher(
                coroutineScope = this,
                ownerProvider = { owner },
                urlCache = urlCache,
                fetchBatch = { ids ->
                    if (!online) {
                        ThreadApiResult.Failure(code = 0, contractCode = "network_error")
                    } else {
                        ThreadApiResult.Success(
                            ids.associateWith { id ->
                                ThreadAttachmentOpenTarget(
                                    url = "https://media.raftusercontent.com/o/$id?exp=200&sig=ok",
                                    expiresAt = null,
                                )
                            }
                        )
                    }
                },
                readState = { state },
                writeState = { state = it },
                debounceMillis = 10L,
                refreshCoalesceMillis = 10L,
            )

        // Network drops right after message arrives: URL resolution fails and records failedAttachmentIds.
        batcher.request("att-sticker")
        advanceUntilIdle()
        assertTrue("att-sticker" in state.failedAttachmentIds)
        assertNull(state.resolvedTarget("att-sticker"))

        // Network recovers: retryFailed clears failed state and resolves the attachment without reopening chat.
        online = true
        assertEquals(1, batcher.retryFailed())
        advanceUntilIdle()
        assertFalse("att-sticker" in state.failedAttachmentIds)
        assertEquals(
            "https://media.raftusercontent.com/o/att-sticker?exp=200&sig=ok",
            state.resolvedUrls["att-sticker"],
        )
        assertEquals(0, batcher.retryFailed(), "nothing left to retry once resolved")
    }
}
