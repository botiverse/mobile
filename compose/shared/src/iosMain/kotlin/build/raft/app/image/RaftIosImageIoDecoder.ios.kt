@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app.image

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import okio.use
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFNumberGetTypeID
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSNumber
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceGetCount
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCache
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize

internal actual fun raftPlatformRasterImageDecoderFactory(): Decoder.Factory? = RaftIosImageIoDecoder.Factory()

/**
 * Apple ImageIO decoder for iOS Coil loads whose format Skia cannot decode (HEIC, HEIF, AVIF,
 * TIFF). Uses `CGImageSourceCreateThumbnailAtIndex` with `kCGImageSourceCreateThumbnailWithTransform`
 * and `kCGImageSourceThumbnailMaxPixelSize` so 12–48 MP camera photos are orientation-corrected and
 * downsampled directly during decode without allocating a full-resolution intermediate bitmap.
 */
internal class RaftIosImageIoDecoder(
    private val source: ImageSource,
    private val options: Options,
) : Decoder {
    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use { it.readByteArray() }
        if (bytes.isEmpty()) {
            error("ImageIO decoder received empty image data")
        }
        val cfData =
            bytes.usePinned { pinned ->
                CFDataCreate(
                    kCFAllocatorDefault,
                    pinned.addressOf(0).reinterpret<UByteVar>(),
                    bytes.size.toLong(),
                )
            } ?: error("Failed to allocate CFData for ImageIO decode")
        try {
            val imageSource =
                CGImageSourceCreateWithData(cfData, null)
                    ?: error("ImageIO failed to open image source")
            try {
                if (CGImageSourceGetCount(imageSource) == 0uL) {
                    error("ImageIO source contains no images")
                }
                val oriented = readOrientedSourceDimensions(imageSource)
                val maxPixelSize =
                    raftComputeImageIoMaxPixelSize(
                        srcWidth = oriented.width,
                        srcHeight = oriented.height,
                        requestedSize = options.size,
                        scale = options.scale,
                        maxBitmapSize = options.maxBitmapSize,
                    )
                val thumbnailOptions = createThumbnailOptions(maxPixelSize)
                val cgImage =
                    try {
                        thumbnailOptions?.let { CGImageSourceCreateThumbnailAtIndex(imageSource, 0uL, it) }
                            ?: CGImageSourceCreateImageAtIndex(imageSource, 0uL, null)
                    } finally {
                        if (thumbnailOptions != null) CFRelease(thumbnailOptions)
                    } ?: error("ImageIO failed to decode image")
                try {
                    val decodedWidth = CGImageGetWidth(cgImage).toInt()
                    val decodedHeight = CGImageGetHeight(cgImage).toInt()
                    if (decodedWidth <= 0 || decodedHeight <= 0) {
                        error("ImageIO produced invalid dimensions: ${decodedWidth}x$decodedHeight")
                    }
                    val bitmap = renderCgImageToSkiaBitmap(cgImage, decodedWidth, decodedHeight)
                    val isSampled =
                        raftIsImageIoResultSampled(
                            srcWidth = oriented.width,
                            srcHeight = oriented.height,
                            decodedWidth = decodedWidth,
                            decodedHeight = decodedHeight,
                        )
                    return DecodeResult(
                        image = bitmap.asImage(),
                        isSampled = isSampled,
                    )
                } finally {
                    CGImageRelease(cgImage)
                }
            } finally {
                CFRelease(imageSource)
            }
        } finally {
            CFRelease(cfData)
        }
    }

    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            if (!raftShouldUseIosImageIoDecoder(result.mimeType, result.source.source())) {
                return null
            }
            return RaftIosImageIoDecoder(result.source, options)
        }
    }
}

private fun readOrientedSourceDimensions(imageSource: CGImageSourceRef): RaftOrientedImageDimensions {
    val properties = CGImageSourceCopyPropertiesAtIndex(imageSource, 0uL, null) ?: return RaftOrientedImageDimensions(0, 0)
    return try {
        val rawWidth = properties.readIntProperty(kCGImagePropertyPixelWidth) ?: 0
        val rawHeight = properties.readIntProperty(kCGImagePropertyPixelHeight) ?: 0
        val orientation = properties.readIntProperty(kCGImagePropertyOrientation) ?: 1
        raftOrientedImageDimensions(rawWidth, rawHeight, orientation)
    } finally {
        CFRelease(properties)
    }
}

private fun CFDictionaryRef.readIntProperty(key: CFStringRef?): Int? {
    if (key == null) return null
    val raw = CFDictionaryGetValue(this, key) ?: return null
    if (CFGetTypeID(raw) != CFNumberGetTypeID()) return null
    val retained = CFRetain(raw) ?: return null
    val number = CFBridgingRelease(retained) as? NSNumber ?: return null
    return number.intValue
}

private fun createThumbnailOptions(maxPixelSize: Int?): CFMutableDictionaryRef? {
    val dict =
        CFDictionaryCreateMutable(
            allocator = kCFAllocatorDefault,
            capacity = 5L,
            keyCallBacks = kCFTypeDictionaryKeyCallBacks.ptr,
            valueCallBacks = kCFTypeDictionaryValueCallBacks.ptr,
        ) ?: return null
    CFDictionarySetValue(dict, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
    CFDictionarySetValue(dict, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
    CFDictionarySetValue(dict, kCGImageSourceShouldCache, kCFBooleanFalse)
    CFDictionarySetValue(dict, kCGImageSourceShouldCacheImmediately, kCFBooleanFalse)
    if (maxPixelSize != null && maxPixelSize > 0) {
        val cfMaxPixelSize =
            memScoped {
                val maxEdge = alloc<IntVar>()
                maxEdge.value = maxPixelSize
                CFNumberCreate(kCFAllocatorDefault, kCFNumberSInt32Type, maxEdge.ptr)
            }
        if (cfMaxPixelSize != null) {
            try {
                CFDictionarySetValue(dict, kCGImageSourceThumbnailMaxPixelSize, cfMaxPixelSize)
            } finally {
                CFRelease(cfMaxPixelSize)
            }
        }
    }
    return dict
}

private fun renderCgImageToSkiaBitmap(
    cgImage: CGImageRef,
    width: Int,
    height: Int,
): Bitmap {
    val rowBytesLong = width.toLong() * 4L
    val totalBytesLong = rowBytesLong * height.toLong()
    if (rowBytesLong <= 0L || totalBytesLong <= 0L || totalBytesLong > Int.MAX_VALUE.toLong()) {
        error("Decoded image buffer size overflow: ${width}x$height")
    }
    val rowBytes = rowBytesLong.toInt()
    val pixels = ByteArray(totalBytesLong.toInt())
    val colorSpace =
        CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
            ?: CGColorSpaceCreateDeviceRGB()
            ?: error("Failed to create RGB CGColorSpace")
    try {
        val bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
        pixels.usePinned { pinned ->
            val context =
                CGBitmapContextCreate(
                    data = pinned.addressOf(0),
                    width = width.toULong(),
                    height = height.toULong(),
                    bitsPerComponent = 8uL,
                    bytesPerRow = rowBytes.toULong(),
                    space = colorSpace,
                    bitmapInfo = bitmapInfo,
                ) ?: error("Failed to create CGBitmapContext (${width}x$height)")
            try {
                CGContextDrawImage(
                    context,
                    CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
                    cgImage,
                )
            } finally {
                CGContextRelease(context)
            }
        }
    } finally {
        CGColorSpaceRelease(colorSpace)
    }
    val imageInfo =
        ImageInfo(
            width = width,
            height = height,
            colorType = ColorType.RGBA_8888,
            alphaType = ColorAlphaType.PREMUL,
            colorSpace = ColorSpace.sRGB,
        )
    val bitmap = Bitmap()
    if (!bitmap.installPixels(imageInfo, pixels, rowBytes)) {
        error("Failed to install decoded pixels into Skia Bitmap (${width}x$height)")
    }
    bitmap.setImmutable()
    return bitmap
}
