package build.raft.app.image

import androidx.compose.ui.graphics.ImageBitmap
import build.raft.app.compat.ui.toRaftImageBitmap
import build.raft.app.data.RaftImageCacheHooks
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.raftAvatarImageCandidates
import build.raft.app.raftLogWarn
import coil3.Extras
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.maxBitmapSize
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.svg.SvgDecoder
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val RAFT_IMAGE_DISK_CACHE_BYTES = 128L * 1024 * 1024
private const val RAFT_IMAGE_MEMORY_CACHE_PERCENT = 0.2
private const val RAFT_IMAGE_LOADER_LOG_TAG = "RaftImageLoader"
private const val RAFT_AVATAR_PREWARM_DEFAULT_MAX = 64

/**
 * Shared decode bound for http(s) avatars and server logos across every slot size (19dp–51dp) and
 * startup disk-to-memory prewarm (#proj-mobile:#290): large enough for 3x retina 51dp tiles while
 * sharing one [MemoryCache.Key] across Home, Activity, Thread, and the iOS native navigation bar.
 */
internal val RaftAvatarDecodeSize: Size = Size(256, 256)

private val raftImageLoaderInstalled = atomic(false)
private val raftStartupAvatarPrewarmStarted = atomic(false)
private val raftPrewarmLock = SynchronizedObject()
private var raftPrewarmJob: Job? = null
private var raftPrewarmGeneration = 0L
private val raftPrewarmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** The loader [raftBuildImageLoader] built last (the singleton), for [raftClearImageCaches]. */
private val raftBuiltImageLoader = atomic<ImageLoader?>(null)

private val raftImageCacheEvictionLock = SynchronizedObject()
private var pendingFullDiskCacheClear: Boolean = false
private val pendingEvictAttachmentIds = LinkedHashSet<String>()

private fun registerRaftImageCacheHooks() {
    RaftImageCacheHooks.clearImageCaches = ::raftClearImageCaches
    RaftImageCacheHooks.evictAttachmentImageCaches = ::raftEvictAttachmentImageCaches
    RaftImageCacheHooks.clearAttachmentImageCaches = ::raftClearAttachmentImageCaches
}

/** The installed Raft loader, or null before the first page host built it. */
internal fun raftCurrentImageLoader(): ImageLoader? = raftBuiltImageLoader.value

/**
 * Synchronously reads already-cached encoded raster image bytes for an http(s) or relative Raft
 * avatar URL from Coil's local disk cache without touching the network. Returns `null` on a cache
 * miss, before Coil is initialized, or when cached bytes are SVG / non-image.
 */
fun raftReadCachedAvatarImageBytesOrNull(sourceUrl: String?): ByteArray? {
    val trimmed = sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val diskCache = raftCurrentImageLoader()?.diskCache ?: return null
    val apiBaseUrl =
        runCatching {
            RaftSharedStoreRegistry.currentOrNull()
                ?.apiEnvironmentStore
                ?.current()
                ?.apiBaseUrl
                ?.trimEnd('/')
        }.getOrNull()
    val candidates = raftAvatarImageCandidates(trimmed, apiBaseUrl)
    if (candidates.isEmpty()) return null
    val seenKeys = LinkedHashSet<String>(candidates.size)
    for (candidate in candidates) {
        val key = raftNetworkImageCacheKey(candidate)
        if (!seenKeys.add(key)) continue
        val snapshot = runCatching { diskCache.openSnapshot(key) }.getOrNull() ?: continue
        val bytes =
            snapshot.use {
                runCatching {
                    diskCache.fileSystem.read(snapshot.data) { readByteArray() }
                }.getOrNull()
            } ?: continue
        if (bytes.isEmpty()) continue
        val mime = raftSniffImageMimeType(bytes)
        if (mime != null && mime != "image/svg+xml") {
            return bytes
        }
    }
    return null
}

/**
 * Synchronous frame-1 Coil memory-cache lookup for an http(s) avatar / server logo keyed by
 * [cacheKey] ([raftNetworkImageCacheKey]). Returns the decoded [ImageBitmap] immediately when
 * already in memory (including after startup disk-to-memory prewarm), or null on a miss.
 */
internal fun raftAvatarMemoryCacheBitmap(cacheKey: String): ImageBitmap? {
    val loader = raftBuiltImageLoader.value ?: return null
    val memoryCache = loader.memoryCache ?: return null
    val entry = memoryCache[MemoryCache.Key(cacheKey)] ?: return null
    return runCatching { entry.image.toRaftImageBitmap() }.getOrNull()
}

/**
 * Warms Coil's memory cache from Coil's on-disk cache for [urls] without touching the network
 * (`CachePolicy.DISABLED` network, `CachePolicy.READ_ONLY` disk). Returns how many images were
 * newly promoted from disk into memory.
 */
internal suspend fun raftPrewarmCachedImagesFromDisk(
    context: PlatformContext,
    urls: Collection<String>,
    maxCount: Int = RAFT_AVATAR_PREWARM_DEFAULT_MAX,
    imageLoader: ImageLoader? = null,
): Int {
    if (urls.isEmpty() || maxCount <= 0) return 0
    return withContext(Dispatchers.Default) {
        val loader =
            imageLoader ?: run {
                raftInstallImageLoader()
                SingletonImageLoader.get(context)
            }
        val memoryCache = loader.memoryCache
        val seenKeys = LinkedHashSet<String>()
        var promoted = 0
        for (rawUrl in urls) {
            ensureActive()
            if (seenKeys.size >= maxCount) break
            val url = rawUrl.trim()
            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) continue
            val cacheKey = raftNetworkImageCacheKey(url)
            if (!seenKeys.add(cacheKey)) continue
            if (memoryCache?.get(MemoryCache.Key(cacheKey)) != null) continue
            val request =
                ImageRequest.Builder(context)
                    .data(url)
                    .size(RaftAvatarDecodeSize)
                    .scale(Scale.FIT)
                    .precision(Precision.INEXACT)
                    .memoryCacheKey(cacheKey)
                    .diskCacheKey(cacheKey)
                    .networkCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.READ_ONLY)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .build()
            val result =
                try {
                    loader.execute(request)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
            if (result is SuccessResult) promoted += 1
        }
        promoted
    }
}

/**
 * One-shot startup prewarm on [Dispatchers.Default]: promotes recently used avatars and server
 * logos from Coil's disk cache into its memory cache so cold-start frame 1 hits synchronously.
 */
internal fun raftScheduleStartupAvatarPrewarm(
    context: PlatformContext,
    urlsProvider: () -> Collection<String>,
) {
    val jobToStart =
        synchronized(raftPrewarmLock) {
            if (!raftStartupAvatarPrewarmStarted.compareAndSet(expect = false, update = true)) return
            val generation = raftPrewarmGeneration
            raftPrewarmScope.launch(start = CoroutineStart.LAZY) {
                val urls =
                    try {
                        urlsProvider()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        emptyList()
                    }
                if (urls.isEmpty()) {
                    synchronized(raftPrewarmLock) {
                        if (raftPrewarmGeneration == generation) {
                            raftStartupAvatarPrewarmStarted.value = false
                        }
                    }
                    return@launch
                }
                try {
                    raftPrewarmCachedImagesFromDisk(context, urls)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    Unit
                }
            }.also { raftPrewarmJob = it }
        }
    jobToStart.start()
}

/**
 * Drops every decoded and on-disk image of the previous account: called when the session is
 * cleared (logout, forced sign-out) or replaced by a different account. Image URLs can be
 * account-scoped (attachments, avatars), so they must not survive into the next session.
 *
 * If called on cold start before Coil's singleton [ImageLoader] has been built, records a
 * pending full disk-cache clear so [raftBuildImageLoader] wipes the on-disk cache before
 * serving any image to the new session (#raft-architecture:#56).
 */
suspend fun raftClearImageCaches() {
    RaftSentAttachmentLocalImages.registry.clear()
    build.raft.app.raftFilePreviewAttachmentUrlCache().clear()
    val runningPrewarm =
        synchronized(raftPrewarmLock) {
            raftPrewarmGeneration += 1L
            raftStartupAvatarPrewarmStarted.value = false
            raftPrewarmJob.also { raftPrewarmJob = null }
        }
    runCatching { runningPrewarm?.cancelAndJoin() }
    val loader = raftBuiltImageLoader.value
    if (loader == null) {
        synchronized(raftImageCacheEvictionLock) {
            pendingFullDiskCacheClear = true
            pendingEvictAttachmentIds.clear()
        }
        withContext(raftImageCacheIoDispatcher) {
            runCatching { raftDeleteUnbuiltImageDiskCacheDirectory() }
        }
        return
    }
    synchronized(raftImageCacheEvictionLock) {
        pendingFullDiskCacheClear = false
        pendingEvictAttachmentIds.clear()
    }
    withContext(raftImageCacheIoDispatcher) {
        runCatching { loader.memoryCache?.clear() }
        runCatching { loader.diskCache?.clear() }
    }
}

/**
 * Evicts Coil memory + disk cache entries (original, thumbnail, and raster-preview keys) and
 * signed URL cache entries for [attachmentIds] when a message is deleted/retracted or an
 * attachment is revoked (#raft-architecture:#56).
 *
 * Safe to call before [raftBuildImageLoader] runs: pending IDs are evicted from disk on init.
 */
suspend fun raftEvictAttachmentImageCaches(attachmentIds: Collection<String>) {
    val cleanIds = attachmentIds.map(String::trim).filter(String::isNotEmpty).distinct()
    if (cleanIds.isEmpty()) return
    val urlCache = build.raft.app.raftFilePreviewAttachmentUrlCache()
    cleanIds.forEach(urlCache::invalidateAttachment)
    val keysToEvict = cleanIds.flatMap(::raftAttachmentAllImageCacheKeys).toSet()
    val loader = raftBuiltImageLoader.value
    if (loader == null) {
        synchronized(raftImageCacheEvictionLock) {
            if (!pendingFullDiskCacheClear) {
                pendingEvictAttachmentIds.addAll(cleanIds)
            }
        }
        return
    }
    withContext(raftImageCacheIoDispatcher) {
        runCatching {
            val memoryCache = loader.memoryCache
            if (memoryCache != null) {
                memoryCache.keys
                    .filter { it.key in keysToEvict }
                    .forEach(memoryCache::remove)
            }
        }
        runCatching {
            val diskCache = loader.diskCache
            if (diskCache != null) {
                keysToEvict.forEach { key -> runCatching { diskCache.remove(key) } }
            }
        }
    }
}

/**
 * Fail-closed eviction of all cached attachment images (all `raft-img-v1:attachment*` memory
 * keys + Coil disk cache + signed URL cache) when channel or server access is lost
 * (#raft-architecture:#56).
 */
suspend fun raftClearAttachmentImageCaches() {
    RaftSentAttachmentLocalImages.registry.clear()
    build.raft.app.raftFilePreviewAttachmentUrlCache().clear()
    val loader = raftBuiltImageLoader.value
    if (loader == null) {
        synchronized(raftImageCacheEvictionLock) {
            pendingFullDiskCacheClear = true
            pendingEvictAttachmentIds.clear()
        }
        withContext(raftImageCacheIoDispatcher) {
            runCatching { raftDeleteUnbuiltImageDiskCacheDirectory() }
        }
        return
    }
    synchronized(raftImageCacheEvictionLock) {
        pendingFullDiskCacheClear = false
        pendingEvictAttachmentIds.clear()
    }
    withContext(raftImageCacheIoDispatcher) {
        runCatching {
            val memoryCache = loader.memoryCache
            if (memoryCache != null) {
                memoryCache.keys
                    .filter { raftImageDiskKeyIsImmutable(it.key) }
                    .forEach(memoryCache::remove)
            }
        }
        runCatching { loader.diskCache?.clear() }
    }
}

private fun drainPendingDiskCacheEvictions(diskCache: DiskCache?) {
    val (shouldClearAll, idsToEvict) =
        synchronized(raftImageCacheEvictionLock) {
            val clearAll = pendingFullDiskCacheClear
            val ids = if (clearAll) emptyList() else pendingEvictAttachmentIds.toList()
            pendingFullDiskCacheClear = false
            pendingEvictAttachmentIds.clear()
            clearAll to ids
        }
    if (diskCache == null) return
    if (shouldClearAll) {
        runCatching { diskCache.clear() }
    } else if (idsToEvict.isNotEmpty()) {
        idsToEvict
            .flatMap(::raftAttachmentAllImageCacheKeys)
            .forEach { key -> runCatching { diskCache.remove(key) } }
    }
}

/**
 * Installs the Raft singleton Coil [ImageLoader] (idempotent, never throws). Must run before the
 * first image request: [build.raft.app.compat.pager.RaftPagerHost] calls it when a page host is
 * created, and hosts may call it earlier at startup.
 *
 * If something already created Coil's default singleton (a `SingletonImageLoader.get` before this
 * call, e.g. a Robolectric test sharing the JVM), Coil's `setSafe` refuses with an
 * [IllegalStateException]; the install is then skipped with one log line instead of crashing.
 * Coil 3 has no public "is the default loader created" check, so the exception is the signal.
 */
fun raftInstallImageLoader() {
    registerRaftImageCacheHooks()
    if (!raftImageLoaderInstalled.compareAndSet(expect = false, update = true)) return
    try {
        SingletonImageLoader.setSafe { context -> raftBuildImageLoader(context) }
    } catch (_: IllegalStateException) {
        raftLogWarn(RAFT_IMAGE_LOADER_LOG_TAG, "image_loader_install_skipped reason=singleton_already_created")
    }
}

/**
 * Test-only: forgets that the Raft loader was installed so a test can start from (and restore) a
 * clean process state. Pair with Coil's `SingletonImageLoader.reset()`. Never call from app code.
 */
internal fun resetRaftImageLoaderForTest() {
    synchronized(raftPrewarmLock) {
        raftPrewarmGeneration += 1L
        raftPrewarmJob?.cancel()
        raftPrewarmJob = null
        raftStartupAvatarPrewarmStarted.value = false
    }
    synchronized(raftImageCacheEvictionLock) {
        pendingFullDiskCacheClear = false
        pendingEvictAttachmentIds.clear()
    }
    raftImageLoaderInstalled.value = false
    raftBuiltImageLoader.value = null
}

/**
 * The Raft image loader: Coil 3 core + SVG decoding (+ opt-in animated GIF/WebP, see
 * [raftAnimatedImage]), with Raft's own fetchers for http(s)
 * (Ktor), `assets://`, inline SVG and managed avatar models (see [RaftImageSource]).
 * Memory cache keys are the task #403 content fingerprints plus Coil's render params (size).
 */
fun raftBuildImageLoader(context: PlatformContext): ImageLoader {
    val memoryCache = MemoryCache.Builder().maxSizePercent(context, RAFT_IMAGE_MEMORY_CACHE_PERCENT).build()
    val diskDirectory = runCatching { raftImageDiskCacheDirectory(context) }.getOrNull()
    val loader = ImageLoader.Builder(context)
        .memoryCache { memoryCache }
        .apply {
            if (diskDirectory != null) {
                diskCache { DiskCache.Builder().directory(diskDirectory).maxSizeBytes(RAFT_IMAGE_DISK_CACHE_BYTES).build() }
            }
        }
        .raftPlatformImageLoaderDefaults()
        .components {
            raftPlatformMaxDisplayBitmapEdgePx
                ?.takeIf { it > 0 }
                ?.let { edge -> add(RaftDefaultMaxBitmapSizeInterceptor(Size(edge, edge))) }
            add(RaftManagedImageCommitInterceptor(memoryCache))
            add(RaftImageSourceMapper)
            add(RaftImageSourceKeyer)
            add(RaftImageFetcherFactory())
            // Ahead of the static decoders, but only for requests that opted in ([raftAnimatedImage]).
            raftPlatformAnimatedImageDecoderFactory()?.let { add(RaftAnimatedImageDecoderFactory(it)) }
            add(SvgDecoder.Factory())
            // Platform raster decoder for formats Skia cannot decode on iOS (HEIC/HEIF/AVIF/TIFF).
            raftPlatformRasterImageDecoderFactory()?.let { add(it) }
        }
        .build()
    drainPendingDiskCacheEvictions(loader.diskCache)
    raftBuiltImageLoader.value = loader
    registerRaftImageCacheHooks()
    return loader
}

/**
 * Platform defaults for the Raft loader. Android: never decode into `Bitmap.Config.HARDWARE`.
 * Every Raft image is drawn through Compose (`drawImage` of a raw [androidx.compose.ui.graphics.ImageBitmap]
 * or a Coil painter), and a hardware bitmap throws `IllegalArgumentException: Software rendering
 * doesn't support hardware bitmaps` as soon as the view is drawn into a software `Canvas`
 * (view-to-bitmap snapshots, share/screenshot paths, some OEM accessibility services, the visual
 * capture harness's `root.draw(Canvas(bitmap))`). Hardware bitmaps also cannot be read back
 * (`readPixels`), which raw-ImageBitmap callers may do.
 */
internal expect fun ImageLoader.Builder.raftPlatformImageLoaderDefaults(): ImageLoader.Builder

/**
 * Deletes the on-disk Coil cache directory when [raftClearImageCaches] or
 * [raftClearAttachmentImageCaches] runs on cold start before [raftBuildImageLoader] has built the
 * singleton [ImageLoader], so files never survive a cold-start logout followed by process death.
 */
internal expect fun raftDeleteUnbuiltImageDiskCacheDirectory()

/**
 * Blocking disk-cache I/O dispatcher for cache eviction and directory deletion (`Dispatchers.IO`).
 * On iOS Kotlin/Native this uses the dedicated I/O worker pool instead of Darwin GCD global queues
 * (`Dispatchers.Default`), avoiding both CPU-pool contention and simulator GCD starvation.
 */
internal expect val raftImageCacheIoDispatcher: CoroutineDispatcher

/**
 * Platform default upper bound (in px) applied by [raftPlatformImageLoaderDefaults] to display
 * bitmaps (`null` when the platform loader leaves Coil's default untouched). Shared with display
 * decode sizing ([build.raft.app.compat.ui.raftDisplayImageDecodeEdgePx]) so preview painters and
 * editor bitmap loads request the same capped dimensions and hit Coil's memory cache instead of
 * re-decoding when the window long edge exceeds the loader's bitmap cap (#wg-mobile-feedback:#269).
 */
internal expect val raftPlatformMaxDisplayBitmapEdgePx: Int?

/**
 * Propagates the platform display `maxBitmapSize` into `request.extras` whenever a request did
 * not supply its own `maxBitmapSize` override. Coil 3.6's `NonAndroidRequestService` (shared by
 * iOS and Desktop) constructs decoder `Options` from `request.extras` without merging
 * `request.defaults.extras`, so loader-level `.maxBitmapSize(...)` alone would otherwise fall back
 * to 4096 px inside `SkiaImageDecoder` for unbounded painters (#wg-mobile-feedback:#269).
 */
internal class RaftDefaultMaxBitmapSizeInterceptor(
    private val defaultMaxBitmapSize: Size,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (request.extras[Extras.Key.maxBitmapSize] != null) return chain.proceed()
        return chain.withRequest(request.newBuilder().maxBitmapSize(defaultMaxBitmapSize).build()).proceed()
    }
}

/**
 * Managed avatar bookkeeping around a load:
 *  - task #403 commit validation: the decoded entry is keyed by content, so when a descriptor of a
 *    newer commit generation arrives for the same content the older decoded entries are dropped
 *    (same-generation / older-generation descriptors keep hitting);
 *  - hands the fetcher a holder for its render read and, after decode, reports the decoded size
 *    to the host (`registerDecoded`) and closes the lease.
 */
internal class RaftManagedImageCommitInterceptor(
    private val memoryCache: MemoryCache,
) : Interceptor {
    private val lock = SynchronizedObject()
    private val latestGenerationByKey = mutableMapOf<String, Long>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val model = chain.request.data as? String ?: return chain.proceed()
        val source = raftImageSourceOf(model) as? RaftImageSource.ManagedAvatar ?: return chain.proceed()
        val key = source.cacheKey
        val generation = source.descriptor.commitIdentity.commitGeneration
        val stale =
            synchronized(lock) {
                val known = latestGenerationByKey[key]
                if (known == null || generation > known) {
                    if (latestGenerationByKey.size > 4096) latestGenerationByKey.clear()
                    latestGenerationByKey[key] = generation
                }
                known != null && generation > known
            }
        if (stale) {
            memoryCache.keys.filter { it.key == key }.forEach(memoryCache::remove)
        }
        val holder = RaftManagedReadHolder()
        val request = chain.request.newBuilder().apply { extras[RaftManagedReadHolderKey] = holder }.build()
        try {
            val result = chain.withRequest(request).proceed()
            val read = holder.read
            if (read != null && result is SuccessResult) {
                val image = result.image
                val registered =
                    read.onDecoded(
                        image.width.coerceAtLeast(0),
                        image.height.coerceAtLeast(0),
                        chain.size.toString(),
                    )
                if (!registered) {
                    memoryCache.keys.filter { it.key == key }.forEach(memoryCache::remove)
                    return ErrorResult(null, result.request, IllegalStateException("Failed to register decoded avatar"))
                }
            }
            return result
        } finally {
            holder.read?.close?.invoke()
            holder.read = null
        }
    }
}
