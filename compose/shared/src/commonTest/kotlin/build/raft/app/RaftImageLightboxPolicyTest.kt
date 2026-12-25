package build.raft.app

import androidx.compose.ui.input.key.Key
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The desktop / wide image lightbox's pure rules (RaftImageLightbox.kt). */
class RaftImageLightboxPolicyTest {
    @Test
    fun desktopAlwaysAndOtherWindowsFromTheDualPaneWidth() {
        assertTrue(raftImageLightboxEnabled(finePointer = true, windowWidthDp = 600f))
        assertTrue(raftImageLightboxEnabled(finePointer = false, windowWidthDp = DualPaneMinimumWidthDp))
        assertFalse(raftImageLightboxEnabled(finePointer = false, windowWidthDp = 411f), "phones keep the full-page viewer")
    }

    @Test
    fun keysAndStepsStopAtTheEnds() {
        assertEquals(RaftImageLightboxKeyAction.Previous, raftImageLightboxKeyAction(Key.DirectionLeft))
        assertEquals(RaftImageLightboxKeyAction.Next, raftImageLightboxKeyAction(Key.DirectionRight))
        assertEquals(RaftImageLightboxKeyAction.Close, raftImageLightboxKeyAction(Key.Escape))
        assertNull(raftImageLightboxKeyAction(Key.Spacebar))
        assertEquals(0, raftImageLightboxStep(index = 0, count = 3, delta = -1))
        assertEquals(1, raftImageLightboxStep(index = 0, count = 3, delta = 1))
        assertEquals(2, raftImageLightboxStep(index = 2, count = 3, delta = 1))
    }

    @Test
    fun theRequestSpansTheConversationOldestFirstAndSkipsRetractedMessages() {
        fun image(id: String) = RaftThreadAttachmentItem(id = id, name = "$id.png", mimeType = "image/png")
        val messages =
            listOf(
                RaftThreadMessageItem(id = "m1", authorId = "a", authorName = "Artin", timestampLabel = "14:00", attachments = listOf(image("i1"), RaftThreadAttachmentItem(id = "d1", name = "notes.pdf", mimeType = "application/pdf"))),
                RaftThreadMessageItem(id = "m2", authorId = "b", authorName = "Ghost", deletedAt = "2026-10-29T00:00:00Z", attachments = listOf(image("gone"))),
                RaftThreadMessageItem(id = "m3", authorId = "c", authorName = "Lagoon", timestampLabel = "14:05", attachments = listOf(image("i2"), image("i3")))
            )
        val request = raftImageLightboxRequestFor(messages, "i2") { it.mimeType.startsWith("image/") }
        requireNotNull(request)
        assertEquals(listOf("i1", "i2", "i3"), request.items.map { it.attachment.id })
        assertEquals(1, request.index)
        assertEquals("Lagoon", request.items[1].senderName)
        assertEquals("14:05", request.items[1].timeLabel)
        assertNull(raftImageLightboxRequestFor(messages, "gone") { true })
    }

    @Test
    fun svgAndHeicPreviewUrlPickerPrefersRasterPreviewAndNeverReturnsRawUrl() {
        assertTrue(isSvgImageMimeType("image/svg+xml; charset=utf-8"))
        assertTrue(isSvgImageMimeType("", "diagram.svg"))
        assertTrue(isHeicImageMimeType("image/heic"))
        assertTrue(isRasterOnlyImagePreview("image/svg+xml"))
        assertTrue(isRasterOnlyImagePreview("image/heif"))
        assertFalse(isRasterOnlyImagePreview("image/png"))

        val withLarge =
            ThreadAttachmentOpenTarget(
                url = "/raw/tiger.svg",
                expiresAt = "2999-01-01T00:00:00.000Z",
                thumbnailUrl = "/thumb/tiger.webp",
                rasterPreviewUrl = "/large/tiger.webp",
            )
        assertEquals("/large/tiger.webp", pickAttachmentLightboxPreviewUrl(withLarge, rasterOnly = true, preferRasterPreview = true))
        assertEquals("/thumb/tiger.webp", pickAttachmentLightboxPreviewUrl(withLarge, rasterOnly = true, preferRasterPreview = false))
        assertEquals("/raw/tiger.svg", pickAttachmentLightboxPreviewUrl(withLarge, rasterOnly = false))

        val rawOnly = ThreadAttachmentOpenTarget(url = "/raw/plain.svg", expiresAt = null)
        assertNull(pickAttachmentLightboxPreviewUrl(rawOnly, rasterOnly = true, preferRasterPreview = true))
        assertEquals("/raw/plain.svg", pickAttachmentLightboxPreviewUrl(rawOnly, rasterOnly = false))

        // Phone full-screen preview (`withImageUrlResult`) also prefers rasterPreviewUrl and keeps thumbnail on SVG.
        val svgPayload =
            RaftFilePreviewPayload(
                kind = "loading",
                requestedKind = "image",
                source = RaftFilePreviewSourceThreadAttachment,
                attachmentId = "tiger.svg",
                name = "tiger.svg",
                externalFileName = "tiger.svg",
                externalMimeType = "image/svg+xml",
                imageUrl = "/thumb/tiger.webp",
            )
        val upgraded = svgPayload.withImageUrlResult(ThreadApiResult.Success(withLarge))
        assertEquals("/large/tiger.webp", upgraded.imageUrl)
        assertTrue(upgraded.imageUrlIsRasterPreview)
        assertFalse(upgraded.forceRefreshImageUrl)
        assertFalse(upgraded.imageFullLoadFailed)

        val keptThumb = svgPayload.withImageUrlResult(ThreadApiResult.Success(rawOnly))
        assertEquals("/thumb/tiger.webp", keptThumb.imageUrl)
        assertFalse(keptThumb.imageUrlIsRasterPreview)
        assertFalse(keptThumb.imageFullLoadFailed, "no rasterPreviewUrl on server is not a load failure")

        // Retry from a failed expired raster/thumbnail sets forceRefreshImageUrl so loadPreview bypasses stale shortcuts.
        val retried = upgraded.copy(imageFullLoadFailed = true).withImageFullLoadRetry()
        assertTrue(retried.forceRefreshImageUrl)
        assertFalse(retried.imageFullLoadFailed)

        // Gallery neighbor keep-alive never assigns originalCacheKey or rasterPreviewCacheKey to a 320px HEIC/SVG thumbnail.
        val galleryPayload =
            RaftFilePreviewPayload(
                kind = "image",
                source = RaftFilePreviewSourceThreadAttachment,
                attachmentId = "current.png",
                imageGallery =
                    listOf(
                        RaftFilePreviewGalleryImage(attachmentId = "current.png", name = "current.png", mimeType = "image/png"),
                        RaftFilePreviewGalleryImage(
                            attachmentId = "neighbor.heic",
                            name = "neighbor.heic",
                            mimeType = "image/heic",
                            thumbnailUrl = "/thumb/neighbor.heic.webp",
                            inlineUrl = "/thumb/neighbor.heic.signed.webp",
                        ),
                    ),
                imageGalleryIndex = 0,
            )
        val resolvedThumbPayload =
            RaftFilePreviewPayload(
                kind = "image",
                source = RaftFilePreviewSourceThreadAttachment,
                attachmentId = "neighbor.heic",
                name = "neighbor.heic",
                externalMimeType = "image/heic",
                imageUrl = "/thumb/neighbor.heic.fresh.webp",
                imageUrlIsRasterPreview = false,
            )
        val keepAlive = galleryPayload.imageGalleryKeepAliveEntries(mapOf("neighbor.heic" to resolvedThumbPayload))
        val originalKey = build.raft.app.image.raftAttachmentOriginalImageCacheKey("neighbor.heic")
        val rasterKey = build.raft.app.image.raftAttachmentRasterPreviewImageCacheKey("neighbor.heic")
        val thumbKey = build.raft.app.image.raftAttachmentThumbnailImageCacheKey("neighbor.heic")
        assertTrue(keepAlive.none { it.second == originalKey }, "HEIC neighbor must never key under originalCacheKey: $keepAlive")
        assertTrue(keepAlive.none { it.second == rasterKey }, "HEIC thumbnail must never poison rasterPreviewCacheKey: $keepAlive")
        assertTrue(keepAlive.any { it.first == "/thumb/neighbor.heic.fresh.webp" && it.second == thumbKey })
    }

    @Test
    fun lightboxTargetResolverRefreshesExpiredCachedEntryAndSupportsForceRefresh() = runTest {
        val owner = AuthenticatedRouteOwner("env", "acct", "srv")
        val cache = RaftFilePreviewAttachmentUrlCache()
        var now = 1_700_000_000_000L
        cache.currentEpochMillis = { now }
        val key = RaftFilePreviewAttachmentUrlCacheKey(owner, "old.svg", "inline")

        // Seed cache with an entry that is valid at `now` (expires in 120s).
        val staleTarget =
            ThreadAttachmentOpenTarget(
                url = "/raw/old.svg",
                expiresAt = "2023-11-14T22:15:20.000Z", // 1_700_000_120_000L
                rasterPreviewUrl = "/large/expired.webp",
            )
        cache.putTarget(key, staleTarget, expiresAtEpochMillis = now + 120_000L)

        var fetchCount = 0
        val freshTarget =
            ThreadAttachmentOpenTarget(
                url = "/raw/old.svg",
                expiresAt = "2999-01-01T00:00:00.000Z",
                rasterPreviewUrl = "/large/fresh.webp",
            )
        suspend fun resolve(forceRefresh: Boolean) =
            resolveAttachmentLightboxTarget(
                owner = owner,
                attachmentId = "old.svg",
                forceRefresh = forceRefresh,
                priority = DataRequestPriority.Visible,
                fetchUrl = { _, _ ->
                    fetchCount += 1
                    ThreadApiResult.Success(freshTarget)
                },
                cache = cache,
                nowEpochMillis = { now },
            )

        // Fresh cache hit does not hit network.
        assertEquals("/large/expired.webp", resolve(forceRefresh = false)?.rasterPreviewUrl)
        assertEquals(0, fetchCount)

        // Wall-clock advances past `expiresAt`: expired entry is invalidated and re-fetched.
        now += 121_000L
        assertTrue(isAttachmentOpenTargetExpired(staleTarget, now))
        assertEquals("/large/fresh.webp", resolve(forceRefresh = false)?.rasterPreviewUrl)
        assertEquals(1, fetchCount)

        // Explicit forceRefresh bypasses fresh cache and fetches again.
        assertEquals("/large/fresh.webp", resolve(forceRefresh = true)?.rasterPreviewUrl)
        assertEquals(2, fetchCount)
    }
}
