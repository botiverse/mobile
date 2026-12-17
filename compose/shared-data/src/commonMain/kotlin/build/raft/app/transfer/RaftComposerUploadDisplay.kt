package build.raft.app.transfer

import build.raft.app.data.VideoCompressionUiProgress
import build.raft.app.resources.*


/** What a composer attachment chip says about its upload or discard (the web's chip states). */
enum class RaftComposerUploadPhase {
    Checking,
    CompressingQueued,
    Compressing,
    Uploading,
    Finishing,
    Removing,
    Failed,
    DiscardFailed,
}

/**
 * The upload state the composer attachment tray renders, derived from the upload meter only
 * ([raftComposerUploadDisplay]); the tray does no math of its own.
 *
 * - [percent]: the bar value. 0 before the first byte, 1..99 while compressing/uploading, 99 while
 *   finishing, never 100 (a server confirmed upload is a ready attachment with no overlay). Null
 *   means no bar: checking, queued to compress, removing, failed, discard-failed, or unknown total.
 * - [label]: "Checking file…", "Waiting to compress", "Compressing 42%", "Uploading" (0% or
 *   unknown), "42%", "Finishing upload…" (finishing or 99%), "Removing attachment…",
 *   "Upload failed", "Removal failed. Choose Remove to try again.".
 *   Render with `label.localized()`.
 */
data class RaftComposerUploadDisplay(
    val phase: RaftComposerUploadPhase,
    val percent: Int?,
    val label: StringDesc
)

/**
 * The chip state of one composer attachment: [status] is the attachment's status word
 * ("queued", "uploading", "failed", "ready", "removing", "discard_failed"), [transfer] its upload
 * meter state, null until the upload has started sending (the file is still being checked: size,
 * limits, upload session), and [compressionProgress] its active client-side video compression state
 * before upload starts. Null for a ready attachment and for one queued behind others (no overlay,
 * like the web).
 */
fun raftComposerUploadDisplay(
    status: String,
    transfer: RaftTransferProgress?,
    compressionProgress: VideoCompressionUiProgress? = null,
): RaftComposerUploadDisplay? =
    when (status) {
        "removing" ->
            RaftComposerUploadDisplay(
                RaftComposerUploadPhase.Removing,
                null,
                Res.string.thread_composer_attachment_removing.desc()
            )
        "discard_failed" ->
            RaftComposerUploadDisplay(
                RaftComposerUploadPhase.DiscardFailed,
                null,
                Res.string.thread_composer_attachment_discard_failed.desc()
            )
        "failed" ->
            RaftComposerUploadDisplay(RaftComposerUploadPhase.Failed, null, Res.string.thread_composer_attachment_upload_failed.desc())
        "uploading" -> {
            if (compressionProgress != null) {
                when (compressionProgress) {
                    VideoCompressionUiProgress.Queued ->
                        RaftComposerUploadDisplay(
                            RaftComposerUploadPhase.CompressingQueued,
                            null,
                            Res.string.thread_composer_attachment_video_compress_queued.desc(),
                        )
                    is VideoCompressionUiProgress.Compressing -> {
                        val clamped = compressionProgress.percent.coerceIn(0, 99)
                        RaftComposerUploadDisplay(
                            RaftComposerUploadPhase.Compressing,
                            clamped,
                            Res.string.thread_composer_attachment_video_compressing.format("$clamped%"),
                        )
                    }
                }
            } else {
                val percent = transfer?.percent
                when {
                    transfer == null ->
                        RaftComposerUploadDisplay(RaftComposerUploadPhase.Checking, null, Res.string.thread_composer_attachment_checking.desc())
                    transfer.phase == RaftTransferPhase.Finishing || (percent != null && percent >= 99) ->
                        RaftComposerUploadDisplay(RaftComposerUploadPhase.Finishing, 99, Res.string.thread_composer_attachment_finishing.desc())
                    percent == null || percent <= 0 ->
                        // The web draws the empty bar while nothing is sent yet; no bar at all when the
                        // total is unknown.
                        RaftComposerUploadDisplay(
                            RaftComposerUploadPhase.Uploading,
                            if (transfer.bytesTotal != null) 0 else null,
                            Res.string.thread_composer_attachment_uploading.desc()
                        )
                    else -> RaftComposerUploadDisplay(RaftComposerUploadPhase.Uploading, percent, StringDesc.Raw("$percent%"))
                }
            }
        }
        else -> null
    }
