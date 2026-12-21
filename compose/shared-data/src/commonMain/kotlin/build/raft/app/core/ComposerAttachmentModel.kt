package build.raft.app

import build.raft.app.data.VideoCompressionUiProgress
import build.raft.app.transfer.RaftTransferProgress
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class SharedThreadComposerAttachment(
    val id: String,
    val fileName: String,
    val sizeLabel: String = "",
    val sizeBytes: Long = 0L,
    val mimeType: String? = null,
    val previewUri: String? = null,
    val status: String = "ready",
    val errorCode: String? = null,
    val fileRef: String? = null,
    val source: String? = null,
    val externalShareToken: String? = null,
    val externalShareAccountId: String? = null,
    val externalShareServerId: String? = null,
    /** The "Send original" box: this video's upload goes as picked, uncompressed. */
    val sendOriginalVideo: Boolean = false,
    /** What the finished upload declared as `videoEncoding`; null for anything but such a video. */
    val videoEncoding: String? = null,
    /** On a ready video: what was picked, to upload it again from [fileRef] when the box flips. */
    val pickedVideo: SharedThreadComposerPickedVideo? = null,
    /**
     * The upload meter's state (owned by the upload attempt in the Thread page): null until the
     * upload starts sending, Done once the server confirmed it. Not persisted: a restored draft
     * re-uploads.
     */
    @Transient val uploadTransfer: RaftTransferProgress? = null,
    /** Client-side video compression state before upload starts; null outside compression. */
    @Transient val compressionProgress: VideoCompressionUiProgress? = null,
)

/** A picked video as it was before compression renamed and shrank it. */
@Serializable
data class SharedThreadComposerPickedVideo(
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String? = null,
)
