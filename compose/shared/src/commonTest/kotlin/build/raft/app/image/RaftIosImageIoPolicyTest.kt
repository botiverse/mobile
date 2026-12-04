package build.raft.app.image

import coil3.size.Dimension
import coil3.size.Scale
import coil3.size.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer

class RaftIosImageIoPolicyTest {
    private fun ftypBox(brand: String): ByteArray {
        require(brand.length == 4)
        return byteArrayOf(0x00, 0x00, 0x00, 0x18) +
            "ftyp".encodeToByteArray() +
            brand.encodeToByteArray() +
            ByteArray(12)
    }

    @Test
    fun matchesImageIoFormatsByDeclaredMimeType() {
        val supported =
            listOf(
                "image/heic",
                "image/heif",
                "image/heic-sequence",
                "image/heif-sequence",
                "image/avif",
                "image/tiff",
                "IMAGE/HEIC",
                "image/heif; charset=binary",
            )
        supported.forEach { mime ->
            assertTrue(raftShouldUseIosImageIoDecoder(mime, ByteArray(0)), "expected true for $mime")
        }

        val skiaFastPath =
            listOf(
                "image/png",
                "image/jpeg",
                "image/jpg",
                "image/gif",
                "image/webp",
                "image/bmp",
                "image/svg+xml",
                "image/x-icon",
            )
        skiaFastPath.forEach { mime ->
            assertFalse(raftShouldUseIosImageIoDecoder(mime, ftypBox("heic")), "fast path must stay on Skia for $mime")
        }
    }

    @Test
    fun sniffsHeicHeifAvifTiffMagicBytesWhenMimeTypeAbsentOrGeneric() {
        val positiveCases =
            listOf(
                "ftypheic" to ftypBox("heic"),
                "ftypheix" to ftypBox("heix"),
                "ftyphevc" to ftypBox("hevc"),
                "ftyphevx" to ftypBox("hevx"),
                "ftypheim" to ftypBox("heim"),
                "ftypheis" to ftypBox("heis"),
                "ftypmif1" to ftypBox("mif1"),
                "ftypmsf1" to ftypBox("msf1"),
                "ftypavif" to ftypBox("avif"),
                "ftypavis" to ftypBox("avis"),
                "TIFF little-endian" to byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00),
                "TIFF big-endian" to byteArrayOf(0x4D, 0x4D, 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08),
            )
        positiveCases.forEach { (label, bytes) ->
            assertTrue(raftShouldUseIosImageIoDecoder(null, bytes), "$label with null mime")
            assertTrue(raftShouldUseIosImageIoDecoder("application/octet-stream", bytes), "$label with octet-stream")
        }

        val negativeCases =
            listOf(
                "PNG" to byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A),
                "JPEG" to byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()),
                "GIF89a" to "GIF89a".encodeToByteArray(),
                "WebP" to ("RIFF".encodeToByteArray() + ByteArray(4) + "WEBP".encodeToByteArray()),
                "SVG" to "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".encodeToByteArray(),
                "MP4 video" to ftypBox("isom"),
                "truncated ftyp" to (byteArrayOf(0x00, 0x00, 0x00, 0x18) + "ftyp".encodeToByteArray() + "hei".encodeToByteArray()),
                "empty" to ByteArray(0),
            )
        negativeCases.forEach { (label, bytes) ->
            assertFalse(raftShouldUseIosImageIoDecoder(null, bytes), "$label must not route to ImageIO")
            assertFalse(raftShouldUseIosImageIoDecoder("application/octet-stream", bytes), "$label octet-stream must not route to ImageIO")
        }
    }

    @Test
    fun bufferedSourceCheckDoesNotConsumeBytes() {
        val heicBytes = ftypBox("heic")
        val heicBuffer = Buffer().write(heicBytes)
        assertTrue(raftShouldUseIosImageIoDecoder(null, heicBuffer))
        assertEquals(heicBytes.size.toLong(), heicBuffer.size)

        val pngBytes = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
        val pngBuffer = Buffer().write(pngBytes)
        assertFalse(raftShouldUseIosImageIoDecoder(null, pngBuffer))
        assertEquals(pngBytes.size.toLong(), pngBuffer.size)

        val fastPathBuffer = Buffer().write(pngBytes)
        assertFalse(raftShouldUseIosImageIoDecoder("image/png", fastPathBuffer))
        assertEquals(pngBytes.size.toLong(), fastPathBuffer.size)
    }

    @Test
    fun sniffsHeicHeifAvifAndTiffMimeTypes() {
        assertEquals("image/heic", raftSniffImageMimeType(ftypBox("heic")))
        assertEquals("image/heic", raftSniffImageMimeType(ftypBox("heix")))
        assertEquals("image/heif", raftSniffImageMimeType(ftypBox("mif1")))
        assertEquals("image/heif", raftSniffImageMimeType(ftypBox("msf1")))
        assertEquals("image/avif", raftSniffImageMimeType(ftypBox("avif")))
        assertEquals("image/tiff", raftSniffImageMimeType(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00)))
        assertEquals("image/tiff", raftSniffImageMimeType(byteArrayOf(0x4D, 0x4D, 0x00, 0x2A, 0x00, 0x08)))
    }

    @Test
    fun resolvesImageMimeTypesForFilePaths() {
        assertEquals("image/heic", raftImageMimeTypeForPath("/tmp/IMG_8947.heic"))
        assertEquals("image/heic", raftImageMimeTypeForPath("file:///cache/IMG_8947.HEIC"))
        assertEquals("image/heif", raftImageMimeTypeForPath("file:///cache/photo.heif?token=1"))
        assertEquals("image/avif", raftImageMimeTypeForPath("https://cdn.example.com/a.avif?sig=xyz"))
        assertEquals("image/tiff", raftImageMimeTypeForPath("/tmp/scan.tif"))
        assertEquals("image/tiff", raftImageMimeTypeForPath("/tmp/scan.tiff"))
        assertNull(raftImageMimeTypeForPath("/tmp/archive.bin"))
    }

    @Test
    fun appliesExifOrientationAxisSwap() {
        assertEquals(RaftOrientedImageDimensions(4032, 3024), raftOrientedImageDimensions(4032, 3024, 1))
        assertEquals(RaftOrientedImageDimensions(4032, 3024), raftOrientedImageDimensions(4032, 3024, 3))
        assertEquals(RaftOrientedImageDimensions(3024, 4032), raftOrientedImageDimensions(4032, 3024, 6))
        assertEquals(RaftOrientedImageDimensions(3024, 4032), raftOrientedImageDimensions(4032, 3024, 8))
        assertEquals(RaftOrientedImageDimensions(0, 0), raftOrientedImageDimensions(0, 3024, 6))
    }

    @Test
    fun computesImageIoMaxPixelSizeAndSampledFlag() {
        // 12 MP photo, Size.ORIGINAL capped by iOS 2048 px maxBitmapSize.
        assertEquals(
            2048,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 4032,
                srcHeight = 3024,
                requestedSize = Size.ORIGINAL,
                scale = Scale.FIT,
                maxBitmapSize = Size(2048, 2048),
            ),
        )
        assertTrue(raftIsImageIoResultSampled(4032, 3024, 2048, 1536))

        // Uncapped Size.ORIGINAL keeps full resolution without upscaling.
        assertEquals(
            4032,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 4032,
                srcHeight = 3024,
                requestedSize = Size.ORIGINAL,
                scale = Scale.FIT,
                maxBitmapSize = Size.ORIGINAL,
            ),
        )
        assertFalse(raftIsImageIoResultSampled(4032, 3024, 4032, 3024))

        // FIT vs FILL on a 4:3 photo targeting a 400x400 box.
        assertEquals(
            400,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 4032,
                srcHeight = 3024,
                requestedSize = Size(400, 400),
                scale = Scale.FIT,
                maxBitmapSize = Size(2048, 2048),
            ),
        )
        assertEquals(
            533,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 4032,
                srcHeight = 3024,
                requestedSize = Size(400, 400),
                scale = Scale.FILL,
                maxBitmapSize = Size(2048, 2048),
            ),
        )

        // Single-dimension request (height undefined).
        assertEquals(
            1000,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 4000,
                srcHeight = 2000,
                requestedSize = Size(Dimension.Pixels(1000), Dimension.Undefined),
                scale = Scale.FIT,
                maxBitmapSize = Size(2048, 2048),
            ),
        )

        // Small image must never upscale to requested or maxBitmapSize.
        assertEquals(
            640,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 640,
                srcHeight = 480,
                requestedSize = Size(2048, 2048),
                scale = Scale.FIT,
                maxBitmapSize = Size(2048, 2048),
            ),
        )
        assertFalse(raftIsImageIoResultSampled(640, 480, 640, 480))

        // Wide panorama with FILL still respects maxBitmapSize cap.
        assertEquals(
            2048,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 8000,
                srcHeight = 1000,
                requestedSize = Size(1000, 1000),
                scale = Scale.FILL,
                maxBitmapSize = Size(2048, 2048),
            ),
        )

        // Unknown source dimensions fall back cleanly to requested/max bounds.
        assertEquals(
            1200,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 0,
                srcHeight = 0,
                requestedSize = Size(1200, 900),
                scale = Scale.FIT,
                maxBitmapSize = Size(2048, 2048),
            ),
        )
        assertEquals(
            2048,
            raftComputeImageIoMaxPixelSize(
                srcWidth = 0,
                srcHeight = 0,
                requestedSize = Size.ORIGINAL,
                scale = Scale.FIT,
                maxBitmapSize = Size(2048, 2048),
            ),
        )
        assertNull(
            raftComputeImageIoMaxPixelSize(
                srcWidth = 0,
                srcHeight = 0,
                requestedSize = Size.ORIGINAL,
                scale = Scale.FIT,
                maxBitmapSize = Size.ORIGINAL,
            ),
        )
        assertFalse(raftIsImageIoResultSampled(0, 0, 1200, 900))
    }
}
