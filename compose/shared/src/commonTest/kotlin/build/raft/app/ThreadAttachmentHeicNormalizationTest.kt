package build.raft.app

import build.raft.app.data.PlatformFile
import build.raft.app.thread.ThreadInlineImageOriginalAutoLoadMaxBytes
import build.raft.app.thread.threadAttachmentHeicConversionMimeType
import build.raft.app.thread.threadAttachmentHeicJpegFileName
import build.raft.app.thread.threadAttachmentIsHeicImage
import build.raft.app.thread.threadAttachmentNormalizeHeicImages
import build.raft.app.thread.threadInlineImageDefersLargeOriginal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** slock#18750: HEIC/HEIF uploads become JPEG; no-thumbnail large originals wait for a tap. */
class ThreadAttachmentHeicNormalizationTest {
    private val sharedHeic =
        PlatformFile(
            id = "share-1",
            fileName = "IMG_0001.HEIC",
            mimeType = "image/heic",
            sizeBytes = 3_100_000,
            fileRef = "file:///group/ExternalShareInbox/t/IMG_0001.HEIC",
            source = "external_share",
        )
    private val pickedJpeg =
        PlatformFile(id = "j", fileName = "photo.jpg", mimeType = "image/jpeg", fileRef = "file:///cache/photo.jpg", source = "platform_picker")
    private val converted =
        PlatformFile(
            id = "",
            fileName = "IMG_0001.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 2_400_000,
            previewUri = "file:///cache/composer-image-1.jpg",
            fileRef = "file:///cache/composer-image-1.jpg",
            source = "composer_image_compressor",
        )

    @Test
    fun heicAndHeifAreRecognizedByTypeOrByNameWhenTheTypeIsGeneric() {
        assertTrue(threadAttachmentIsHeicImage("IMG_0001.HEIC", "image/heic"))
        assertTrue(threadAttachmentIsHeicImage("photo", "image/heif"))
        assertTrue(threadAttachmentIsHeicImage("photo", "image/heic; charset=binary"))
        assertTrue(threadAttachmentIsHeicImage("burst", "image/heic-sequence"))
        assertTrue(threadAttachmentIsHeicImage("IMG_0002.heic", null))
        assertTrue(threadAttachmentIsHeicImage("IMG_0002.HEIF", ""))
        assertTrue(threadAttachmentIsHeicImage("IMG_0002.hif", "application/octet-stream"))
        assertTrue(threadAttachmentIsHeicImage("IMG_0002.heic", "image/*"))
    }

    @Test
    fun otherConcreteTypesAreNotConvertedWhateverTheirName() {
        assertFalse(threadAttachmentIsHeicImage("photo.jpg", "image/jpeg"))
        assertFalse(threadAttachmentIsHeicImage("photo.png", "image/png"))
        // A HEVC movie is a video, not a HEIF still.
        assertFalse(threadAttachmentIsHeicImage("clip.heic", "video/quicktime"))
        assertFalse(threadAttachmentIsHeicImage("notes.heic", "application/pdf"))
        assertFalse(threadAttachmentIsHeicImage("archive.zip", null))
        assertFalse(threadAttachmentIsHeicImage("heic", null))
    }

    @Test
    fun theConverterAlwaysReceivesAnImageType() {
        assertEquals("image/heif", threadAttachmentHeicConversionMimeType("image/heif"))
        assertEquals("image/heic", threadAttachmentHeicConversionMimeType("application/octet-stream"))
        assertEquals("image/heic", threadAttachmentHeicConversionMimeType(null))
        assertEquals("IMG_0001.jpg", threadAttachmentHeicJpegFileName("IMG_0001.HEIC"))
        assertEquals("image.jpg", threadAttachmentHeicJpegFileName(""))
    }

    @Test
    fun aHeicIsReplacedByItsJpegKeepingItsRowIdAndSourceWhileOtherFilesPassThrough() = runTest {
        val converting = mutableListOf<String>()
        val result =
            threadAttachmentNormalizeHeicImages(
                files = listOf(sharedHeic, pickedJpeg),
                convert = { converting += it.id; converted },
            )
        assertEquals(listOf("share-1"), converting)
        assertEquals(2, result.size)
        val jpeg = result[0]
        assertEquals("share-1", jpeg.id)
        assertEquals("external_share", jpeg.source)
        assertEquals("IMG_0001.jpg", jpeg.fileName)
        assertEquals("image/jpeg", jpeg.mimeType)
        assertEquals(2_400_000L, jpeg.sizeBytes)
        assertEquals("file:///cache/composer-image-1.jpg", jpeg.fileRef)
        assertEquals("file:///cache/composer-image-1.jpg", jpeg.previewUri)
        assertEquals(pickedJpeg, result[1])
    }

    @Test
    fun noHeicMeansNoConverterCall() = runTest {
        var called = false
        val files = listOf(pickedJpeg)
        assertEquals(files, threadAttachmentNormalizeHeicImages(files, convert = { called = true; converted }))
        assertFalse(called)
    }

    @Test
    fun aFailedEchoingOrThrowingConversionKeepsTheOriginalSoTheUploadStillGoes() = runTest {
        val logs = mutableListOf<String>()
        assertEquals(listOf(sharedHeic), threadAttachmentNormalizeHeicImages(listOf(sharedHeic), convert = { null }, log = { logs += it }))
        assertEquals(listOf(sharedHeic), threadAttachmentNormalizeHeicImages(listOf(sharedHeic), convert = { it }))
        assertEquals(
            listOf(sharedHeic),
            threadAttachmentNormalizeHeicImages(listOf(sharedHeic), convert = { error("decoder") }),
        )
        val noRef = sharedHeic.copy(fileRef = null)
        assertEquals(listOf(noRef), threadAttachmentNormalizeHeicImages(listOf(noRef), convert = { converted }))
        assertTrue(logs.single().contains("result=kept_original"))
    }

    @Test
    fun aLargeOriginalWithoutAnyThumbnailWaitsForATap() {
        val large = ThreadInlineImageOriginalAutoLoadMaxBytes + 1
        assertTrue(threadInlineImageDefersLargeOriginal(large, hasThumbnail = null, localModel = null, thumbnailUrl = null, rasterPreviewUrl = null))
        assertTrue(threadInlineImageDefersLargeOriginal(large, hasThumbnail = false, localModel = "", thumbnailUrl = " ", rasterPreviewUrl = ""))
    }

    @Test
    fun anythingSmallerThanTheOriginalOrASmallOriginalStillLoadsInline() {
        val large = ThreadInlineImageOriginalAutoLoadMaxBytes + 1
        // A thumbnail exists (announced, on the message, or a raster preview): it is what loads.
        assertFalse(threadInlineImageDefersLargeOriginal(large, hasThumbnail = true, localModel = null, thumbnailUrl = null, rasterPreviewUrl = null))
        assertFalse(threadInlineImageDefersLargeOriginal(large, hasThumbnail = null, localModel = null, thumbnailUrl = "https://cdn/t.webp", rasterPreviewUrl = null))
        assertFalse(threadInlineImageDefersLargeOriginal(large, hasThumbnail = null, localModel = null, thumbnailUrl = null, rasterPreviewUrl = "https://cdn/r.png"))
        // This device sent it: the local copy shows, nothing downloads.
        assertFalse(threadInlineImageDefersLargeOriginal(large, hasThumbnail = null, localModel = "file:///cache/sent.jpg", thumbnailUrl = null, rasterPreviewUrl = null))
        // Small or unknown size: as before.
        assertFalse(threadInlineImageDefersLargeOriginal(ThreadInlineImageOriginalAutoLoadMaxBytes, hasThumbnail = null, localModel = null, thumbnailUrl = null, rasterPreviewUrl = null))
        assertFalse(threadInlineImageDefersLargeOriginal(0L, hasThumbnail = null, localModel = null, thumbnailUrl = null, rasterPreviewUrl = null))
    }
}
