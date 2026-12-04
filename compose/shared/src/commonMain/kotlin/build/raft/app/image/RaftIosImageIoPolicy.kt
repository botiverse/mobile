package build.raft.app.image

import coil3.decode.Decoder
import coil3.size.Dimension
import coil3.size.Scale
import coil3.size.Size
import kotlin.math.roundToInt
import okio.BufferedSource

/** Leading bytes peeked to sniff HEIC/HEIF/AVIF/TIFF when [SourceFetchResult.mimeType] is absent. */
internal const val RAFT_IOS_IMAGE_IO_SNIFF_BYTES: Long = 32L

/** Formats Skia on iOS cannot decode that Apple's ImageIO handles natively. */
private val RAFT_IOS_IMAGE_IO_MIME_TYPES =
    setOf(
        "image/heic",
        "image/heif",
        "image/heic-sequence",
        "image/heif-sequence",
        "image/avif",
        "image/tiff",
    )

/** Formats Skia already decodes natively; skip peeking so common images pay zero overhead. */
private val RAFT_SKIA_FAST_PATH_MIME_TYPES =
    setOf(
        "image/png",
        "image/jpeg",
        "image/jpg",
        "image/gif",
        "image/webp",
        "image/bmp",
        "image/svg+xml",
        "image/x-icon",
        "image/vnd.microsoft.icon",
    )

/**
 * Decides from [mimeType] alone whether iOS ImageIO should handle the decode:
 * - `true`: definitely ImageIO (HEIC/HEIF/AVIF/TIFF)
 * - `false`: definitely Skia/SVG fast path (PNG/JPEG/GIF/WebP/BMP/SVG/ICO)
 * - `null`: unknown or generic MIME (`null`, blank, `application/octet-stream`); inspect header bytes.
 */
internal fun raftIosImageIoDecisionFromMimeType(mimeType: String?): Boolean? {
    val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when (normalized) {
        in RAFT_IOS_IMAGE_IO_MIME_TYPES -> true
        in RAFT_SKIA_FAST_PATH_MIME_TYPES -> false
        else -> null
    }
}

/**
 * Whether iOS should route this image through Apple's ImageIO decoder instead of Skia.
 * Uses [mimeType] first so common PNG/JPEG/GIF/WebP/SVG images take the zero-overhead fast path,
 * and falls back to magic-byte sniffing on [headerBytes] when [mimeType] is absent or generic.
 */
internal fun raftShouldUseIosImageIoDecoder(mimeType: String?, headerBytes: ByteArray): Boolean {
    raftIosImageIoDecisionFromMimeType(mimeType)?.let { return it }
    val sniffed = raftSniffImageMimeType(headerBytes) ?: return false
    return raftIosImageIoDecisionFromMimeType(sniffed) == true
}

/** [raftShouldUseIosImageIoDecoder] on a [BufferedSource] without consuming it. */
internal fun raftShouldUseIosImageIoDecoder(mimeType: String?, source: BufferedSource): Boolean {
    raftIosImageIoDecisionFromMimeType(mimeType)?.let { return it }
    val peek = source.peek()
    peek.request(RAFT_IOS_IMAGE_IO_SNIFF_BYTES)
    val available = minOf(peek.buffer.size, RAFT_IOS_IMAGE_IO_SNIFF_BYTES)
    return raftShouldUseIosImageIoDecoder(mimeType, peek.readByteArray(available))
}

internal data class RaftOrientedImageDimensions(
    val width: Int,
    val height: Int,
)

/**
 * Pixel dimensions after applying EXIF / ImageIO orientation (`kCGImagePropertyOrientation`).
 * Orientations 5–8 rotate 90°/270° (or transpose/transverse), swapping width and height.
 */
internal fun raftOrientedImageDimensions(
    rawWidth: Int,
    rawHeight: Int,
    exifOrientation: Int,
): RaftOrientedImageDimensions {
    if (rawWidth <= 0 || rawHeight <= 0) return RaftOrientedImageDimensions(0, 0)
    return if (exifOrientation in 5..8) {
        RaftOrientedImageDimensions(width = rawHeight, height = rawWidth)
    } else {
        RaftOrientedImageDimensions(width = rawWidth, height = rawHeight)
    }
}

/**
 * Computes the long-edge pixel bound to pass as `kCGImageSourceThumbnailMaxPixelSize` to
 * `CGImageSourceCreateThumbnailAtIndex`, respecting both [requestedSize]/[scale] and
 * [maxBitmapSize] while never upscaling past the source's oriented dimensions.
 *
 * Returns `null` only when neither source dimensions nor any size cap are known.
 */
internal fun raftComputeImageIoMaxPixelSize(
    srcWidth: Int,
    srcHeight: Int,
    requestedSize: Size,
    scale: Scale,
    maxBitmapSize: Size,
): Int? {
    val reqW = (requestedSize.width as? Dimension.Pixels)?.px?.takeIf { it > 0 }
    val reqH = (requestedSize.height as? Dimension.Pixels)?.px?.takeIf { it > 0 }
    val maxW = (maxBitmapSize.width as? Dimension.Pixels)?.px?.takeIf { it > 0 }
    val maxH = (maxBitmapSize.height as? Dimension.Pixels)?.px?.takeIf { it > 0 }

    if (srcWidth > 0 && srcHeight > 0) {
        val srcLongEdge = maxOf(srcWidth, srcHeight)
        val requestMultiplier =
            when {
                reqW != null && reqH != null -> {
                    val widthPct = reqW.toDouble() / srcWidth.toDouble()
                    val heightPct = reqH.toDouble() / srcHeight.toDouble()
                    when (scale) {
                        Scale.FILL -> maxOf(widthPct, heightPct)
                        Scale.FIT -> minOf(widthPct, heightPct)
                    }
                }
                reqW != null -> reqW.toDouble() / srcWidth.toDouble()
                reqH != null -> reqH.toDouble() / srcHeight.toDouble()
                else -> 1.0
            }.coerceAtMost(1.0)

        var dstW = (srcWidth.toDouble() * requestMultiplier).roundToInt().coerceAtLeast(1)
        var dstH = (srcHeight.toDouble() * requestMultiplier).roundToInt().coerceAtLeast(1)

        val capWidthPct = if (maxW != null && dstW > maxW) maxW.toDouble() / dstW.toDouble() else 1.0
        val capHeightPct = if (maxH != null && dstH > maxH) maxH.toDouble() / dstH.toDouble() else 1.0
        val capMultiplier = minOf(capWidthPct, capHeightPct).coerceAtMost(1.0)
        if (capMultiplier < 1.0) {
            dstW = (dstW.toDouble() * capMultiplier).roundToInt().coerceAtLeast(1)
            dstH = (dstH.toDouble() * capMultiplier).roundToInt().coerceAtLeast(1)
        }
        return maxOf(dstW, dstH).coerceIn(1, srcLongEdge)
    }

    val reqBound = listOfNotNull(reqW, reqH).maxOrNull()
    val capBound = listOfNotNull(maxW, maxH).minOrNull()
    return when {
        reqBound != null && capBound != null -> minOf(reqBound, capBound)
        reqBound != null -> reqBound
        capBound != null -> capBound
        else -> null
    }
}

/** Whether the ImageIO-decoded bitmap was downsampled relative to the oriented source dimensions. */
internal fun raftIsImageIoResultSampled(
    srcWidth: Int,
    srcHeight: Int,
    decodedWidth: Int,
    decodedHeight: Int,
): Boolean = srcWidth > 0 && srcHeight > 0 && (decodedWidth < srcWidth || decodedHeight < srcHeight)

/**
 * Optional platform raster decoder factory for formats not supported by the default decoder
 * (Apple ImageIO on iOS for HEIC/HEIF/AVIF/TIFF; null on Android and Desktop).
 */
internal expect fun raftPlatformRasterImageDecoderFactory(): Decoder.Factory?
