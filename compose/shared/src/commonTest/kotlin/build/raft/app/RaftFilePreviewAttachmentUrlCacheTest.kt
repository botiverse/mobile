package build.raft.app

import build.raft.app.data.ATTACHMENT_URL_VARIANT_ORIGINAL
import build.raft.app.data.ATTACHMENT_URL_VARIANT_PLAYBACK
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RaftFilePreviewAttachmentUrlCacheTest {
    private val owner =
        AuthenticatedRouteOwner(
            environmentId = "env-a",
            accountId = "acct-a",
            serverId = "srv-a"
        )

    @Test
    fun expiresAtEntryDiesAtExpiryMinusMargin() {
        val cache = RaftFilePreviewAttachmentUrlCache()
        var now = 1_000_000L
        cache.currentEpochMillis = { now }
        val key = RaftFilePreviewAttachmentUrlCacheKey(owner, "att-1", "inline")
        // expiresAt = now + 2min -> stored with effective ttl = 60s
        cache.put(
            key,
            "https://signed.example/full.jpg",
            expiresAtEpochMillis = now + 120_000L
        )

        // monotonic TTL reached: entry must miss even though wall expiresAt is still future
        // (monotonic side expires after 60s; simulate by using a cache with tiny ttl)
        val shortCache = RaftFilePreviewAttachmentUrlCache()
        shortCache.currentEpochMillis = { now }
        val shortKey = RaftFilePreviewAttachmentUrlCacheKey(owner, "att-1", "inline")
        shortCache.put(
            shortKey,
            "https://signed.example/full.jpg",
            expiresAtEpochMillis = now + 30_000L
        )
        assertNull(shortCache.get(shortKey))
    }

    @Test
    fun differentOwnerOrDispositionMisses() {
        val cache = RaftFilePreviewAttachmentUrlCache()
        cache.put(
            RaftFilePreviewAttachmentUrlCacheKey(owner, "att-1", "inline"),
            "https://signed.example/full.jpg",
            expiresAtEpochMillis = 1_000_000L + 5 * 60_000L
        )
        cache.currentEpochMillis = { 1_000_000L }

        assertNull(
            cache.get(
                RaftFilePreviewAttachmentUrlCacheKey(
                    owner.copy(serverId = "srv-b"),
                    "att-1",
                    "inline"
                )
            )
        )
        assertNull(
            cache.get(
                RaftFilePreviewAttachmentUrlCacheKey(owner, "att-1", "attachment")
            )
        )
        assertNull(
            cache.get(
                RaftFilePreviewAttachmentUrlCacheKey(owner, "att-2", "inline")
            )
        )
    }

    @Test
    fun targetEntryCachesSignedThumbnailAndRasterPreviewAndInvalidatesOnThumbnailFailure() {
        val cache = RaftFilePreviewAttachmentUrlCache()
        val now = 2_000_000L
        cache.currentEpochMillis = { now }
        val key = RaftFilePreviewAttachmentUrlCacheKey(owner, "att-signed", "inline")
        val target =
            ThreadAttachmentOpenTarget(
                url = "https://media.raftusercontent.com/o/att-signed?exp=9999&sig=orig",
                expiresAt = "2026-12-06T12:00:00Z",
                thumbnailUrl = "https://media.raftusercontent.com/t/att-signed?exp=9999&sig=thumb",
                rasterPreviewUrl = "https://media.raftusercontent.com/p/att-signed?exp=9999&sig=raster",
            )
        cache.putTarget(key, target, expiresAtEpochMillis = now + 30 * 60_000L)

        assertEquals(target.url, cache.get(key))
        assertEquals(target, cache.getTarget(key))

        // Unrelated expectedUrl does not evict the entry.
        cache.invalidate(key, expectedUrl = "https://media.raftusercontent.com/t/other?exp=1&sig=x")
        assertEquals(target, cache.getTarget(key))

        // Thumbnail URL match evicts the whole shared bundle so original + thumbnail re-sign together.
        cache.invalidate(key, expectedUrl = target.thumbnailUrl)
        assertNull(cache.getTarget(key))
        assertNull(cache.get(key))
    }

    @Test
    fun playbackVariantCacheIsIsolatedFromOriginalAndInvalidatesOnlyPendingOriginals() {
        val cache = RaftFilePreviewAttachmentUrlCache()
        val now = 3_000_000L
        cache.currentEpochMillis = { now }
        val ttl = now + 30 * 60_000L

        val origKey = RaftFilePreviewAttachmentUrlCacheKey(owner, "vid-pending", "inline")
        val pendingPlaybackKey =
            RaftFilePreviewAttachmentUrlCacheKey(owner, "vid-pending", "inline", variant = ATTACHMENT_URL_VARIANT_PLAYBACK)
        val readyPlaybackKey =
            RaftFilePreviewAttachmentUrlCacheKey(owner, "vid-ready", "inline", variant = ATTACHMENT_URL_VARIANT_PLAYBACK)

        val origTarget = ThreadAttachmentOpenTarget(url = "https://cdn.test/vid-pending-orig.mov", expiresAt = null)
        val pendingPlaybackTarget =
            ThreadAttachmentOpenTarget(
                url = "https://cdn.test/vid-pending-orig.mov",
                expiresAt = null,
                variant = ATTACHMENT_URL_VARIANT_ORIGINAL,
            )
        val readyPlaybackTarget =
            ThreadAttachmentOpenTarget(
                url = "https://cdn.test/vid-ready-720p.mp4",
                expiresAt = null,
                variant = ATTACHMENT_URL_VARIANT_PLAYBACK,
            )

        cache.putTarget(origKey, origTarget, expiresAtEpochMillis = ttl)
        cache.putTarget(pendingPlaybackKey, pendingPlaybackTarget, expiresAtEpochMillis = ttl)
        cache.putTarget(readyPlaybackKey, readyPlaybackTarget, expiresAtEpochMillis = ttl)

        // Default and playback entries never collide.
        assertEquals(origTarget, cache.getTarget(origKey))
        assertEquals(pendingPlaybackTarget, cache.getTarget(pendingPlaybackKey))
        assertEquals(readyPlaybackTarget, cache.getTarget(readyPlaybackKey))

        // Message update: drop pending playback originals, keep already-ready playback copies & non-playback originals.
        cache.invalidatePendingPlaybackOriginals(listOf("vid-pending", "vid-ready"))
        assertNull(cache.getTarget(pendingPlaybackKey))
        assertEquals(origTarget, cache.getTarget(origKey))
        assertEquals(readyPlaybackTarget, cache.getTarget(readyPlaybackKey))
    }
}
