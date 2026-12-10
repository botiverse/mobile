package build.raft.app.thread

import build.raft.app.data.PlatformFile

/**
 * slock#18750: the server no longer decodes HEIC/HEIF. Such an upload keeps its original, gets no
 * thumbnail and cannot be shown on the web, so every composer upload converts a HEIC/HEIF image to
 * JPEG before it is admitted. The picked-photo editor path already sends JPEG when it compresses;
 * this covers the rest (share-in, File picks, drops, desktop paste, "original image" picks).
 *
 * Whether a file is a HEIC/HEIF still image: by its MIME type, or by its extension when the MIME is
 * missing or generic. A video MIME is never an image (HEVC movies share the codec, not the type).
 */
internal fun threadAttachmentIsHeicImage(fileName: String, mimeType: String?): Boolean {
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (mime in ThreadAttachmentHeicMimeTypes) return true
    // A concrete other type (image/jpeg, video/quicktime, application/pdf) is what the provider
    // says it is; only a missing or generic type defers to the name.
    if (mime !in ThreadAttachmentGenericMimeTypes) return false
    val extension = fileName.substringAfterLast('/').substringAfterLast('.', "").trim().lowercase()
    return extension in ThreadAttachmentHeicExtensions
}

private val ThreadAttachmentGenericMimeTypes =
    setOf("", "application/octet-stream", "binary/octet-stream", "image/*", "*/*")

/** The MIME type sent to the host converter, which accepts only `image/` input. */
internal fun threadAttachmentHeicConversionMimeType(mimeType: String?): String {
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    return if (mime in ThreadAttachmentHeicMimeTypes) mime else "image/heic"
}

private val ThreadAttachmentHeicMimeTypes =
    setOf(
        "image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence",
        "image/x-heic", "image/x-heif",
    )

private val ThreadAttachmentHeicExtensions = setOf("heic", "heif", "hif")

/**
 * Replaces each HEIC/HEIF image in [files] with the JPEG [convert] returns, keeping the file's
 * local id and source so its composer row (a queued share-in row, a retry) stays the same row.
 * A file the host cannot convert keeps its own bytes and is logged: the upload still goes, as a
 * file without a thumbnail, rather than silently dropping what the user picked.
 */
internal suspend fun threadAttachmentNormalizeHeicImages(
    files: List<PlatformFile>,
    convert: suspend (PlatformFile) -> PlatformFile?,
    log: (String) -> Unit = {},
): List<PlatformFile> {
    if (files.none { threadAttachmentIsHeicImage(it.fileName, it.mimeType) }) return files
    return files.map { file ->
        if (!threadAttachmentIsHeicImage(file.fileName, file.mimeType)) return@map file
        val sourceRef = file.fileRef?.trim().orEmpty()
        if (sourceRef.isEmpty()) {
            log("thread_attachment_heic_convert result=kept_original reason=no_file_ref source=${file.source}")
            return@map file
        }
        val converted =
            runCatching { convert(file) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .getOrNull()
                ?.takeIf { output ->
                    val outputRef = output.fileRef?.trim().orEmpty()
                    outputRef.isNotEmpty() && outputRef != sourceRef
                }
        if (converted == null) {
            log("thread_attachment_heic_convert result=kept_original reason=convert_failed source=${file.source}")
            return@map file
        }
        log(
            "thread_attachment_heic_convert result=converted source=${file.source} " +
                "sourceBytes=${file.sizeBytes ?: -1} outputBytes=${converted.sizeBytes ?: -1}"
        )
        file.copy(
            fileName = converted.fileName.ifBlank { threadAttachmentHeicJpegFileName(file.fileName) },
            mimeType = "image/jpeg",
            sizeBytes = converted.sizeBytes,
            previewUri = converted.previewUri?.takeIf(String::isNotBlank) ?: converted.fileRef,
            bytes = ByteArray(0),
            fileRef = converted.fileRef,
        )
    }
}

/** `IMG_0001.HEIC` -> `IMG_0001.jpg`, as the host converter names its output. */
internal fun threadAttachmentHeicJpegFileName(fileName: String): String {
    val leaf = fileName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "image" }
    val stem = leaf.substringBeforeLast('.', leaf).ifBlank { "image" }
    return "$stem.jpg"
}
