package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlin.concurrent.Volatile

/**
 * Process-level image cache cleanup hook registered by the UI/image layer (`RaftImageLoader` /
 * `RaftSharedStoreRegistry`) so account logout and account switch in [SharedAuthDataSource] can
 * clear Coil memory/disk caches without introducing a Coil dependency into `:shared-data`.
 */
@RaftCoreInternalApi object RaftImageCacheHooks {
    @Volatile
    var clearImageCaches: suspend () -> Unit = {}

    /**
     * Evicts Coil memory + disk cache entries (original, thumbnail, and raster-preview keys) and
     * signed URL cache entries for [attachmentIds] on message deletion/retraction or attachment
     * revocation (#raft-architecture:#56).
     */
    @Volatile
    var evictAttachmentImageCaches: suspend (attachmentIds: Collection<String>) -> Unit = {}

    /**
     * Fail-closed eviction of all cached attachment images (all `raft-img-v1:attachment*` memory
     * keys + disk cache + signed URL cache) on channel or server access loss (#raft-architecture:#56).
     */
    @Volatile
    var clearAttachmentImageCaches: suspend () -> Unit = {}
}
