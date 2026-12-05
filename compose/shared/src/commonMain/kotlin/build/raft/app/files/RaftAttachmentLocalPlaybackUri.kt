package build.raft.app

import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.downloads.RaftDownloadCenter
import build.raft.app.downloads.RaftDownloadCenterProcess
import build.raft.app.downloads.RaftDownloadStatus
import build.raft.app.resources.Res
import build.raft.app.resources.desc
import build.raft.app.resources.file_preview_audio
import build.raft.app.resources.file_preview_video
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.firstOrNull

/**
 * Local playback URI resolution for downloaded video/audio attachments (`dm:@artin:#192`).
 *
 * When a user has already downloaded an attachment (iOS app-private export cache, Android
 * MediaStore public Downloads or private open cache, or Compose Desktop's saved file), media
 * players should open that local `file://` / `content://` copy directly instead of re-streaming
 * and buffering from a remote signed URL.
 */

internal fun String.isLocalAttachmentPlaybackUri(): Boolean {
    val trimmed = trim()
    return when {
        trimmed.startsWith("file://", ignoreCase = true) -> trimmed.length > "file://".length
        trimmed.startsWith("content://", ignoreCase = true) -> trimmed.length > "content://".length
        else -> false
    }
}

/**
 * Encodes an absolute local file path (e.g. `/var/.../录屏 1.mp4`) into a valid RFC-3986
 * `file://` URI so iOS `NSURL.URLWithString` / `URL(string:)`, Android `Uri.parse`, and Desktop
 * players all open paths with spaces, `#`, `?`, `%`, or non-ASCII filenames reliably.
 */
internal fun raftAttachmentPathToFileUri(path: String): String? {
    val trimmed = path.trim()
    if (trimmed.isEmpty() || !trimmed.startsWith("/")) return null
    val encoded =
        buildString(trimmed.length + 16) {
            append("file://")
            val bytes = trimmed.encodeToByteArray()
            for (rawByte in bytes) {
                val code = rawByte.toInt() and 0xFF
                val isUnreservedOrSlash =
                    code == '/'.code ||
                        code in 'A'.code..'Z'.code ||
                        code in 'a'.code..'z'.code ||
                        code in '0'.code..'9'.code ||
                        code == '-'.code ||
                        code == '.'.code ||
                        code == '_'.code ||
                        code == '~'.code ||
                        code == ':'.code ||
                        code == '@'.code
                if (isUnreservedOrSlash) {
                    append(code.toChar())
                } else {
                    append('%')
                    append(HEX_DIGITS[code ushr 4])
                    append(HEX_DIGITS[code and 0x0F])
                }
            }
        }
    return encoded
}

private const val HEX_DIGITS = "0123456789ABCDEF"

/**
 * Extracts a directly playable local URI (`file://` or `content://`) from the platform
 * `attachmentCacheStatus` payload:
 * 1. Prefers the verified public/cached `uri` when `cached == true` (Android MediaStore
 *    `content://` or iOS percent-encoded `file://`).
 * 2. Falls back to `privatePath` when `privateCached == true` (Android/iOS private open cache),
 *    converting it via [raftAttachmentPathToFileUri].
 */
internal fun raftAttachmentCacheLocalPlaybackUri(status: JSONObject?): String? {
    if (status == null) return null
    if (status.optBoolean("cached", false)) {
        val uri = status.optString("uri").trim()
        if (uri.isLocalAttachmentPlaybackUri()) return uri
        if (uri.startsWith("/")) {
            raftAttachmentPathToFileUri(uri)?.let { return it }
        }
    }
    if (status.optBoolean("privateCached", false)) {
        val privatePath = status.optString("privatePath").trim()
        if (privatePath.isLocalAttachmentPlaybackUri()) return privatePath
        raftAttachmentPathToFileUri(privatePath)?.let { return it }
    }
    return null
}

/**
 * Bounded process-wide in-memory index of verified local playback URIs, strictly partitioned by
 * `(owner.principalKey, attachmentId)` so cross-server / cross-account isolation holds and
 * returning to a thread immediately knows a video/audio file is already on disk.
 */
internal object RaftAttachmentLocalPlaybackUriCache {
    private const val MAX_ENTRIES = 256
    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<Pair<String, String>, String>()

    fun get(owner: AttachmentOwnerLease?, attachmentId: String): String? {
        val key = cacheKey(owner, attachmentId) ?: return null
        return synchronized(lock) { entries[key] }
    }

    fun put(owner: AttachmentOwnerLease?, attachmentId: String, uri: String) {
        val key = cacheKey(owner, attachmentId) ?: return
        val cleanUri = uri.trim()
        if (!cleanUri.isLocalAttachmentPlaybackUri()) return
        synchronized(lock) {
            entries.remove(key)
            entries[key] = cleanUri
            while (entries.size > MAX_ENTRIES) {
                val oldestKey = entries.entries.firstOrNull()?.key ?: break
                entries.remove(oldestKey)
            }
        }
    }

    fun evict(owner: AttachmentOwnerLease?, attachmentId: String) {
        val key = cacheKey(owner, attachmentId) ?: return
        synchronized(lock) { entries.remove(key) }
    }

    internal fun clearForTest() {
        synchronized(lock) { entries.clear() }
    }

    private fun cacheKey(owner: AttachmentOwnerLease?, attachmentId: String): Pair<String, String>? {
        val principal = owner?.principalKey?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanId = attachmentId.trim().takeIf { it.isNotEmpty() } ?: return null
        return principal to cleanId
    }
}

/**
 * Probes local storage for an already-downloaded copy of [attachmentId] owned by [owner]:
 * - On Desktop, checks [RaftDownloadCenter] + [RaftSavedFileHost.exists].
 * - On Android / iOS, probes [BridgeModule.attachmentCacheStatus] (verified MediaStore `content://`
 *   or owner-scoped app-private `file://` copy).
 *
 * Updates [RaftAttachmentLocalPlaybackUriCache] on hit and evicts stale entries on miss.
 */
internal suspend fun resolveLocalAttachmentPlaybackUri(
    bridge: BridgeModule,
    attachmentId: String,
    fileName: String,
    owner: AttachmentOwnerLease?,
    mimeType: String? = null,
    downloadCenter: RaftDownloadCenter = RaftDownloadCenterProcess.center,
    savedFileHost: RaftSavedFileHost? = raftPlatformSavedFileHost(),
): String? {
    val cleanId = attachmentId.trim()
    if (owner == null || cleanId.isEmpty()) return null
    val resolvedFileName = fileName.ifBlank { "attachment-${cleanId.take(8)}" }

    if (savedFileHost != null) {
        val entry = downloadCenter.attachmentEntry(owner.principalKey.value, cleanId).firstOrNull()
        val savedUri = entry?.takeIf { it.status == RaftDownloadStatus.Completed }?.localUri?.trim()
        if (!savedUri.isNullOrBlank() && savedFileHost.exists(savedUri)) {
            val normalized =
                when {
                    savedUri.isLocalAttachmentPlaybackUri() -> savedUri
                    savedUri.startsWith("/") -> raftAttachmentPathToFileUri(savedUri)
                    else -> null
                }
            if (normalized != null) {
                RaftAttachmentLocalPlaybackUriCache.put(owner, cleanId, normalized)
                return normalized
            }
        }
    }

    val status =
        runCatching {
            bridge.attachmentCacheStatus(
                attachmentId = cleanId,
                fileName = resolvedFileName,
                owner = owner,
                mimeType = mimeType?.takeIf { it.isNotBlank() },
            )
        }.getOrNull()
    val localUri = raftAttachmentCacheLocalPlaybackUri(status)
    if (localUri != null) {
        RaftAttachmentLocalPlaybackUriCache.put(owner, cleanId, localUri)
        return localUri
    }
    RaftAttachmentLocalPlaybackUriCache.evict(owner, cleanId)
    return null
}

/**
 * Returns `"video"` or `"audio"` when a loading thread-attachment [RaftFilePreviewPayload] will
 * render through the video/audio player, or `null` for all other attachment kinds.
 */
internal fun RaftFilePreviewPayload.threadAttachmentMediaPreviewKind(): String? {
    if (source != RaftFilePreviewSourceThreadAttachment || attachmentId.isBlank() || kind != "loading") return null
    val previewFileName = name.ifBlank { path.ifBlank { externalFileName } }
    return when {
        requestedKind == "video" ||
            raftFilePreviewIsPreviewableVideoAttachment(
                fileName = previewFileName,
                mimeType = externalMimeType,
            ) -> "video"
        requestedKind == "audio" ||
            raftFilePreviewIsAudioAttachment(
                fileName = previewFileName,
                mimeType = externalMimeType,
            ) -> "audio"
        else -> null
    }
}

/**
 * Hydrates a loading video/audio [RaftFilePreviewPayload] straight from a verified local download
 * copy when available, skipping the signed-URL network round-trip and preventing remote buffering.
 */
internal suspend fun RaftFilePreviewPayload.resolveLocalThreadMediaPreviewIfAvailable(
    bridge: BridgeModule,
    owner: AttachmentOwnerLease?,
    bypassedLocalUris: Set<String> = emptySet(),
    downloadCenter: RaftDownloadCenter = RaftDownloadCenterProcess.center,
    savedFileHost: RaftSavedFileHost? = raftPlatformSavedFileHost(),
): RaftFilePreviewPayload? {
    val mediaKind = threadAttachmentMediaPreviewKind() ?: return null
    val localUri =
        resolveLocalAttachmentPlaybackUri(
            bridge = bridge,
            attachmentId = attachmentCacheId(),
            fileName = attachmentCacheFileName(),
            owner = owner,
            mimeType = externalMimeType,
            downloadCenter = downloadCenter,
            savedFileHost = savedFileHost,
        ) ?: return null
    if (localUri in bypassedLocalUris) return null
    val audioOnly = mediaKind == "audio"
    return copy(
        kind = "video",
        titleDesc = if (audioOnly) Res.string.file_preview_audio.desc() else Res.string.file_preview_video.desc(),
        videoUrl = localUri,
        audioOnly = audioOnly,
        message = "",
        messageDesc = null,
        error = null,
    )
}

/**
 * Upgrades an already-open video/audio [RaftFilePreviewPayload] from a remote streaming URL to a
 * verified local download copy (e.g. immediately after the user finishes downloading it).
 */
internal suspend fun RaftFilePreviewPayload.upgradeVideoToLocalDownloadIfAvailable(
    bridge: BridgeModule,
    owner: AttachmentOwnerLease?,
    bypassedLocalUris: Set<String> = emptySet(),
    downloadCenter: RaftDownloadCenter = RaftDownloadCenterProcess.center,
    savedFileHost: RaftSavedFileHost? = raftPlatformSavedFileHost(),
): RaftFilePreviewPayload {
    if (source != RaftFilePreviewSourceThreadAttachment || kind != "video" || attachmentId.isBlank()) return this
    if (videoUrl?.isLocalAttachmentPlaybackUri() == true) return this
    val localUri =
        resolveLocalAttachmentPlaybackUri(
            bridge = bridge,
            attachmentId = attachmentCacheId(),
            fileName = attachmentCacheFileName(),
            owner = owner,
            mimeType = externalMimeType,
            downloadCenter = downloadCenter,
            savedFileHost = savedFileHost,
        ) ?: return this
    if (localUri in bypassedLocalUris) return this
    return copy(videoUrl = localUri)
}
