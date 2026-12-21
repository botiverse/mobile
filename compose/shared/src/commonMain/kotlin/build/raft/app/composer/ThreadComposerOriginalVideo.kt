package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.data.AttachmentVideoCompressionCapability
import build.raft.app.data.DataResult
import build.raft.app.data.PlatformFile
import build.raft.app.data.RaftSharedPlatformVideoCompressorProvider
import build.raft.app.data.isCompressibleVideoMime
import build.raft.app.data.isKnownVideoCompressionProfile
import build.raft.app.data.resolveEffectiveVideoSendCompression
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.thread.SharedThreadDataSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The composer event of the "Send original" box; its `asTask` argument is the new value. */
internal const val ThreadComposerToggleOriginalVideoAction = "toggleSendOriginalVideo"

/** What the toolbar's "Send original" box shows for the draft's videos. */
internal data class ThreadComposerOriginalVideo(
    val checked: Boolean,
    val totalBytes: Long,
)

/** The name, type and size the video was picked with (a ready row carries the uploaded file's). */
internal fun SharedThreadComposerAttachment.withPickedVideoFile(): SharedThreadComposerAttachment =
    pickedVideo?.let { picked ->
        copy(fileName = picked.fileName, sizeBytes = picked.sizeBytes, mimeType = picked.mimeType, sizeLabel = "", pickedVideo = null)
    } ?: this

/**
 * A draft video the box decides for: one the encoder would compress, whose picked file can still be
 * uploaded. A ready one is uploaded again from [SharedThreadComposerAttachment.pickedVideo], so a
 * video whose picked file this composer does not keep (an external share, once uploaded) is not.
 */
private fun SharedThreadComposerAttachment.followsOriginalVideoToggle(): Boolean =
    when (status) {
        "queued", "uploading", "failed" -> isCompressibleVideoMime(mimeType)
        "ready" -> pickedVideo != null && !fileRef.isNullOrBlank() && isCompressibleVideoMime(pickedVideo?.mimeType)
        else -> false
    }

private fun SharedThreadComposerDraftState.originalVideoRows(): List<SharedThreadComposerAttachment> =
    uploadedAttachments.filter { row -> row.id !in removedAttachmentIds && row.followsOriginalVideoToggle() }

/** The box follows the draft: ticked while one of its videos goes as the original. Null: no video to decide for. */
internal fun SharedThreadComposerDraftState.originalVideoToggle(): ThreadComposerOriginalVideo? =
    originalVideoRows().takeIf { it.isNotEmpty() }?.let { rows ->
        ThreadComposerOriginalVideo(
            checked = rows.any { it.sendOriginalVideo },
            totalBytes = rows.sumOf { it.withPickedVideoFile().sizeBytes },
        )
    }

/** The videos a flip to [enabled] uploads again: those whose upload runs or is done under the other choice. */
internal fun SharedThreadComposerDraftState.originalVideoRestarts(enabled: Boolean): List<SharedThreadComposerAttachment> =
    originalVideoRows().filter { row ->
        row.sendOriginalVideo != enabled && (row.status == "uploading" || row.status == "ready")
    }

/** The failed videos a flip to [enabled] changes: their next Retry starts over from the picked file. */
internal fun SharedThreadComposerDraftState.originalVideoFailedRows(enabled: Boolean): List<SharedThreadComposerAttachment> =
    originalVideoRows().filter { row -> row.sendOriginalVideo != enabled && row.status == "failed" }

/** The picked file of a row, for an upload of it under [localId]. */
internal fun SharedThreadComposerAttachment.pickedVideoPlatformFile(localId: String): PlatformFile? {
    val ref = fileRef?.trim()?.takeIf(String::isNotBlank) ?: return null
    val picked = withPickedVideoFile()
    return PlatformFile(
        id = localId,
        fileName = picked.fileName,
        mimeType = picked.mimeType,
        sizeBytes = picked.sizeBytes.takeIf { it > 0L },
        previewUri = previewUri,
        fileRef = ref,
        source = source.orEmpty(),
    )
}

/**
 * Marks every draft video with the box's new value. A video in
 * [SharedThreadComposerDraftIntent.SetSendOriginalVideo.restartIdsByAttachmentId] leaves its place to
 * a new uploading row under the new id: the old upload's results can then never land on it, and it is
 * admitted here so nothing takes it for an upload that was lost before the new one starts.
 */
internal fun SharedThreadComposerDraftState.withSendOriginalVideo(
    intent: SharedThreadComposerDraftIntent.SetSendOriginalVideo,
): SharedThreadComposerDraftState {
    if (normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey) != normalizeThreadAttachmentUploadDraftKey(draftKey)) return this
    val restarting = originalVideoRestarts(intent.enabled).map { it.id }.toSet()
    // A row changed since the restarts were planned (its upload just finished): the tap is stale.
    if (restarting != intent.restartIdsByAttachmentId.keys) return this
    val newIds = intent.restartIdsByAttachmentId.values.toSet()
    if (newIds.size != restarting.size || uploadedAttachments.any { it.id in newIds }) return this
    val following = originalVideoRows().map { it.id }.toSet()
    var generation = nextAttachmentAdmissionGeneration
    val admissions = attachmentAdmissionsByLocalId.toMutableMap()
    val rows =
        uploadedAttachments.map { row ->
            val newId = intent.restartIdsByAttachmentId[row.id]
            when {
                newId != null -> {
                    generation += 1L
                    admissions.remove(row.id)
                    admissions[newId] =
                        SharedThreadComposerAttachmentAdmission(
                            localAttachmentId = newId,
                            generation = generation,
                            fileRef = row.fileRef,
                            source = row.source,
                            replacementAttachmentId = newId,
                        )
                    row.withPickedVideoFile().copy(
                        id = newId,
                        status = "uploading",
                        errorCode = null,
                        sendOriginalVideo = intent.enabled,
                        videoEncoding = null,
                        uploadTransfer = null,
                        compressionProgress = null,
                    )
                }
                row.id in following -> row.copy(sendOriginalVideo = intent.enabled)
                else -> row
            }
        }
    if (rows == uploadedAttachments) return this
    return copy(
        syncNonce = syncNonce + 1,
        uploadedAttachments = rows,
        removedAttachmentIds = removedAttachmentIds + restarting,
        nextAttachmentAdmissionGeneration = generation,
        attachmentAdmissionsByLocalId = admissions,
    )
}

/** Whether the box has something to decide here: the server compresses videos and this device can. */
internal fun canChooseOriginalVideo(
    serverCapability: AttachmentVideoCompressionCapability?,
    compressorAvailable: Boolean,
): Boolean {
    if (!compressorAvailable) return false
    val config = resolveEffectiveVideoSendCompression(serverCapability = serverCapability, recordDecision = false)
    return config.enabled && config.capability?.let(::isKnownVideoCompressionProfile) == true
}

/** [canChooseOriginalVideo] for this composer, asked once its draft holds a video (web `useCanCompressVideos`). */
@Composable
internal fun rememberThreadComposerOriginalVideoAvailable(
    composerDraftViewModel: SharedThreadComposerDraftViewModel,
    dataSource: SharedThreadDataSource,
): Boolean {
    var available by remember(composerDraftViewModel, dataSource) { mutableStateOf(false) }
    LaunchedEffect(composerDraftViewModel, dataSource) {
        composerDraftViewModel.state
            .map { draft -> draft.serverId.takeIf { draft.originalVideoToggle() != null } to (draft.originalVideoToggle() != null) }
            .distinctUntilChanged()
            .collect { (_, hasVideo) ->
                val next =
                    hasVideo &&
                        runCatchingPreservingCancellation {
                            val operation = dataSource.captureDirectAttachmentUploadOperation()
                            val capabilities = operation?.let { (dataSource.attachmentUploadCapabilities(it) as? DataResult.Content)?.data }
                            canChooseOriginalVideo(
                                serverCapability = capabilities?.videoCompression,
                                compressorAvailable = RaftSharedPlatformVideoCompressorProvider.current().isAvailable,
                            )
                        }.getOrDefault(false)
                if (available != next) available = next
            }
    }
    return available
}
