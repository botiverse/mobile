package build.raft.app.image

import android.graphics.Bitmap
import build.raft.app.RaftFilePreviewAttachmentUrlCacheKey
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.raftFilePreviewAttachmentUrlCache
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Product-hypothesis tests for #proj-mobile:#293 and #raft-architecture:#56:
 * - immutable attachment cache keys reuse Coil's disk cache across presigned URL rotations;
 * - deleting/retracting/revoking an attachment evicts all three keys (original, thumb, raster)
 *   from Coil's memory cache, disk cache, and signed-URL cache;
 * - losing channel/server access clears attachment image caches fail-closed;
 * - cold-launch logout or pending eviction before Coil initializes still wipes on-disk entries.
 */
@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class RaftAttachmentImageCacheReuseTest {
    private fun samplePngBytes(): ByteArray =
        ByteArrayOutputStream().use { out ->
            val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(0xFF228844.toInt())
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }

    private fun seedDiskEntry(diskCache: DiskCache, key: String, pngBytes: ByteArray) {
        val editor = assertNotNull(diskCache.openEditor(key), "disk cache editor must open for $key")
        diskCache.fileSystem.write(editor.data) { write(pngBytes) }
        diskCache.fileSystem.write(editor.metadata) {
            writeUtf8(RaftImageDiskMetadata("image/png", storedAtEpochMillis = 1L).encode())
        }
        editor.commit()
        assertNotNull(diskCache.openSnapshot(key), "disk cache entry must be readable after commit").close()
    }

    private suspend fun loadIntoMemoryFromDisk(
        loader: coil3.ImageLoader,
        context: android.content.Context,
        url: String,
        cacheKey: String,
    ) {
        val request =
            ImageRequest.Builder(context)
                .data(url)
                .defaults(loader.defaults)
                .memoryCacheKey(cacheKey)
                .diskCacheKey(cacheKey)
                .networkCachePolicy(CachePolicy.DISABLED)
                .build()
        val result = loader.execute(request)
        if (result is ErrorResult) {
            throw AssertionError("Expected SuccessResult from disk cache for $cacheKey", result.throwable)
        }
        assertIs<SuccessResult>(result)
    }

    @Test
    fun imageViewedInThreadReusesCoilCacheInPreviewAfterPresignedUrlChanges() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val attachmentId = "4239508c-1111-4222-8333-444444444444"
        val cacheKey = assertNotNull(raftAttachmentOriginalImageCacheKey(attachmentId))
        val resignedPreviewUrl =
            "https://r2.example/attachments/$attachmentId.png?X-Amz-Signature=rotated-signature-after-5m&X-Amz-Expires=300"
        val pngBytes = samplePngBytes()
        assertEquals("image/png", raftSniffImageMimeType(pngBytes), "fixture bytes must be a real PNG")

        val loader = raftBuildImageLoader(context)
        try {
            val diskCache = assertNotNull(loader.diskCache)
            seedDiskEntry(diskCache, cacheKey, pngBytes)
            loader.memoryCache?.clear()

            val previewRequest =
                ImageRequest.Builder(context)
                    .data(resignedPreviewUrl)
                    .defaults(loader.defaults)
                    .memoryCacheKey(cacheKey)
                    .diskCacheKey(cacheKey)
                    .networkCachePolicy(CachePolicy.DISABLED)
                    .build()
            val result = loader.execute(previewRequest)
            if (result is ErrorResult) {
                throw AssertionError(
                    "Expected SuccessResult from Coil disk cache, got ErrorResult(${result.throwable})",
                    result.throwable,
                )
            }
            val success = assertIs<SuccessResult>(result)
            assertEquals(DataSource.DISK, success.dataSource)
        } finally {
            runCatching { loader.memoryCache?.clear() }
            runCatching { loader.diskCache?.remove(cacheKey) }
            runCatching { loader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
            raftInstallImageLoader()
        }
    }

    @Test
    fun evictAttachmentImageCachesRemovesOriginalThumbRasterFromMemoryDiskAndUrlCache(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val revokedId = "11111111-2222-3333-4444-555555555555"
        val keptId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val pngBytes = samplePngBytes()
        val owner = AuthenticatedRouteOwner("env-test", "account-a", "server-a")
        val revokedUrlKey = RaftFilePreviewAttachmentUrlCacheKey(owner, revokedId, "inline")
        val keptUrlKey = RaftFilePreviewAttachmentUrlCacheKey(owner, keptId, "inline")
        val urlCache = raftFilePreviewAttachmentUrlCache()

        val loader = raftBuildImageLoader(context)
        try {
            val diskCache = assertNotNull(loader.diskCache)
            val memoryCache = assertNotNull(loader.memoryCache)
            val revokedKeys = raftAttachmentAllImageCacheKeys(revokedId)
            val keptKeys = raftAttachmentAllImageCacheKeys(keptId)
            assertEquals(3, revokedKeys.size)

            revokedKeys.forEachIndexed { idx, key ->
                seedDiskEntry(diskCache, key, pngBytes)
                loadIntoMemoryFromDisk(loader, context, "https://r2.example/$revokedId/$idx.png", key)
            }
            keptKeys.forEachIndexed { idx, key ->
                seedDiskEntry(diskCache, key, pngBytes)
                loadIntoMemoryFromDisk(loader, context, "https://r2.example/$keptId/$idx.png", key)
            }
            urlCache.put(revokedUrlKey, "https://r2.example/$revokedId.png", fallbackTtlMillis = 300_000L)
            urlCache.put(keptUrlKey, "https://r2.example/$keptId.png", fallbackTtlMillis = 300_000L)

            raftEvictAttachmentImageCaches(listOf(revokedId))

            revokedKeys.forEach { key ->
                assertFalse(memoryCache.keys.any { it.key == key }, "memory cache must evict $key")
                assertNull(diskCache.openSnapshot(key), "disk cache must evict $key")
            }
            assertNull(urlCache.get(revokedUrlKey), "signed URL cache must evict revoked attachment")

            keptKeys.forEach { key ->
                assertTrue(memoryCache.keys.any { it.key == key }, "unrelated attachment memory key $key must stay")
                assertNotNull(diskCache.openSnapshot(key), "unrelated attachment disk key $key must stay").close()
            }
            assertNotNull(urlCache.get(keptUrlKey), "unrelated attachment signed URL must stay")
            Unit
        } finally {
            urlCache.clear()
            runCatching { loader.memoryCache?.clear() }
            runCatching { loader.diskCache?.clear() }
            runCatching { loader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
            raftInstallImageLoader()
        }
    }

    @Test
    fun clearAttachmentImageCachesEvictsAllImmutableAttachmentKeysAndDiskCache() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val attachmentId = "66666666-7777-8888-9999-000000000000"
        val thumbKey = assertNotNull(raftAttachmentThumbnailImageCacheKey(attachmentId))
        val avatarUrl = "https://cdn.example/avatars/u1.png"
        val avatarKey = raftNetworkImageCacheKey(avatarUrl)
        val pngBytes = samplePngBytes()
        val owner = AuthenticatedRouteOwner("env-test", "account-a", "server-a")
        val urlKey = RaftFilePreviewAttachmentUrlCacheKey(owner, attachmentId, "inline")
        val urlCache = raftFilePreviewAttachmentUrlCache()

        val loader = raftBuildImageLoader(context)
        try {
            val diskCache = assertNotNull(loader.diskCache)
            val memoryCache = assertNotNull(loader.memoryCache)
            seedDiskEntry(diskCache, thumbKey, pngBytes)
            seedDiskEntry(diskCache, avatarKey, pngBytes)
            loadIntoMemoryFromDisk(loader, context, "https://r2.example/$attachmentId/thumb.png", thumbKey)
            loadIntoMemoryFromDisk(loader, context, avatarUrl, avatarKey)
            urlCache.put(urlKey, "https://r2.example/$attachmentId.png", fallbackTtlMillis = 300_000L)

            raftClearAttachmentImageCaches()

            assertFalse(memoryCache.keys.any { it.key == thumbKey }, "attachment memory key must be evicted")
            assertTrue(memoryCache.keys.any { it.key == avatarKey }, "non-attachment avatar memory key stays")
            assertNull(diskCache.openSnapshot(thumbKey), "disk cache must be cleared fail-closed")
            assertNull(urlCache.get(urlKey), "signed URL cache must be cleared")
        } finally {
            urlCache.clear()
            runCatching { loader.memoryCache?.clear() }
            runCatching { loader.diskCache?.clear() }
            runCatching { loader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
            raftInstallImageLoader()
        }
    }

    @Test
    fun coldLaunchClearImageCachesWipesPreviousAccountDiskCacheOnLoaderInit() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val attachmentId = "12121212-3434-5656-7878-909090909090"
        val thumbKey = assertNotNull(raftAttachmentThumbnailImageCacheKey(attachmentId))
        val originalKey = assertNotNull(raftAttachmentOriginalImageCacheKey(attachmentId))
        val pngBytes = samplePngBytes()

        val previousLoader = raftBuildImageLoader(context)
        try {
            val diskCache = assertNotNull(previousLoader.diskCache)
            seedDiskEntry(diskCache, thumbKey, pngBytes)
            seedDiskEntry(diskCache, originalKey, pngBytes)
        } finally {
            runCatching { previousLoader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
        }

        // Cold launch: logout/account switch runs before any UI builds Coil's singleton loader.
        assertNull(raftCurrentImageLoader())
        raftClearImageCaches()

        val nextLoader = raftBuildImageLoader(context)
        try {
            val diskCache = assertNotNull(nextLoader.diskCache)
            assertNull(diskCache.openSnapshot(thumbKey), "previous account thumb must be wiped on init")
            assertNull(diskCache.openSnapshot(originalKey), "previous account original must be wiped on init")
        } finally {
            runCatching { nextLoader.memoryCache?.clear() }
            runCatching { nextLoader.diskCache?.clear() }
            runCatching { nextLoader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
            raftInstallImageLoader()
        }
    }

    @Test
    fun coldLaunchPendingAttachmentEvictionRemovesOnlyRevokedKeysOnLoaderInit() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val revokedId = "f1f1f1f1-2222-3333-4444-555555555555"
        val keptId = "f2f2f2f2-2222-3333-4444-555555555555"
        val pngBytes = samplePngBytes()

        val previousLoader = raftBuildImageLoader(context)
        try {
            val diskCache = assertNotNull(previousLoader.diskCache)
            raftAttachmentAllImageCacheKeys(revokedId).forEach { seedDiskEntry(diskCache, it, pngBytes) }
            raftAttachmentAllImageCacheKeys(keptId).forEach { seedDiskEntry(diskCache, it, pngBytes) }
        } finally {
            runCatching { previousLoader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
        }

        assertNull(raftCurrentImageLoader())
        raftEvictAttachmentImageCaches(listOf(revokedId))

        val nextLoader = raftBuildImageLoader(context)
        try {
            val diskCache = assertNotNull(nextLoader.diskCache)
            raftAttachmentAllImageCacheKeys(revokedId).forEach { key ->
                assertNull(diskCache.openSnapshot(key), "revoked key $key must be removed on init")
            }
            raftAttachmentAllImageCacheKeys(keptId).forEach { key ->
                assertNotNull(diskCache.openSnapshot(key), "kept key $key must remain on init").close()
            }
        } finally {
            runCatching { nextLoader.memoryCache?.clear() }
            runCatching { nextLoader.diskCache?.clear() }
            runCatching { nextLoader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
            raftInstallImageLoader()
        }
    }
}
