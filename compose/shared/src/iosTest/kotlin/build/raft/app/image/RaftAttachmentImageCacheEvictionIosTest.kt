@file:OptIn(
    coil3.annotation.DelicateCoilApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)

package build.raft.app.image

import build.raft.app.RaftFilePreviewAttachmentUrlCacheKey
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.raftFilePreviewAttachmentUrlCache
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * iOS Coil 3 attachment image cache eviction verification (#raft-architecture:#56):
 * iOS shares Coil 3 in `commonMain` (URLCache is disabled on both Darwin HTTP engines), so
 * attachment revocation, channel/server access loss, and cold-launch logout must evict Coil's
 * memory cache, disk cache, and signed URL cache on iOS as well.
 */
class RaftAttachmentImageCacheEvictionIosTest {
    /**
     * Kotlin/Native `@Test` executes on Darwin's `com.apple.main-thread` without a running
     * `NSRunLoop`. Coil 3's `RealImageLoader.execute` dispatches continuations through
     * `Dispatchers.Main.immediate` (`dispatch_get_main_queue()`), so parking the main thread in
     * `runBlocking` deadlocks as soon as a disk fetch/decode suspends on a background worker and
     * resumes onto the main queue. Run the suspend body on [Dispatchers.IO] (Kotlin/Native's own
     * worker pool, immune to GCD global-queue starvation left behind by earlier WKWebView
     * `iosTest`s in headless `simctl spawn test.kexe`, #proj-mobile:#513) while pumping
     * `NSRunLoop.mainRunLoop` with a bounded timeout.
     */
    private fun runIosSuspendTest(
        timeout: Duration = 60.seconds,
        block: suspend () -> Unit,
    ) {
        val finished = atomic(false)
        val failure = atomic<Throwable?>(null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val job =
                scope.launch {
                    try {
                        block()
                    } catch (t: Throwable) {
                        failure.value = t
                    } finally {
                        finished.value = true
                        dispatch_async(dispatch_get_main_queue()) {}
                    }
                }
            val start = TimeSource.Monotonic.markNow()
            while (!finished.value && start.elapsedNow() < timeout) {
                val tick = TimeSource.Monotonic.markNow()
                NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01))
                if (!finished.value && tick.elapsedNow() < 1.milliseconds) {
                    NSThread.sleepForTimeInterval(0.002)
                }
            }
            if (!finished.value) {
                job.cancel()
                val msg = "iOS suspend test timed out after $timeout"
                println("RaftAttachmentImageCacheEvictionIosTest: $msg")
                throw AssertionError(msg)
            }
            failure.value?.let {
                println("RaftAttachmentImageCacheEvictionIosTest failed: ${it::class.simpleName}: ${it.message}")
                throw it
            }
        } finally {
            scope.cancel()
        }
    }

    // Valid 1x1 RGB PNG (69 bytes).
    private val samplePngBytes =
        byteArrayOf(
            -119, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1, 8, 2, 0, 0, 0,
            -112, 119, 83, -34, 0, 0, 0, 12, 73, 68, 65, 84, 120, -100, 99, 80, -22, 112, 1, 0, 1, -66, 0, -17,
            -127, -104, -3, 34, 0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126,
        )

    private fun seedDiskEntry(diskCache: DiskCache, key: String) {
        val editor = assertNotNull(diskCache.openEditor(key), "iOS disk cache editor must open for $key")
        diskCache.fileSystem.write(editor.data) { write(samplePngBytes) }
        diskCache.fileSystem.write(editor.metadata) {
            writeUtf8(RaftImageDiskMetadata("image/png", storedAtEpochMillis = raftImageNowEpochMillis()).encode())
        }
        editor.commit()
        assertNotNull(diskCache.openSnapshot(key), "iOS disk cache entry must be readable after commit").close()
    }

    private suspend fun loadIntoMemoryFromDisk(
        loader: coil3.ImageLoader,
        url: String,
        cacheKey: String,
    ) {
        val request =
            ImageRequest.Builder(PlatformContext.INSTANCE)
                .data(url)
                .defaults(loader.defaults)
                .memoryCacheKey(cacheKey)
                .diskCacheKey(cacheKey)
                .networkCachePolicy(CachePolicy.DISABLED)
                .build()
        val result = loader.execute(request)
        if (result is ErrorResult) {
            throw AssertionError("Expected SuccessResult from iOS disk cache for $cacheKey", result.throwable)
        }
        assertIs<SuccessResult>(result)
    }

    private fun resetProcessImageCacheState() {
        raftFilePreviewAttachmentUrlCache().clear()
        resetRaftImageLoaderForTest()
        SingletonImageLoader.reset()
    }

    @Test
    fun iosEvictAttachmentImageCachesRemovesOriginalThumbRasterFromMemoryDiskAndUrlCache() = runIosSuspendTest {
        resetProcessImageCacheState()
        val revokedId = "ios-revoked-1111-2222-3333"
        val keptId = "ios-kept-aaaa-bbbb-cccc"
        val owner = AuthenticatedRouteOwner("env-test", "account-a", "server-a")
        val revokedUrlKey = RaftFilePreviewAttachmentUrlCacheKey(owner, revokedId, "inline")
        val keptUrlKey = RaftFilePreviewAttachmentUrlCacheKey(owner, keptId, "inline")
        val urlCache = raftFilePreviewAttachmentUrlCache()

        val loader = raftBuildImageLoader(PlatformContext.INSTANCE)
        try {
            val diskCache = assertNotNull(loader.diskCache)
            val memoryCache = assertNotNull(loader.memoryCache)
            val revokedKeys = raftAttachmentAllImageCacheKeys(revokedId)
            val keptKeys = raftAttachmentAllImageCacheKeys(keptId)
            assertEquals(3, revokedKeys.size)

            revokedKeys.forEachIndexed { idx, key ->
                seedDiskEntry(diskCache, key)
                loadIntoMemoryFromDisk(loader, "https://r2.example/$revokedId/$idx.png", key)
            }
            keptKeys.forEachIndexed { idx, key ->
                seedDiskEntry(diskCache, key)
                loadIntoMemoryFromDisk(loader, "https://r2.example/$keptId/$idx.png", key)
            }
            urlCache.put(revokedUrlKey, "https://r2.example/$revokedId.png", fallbackTtlMillis = 300_000L)
            urlCache.put(keptUrlKey, "https://r2.example/$keptId.png", fallbackTtlMillis = 300_000L)

            raftEvictAttachmentImageCaches(listOf(revokedId))

            revokedKeys.forEach { key ->
                assertFalse(memoryCache.keys.any { it.key == key }, "iOS memory cache must evict $key")
                assertNull(diskCache.openSnapshot(key), "iOS disk cache must evict $key")
            }
            assertNull(urlCache.get(revokedUrlKey))

            keptKeys.forEach { key ->
                assertTrue(memoryCache.keys.any { it.key == key }, "iOS unrelated attachment memory key $key must stay")
                assertNotNull(diskCache.openSnapshot(key), "iOS unrelated attachment disk key $key must stay").close()
            }
            assertNotNull(urlCache.get(keptUrlKey))
        } finally {
            urlCache.clear()
            runCatching { loader.memoryCache?.clear() }
            runCatching { loader.diskCache?.clear() }
            runCatching { loader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
        }
    }

    @Test
    fun iosClearAttachmentImageCachesEvictsAttachmentKeysAndDiskCache() = runIosSuspendTest {
        resetProcessImageCacheState()
        val attachmentId = "ios-access-lost-1111"
        val thumbKey = assertNotNull(raftAttachmentThumbnailImageCacheKey(attachmentId))
        val avatarUrl = "https://cdn.example/avatars/ios-u1.png"
        val avatarKey = raftNetworkImageCacheKey(avatarUrl)
        val loader = raftBuildImageLoader(PlatformContext.INSTANCE)
        try {
            val diskCache = assertNotNull(loader.diskCache)
            val memoryCache = assertNotNull(loader.memoryCache)
            seedDiskEntry(diskCache, thumbKey)
            seedDiskEntry(diskCache, avatarKey)
            loadIntoMemoryFromDisk(loader, "https://r2.example/$attachmentId/thumb.png", thumbKey)
            loadIntoMemoryFromDisk(loader, avatarUrl, avatarKey)

            raftClearAttachmentImageCaches()

            assertFalse(memoryCache.keys.any { it.key == thumbKey })
            assertTrue(memoryCache.keys.any { it.key == avatarKey })
            assertNull(diskCache.openSnapshot(thumbKey))
        } finally {
            runCatching { loader.memoryCache?.clear() }
            runCatching { loader.diskCache?.clear() }
            runCatching { loader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
        }
    }

    @Test
    fun iosColdLaunchClearImageCachesDeletesDiskDirectoryImmediatelyAndStaysEmptyOnInit() = runIosSuspendTest {
        resetProcessImageCacheState()
        val attachmentId = "ios-cold-logout-1111"
        val thumbKey = assertNotNull(raftAttachmentThumbnailImageCacheKey(attachmentId))
        val diskDir = assertNotNull(raftImageDiskCacheDirectory(PlatformContext.INSTANCE)).toString()

        val previousLoader = raftBuildImageLoader(PlatformContext.INSTANCE)
        try {
            seedDiskEntry(assertNotNull(previousLoader.diskCache), thumbKey)
            assertTrue(NSFileManager.defaultManager.fileExistsAtPath(diskDir))
        } finally {
            runCatching { previousLoader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
        }

        // Cold launch: logout runs before raftBuildImageLoader has been called.
        assertNull(raftCurrentImageLoader())
        raftClearImageCaches()
        assertFalse(
            NSFileManager.defaultManager.fileExistsAtPath(diskDir),
            "iOS cold-launch logout must remove raft_image_cache directory immediately on disk",
        )

        val nextLoader = raftBuildImageLoader(PlatformContext.INSTANCE)
        try {
            assertNull(assertNotNull(nextLoader.diskCache).openSnapshot(thumbKey))
        } finally {
            runCatching { nextLoader.memoryCache?.clear() }
            runCatching { nextLoader.diskCache?.clear() }
            runCatching { nextLoader.shutdown() }
            resetRaftImageLoaderForTest()
            SingletonImageLoader.reset()
        }
    }
}
