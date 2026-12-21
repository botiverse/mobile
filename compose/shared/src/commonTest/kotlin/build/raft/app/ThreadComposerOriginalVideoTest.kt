package build.raft.app

import build.raft.app.data.DEFAULT_VIDEO_COMPRESSION_CAPABILITY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Send original" for the draft's videos (web `useVideoSendOriginal`, slock#19285). */
class ThreadComposerOriginalVideoTest {
    private val draftKey = "send=channel-1|parent=_|mention=channel-1"

    private val uploading =
        SharedThreadComposerAttachment(
            id = "picked-1",
            fileName = "walk.mov",
            sizeBytes = 80_000_000L,
            mimeType = "video/quicktime",
            status = "uploading",
            fileRef = "/tmp/walk.mov",
            source = "platform_picker",
        )

    /** Compressed and uploaded: the server's name and size, the picked file beside them. */
    private val ready =
        SharedThreadComposerAttachment(
            id = "server-2",
            fileName = "talk.mp4",
            sizeBytes = 9_000_000L,
            mimeType = "video/mp4",
            status = "ready",
            fileRef = "/tmp/talk.mov",
            source = "platform_picker",
            videoEncoding = "client_compressed",
            pickedVideo = SharedThreadComposerPickedVideo("talk.mov", 60_000_000L, "video/quicktime"),
        )
    private val image = SharedThreadComposerAttachment("server-3", "photo.png", mimeType = "image/png", status = "ready")

    private fun draftOf(vararg rows: SharedThreadComposerAttachment) =
        SharedThreadComposerDraftState(draftKey = draftKey, uploadedAttachments = rows.toList())

    private fun SharedThreadComposerDraftState.flip(enabled: Boolean): SharedThreadComposerDraftState =
        withSendOriginalVideo(
            SharedThreadComposerDraftIntent.SetSendOriginalVideo(
                enabled = enabled,
                restartIdsByAttachmentId = originalVideoRestarts(enabled).associate { it.id to "picked-again-${it.id}" },
                expectedDraftKey = this@ThreadComposerOriginalVideoTest.draftKey,
            )
        )

    @Test
    fun theBoxShowsForADraftVideoOnlyAndCountsWhatWasPicked() {
        assertNull(draftOf(image).originalVideoToggle())
        assertNull(draftOf(uploading).copy(removedAttachmentIds = setOf(uploading.id)).originalVideoToggle())
        assertEquals(
            ThreadComposerOriginalVideo(checked = false, totalBytes = 140_000_000L),
            draftOf(uploading, image, ready).originalVideoToggle(),
        )
    }

    @Test
    fun aFlipUploadsEveryDraftVideoAgainFromThePickedFileInItsPlace() {
        val flipped = draftOf(uploading, image, ready).flip(enabled = true)

        assertEquals(
            listOf("picked-again-picked-1", "server-3", "picked-again-server-2"),
            flipped.uploadedAttachments.map { it.id },
        )
        assertEquals(image, flipped.uploadedAttachments[1])
        val again = flipped.uploadedAttachments[2]
        assertEquals("talk.mov", again.fileName)
        assertEquals(60_000_000L, again.sizeBytes)
        assertEquals("uploading", again.status)
        assertNull(again.videoEncoding)
        assertEquals("/tmp/talk.mov", again.pickedVideoPlatformFile(again.id)?.fileRef)
        assertEquals(true, flipped.originalVideoToggle()?.checked)
        // The old uploads can no longer land, and the new rows are not taken for lost uploads.
        assertEquals(setOf("picked-1", "server-2"), flipped.removedAttachmentIds)
        assertTrue(flipped.orphanedThreadComposerUploadIds().isEmpty())
    }

    @Test
    fun aFailedVideoIsOnlyMarkedSoItsRetryUsesTheNewChoice() {
        val failed = uploading.copy(status = "failed", errorCode = "network")
        val flipped = draftOf(failed).flip(enabled = true)
        assertEquals(listOf(failed.copy(sendOriginalVideo = true)), flipped.uploadedAttachments)
    }

    @Test
    fun aFlipPlannedBeforeAnUploadFinishedChangesNothing() {
        val stale =
            SharedThreadComposerDraftIntent.SetSendOriginalVideo(
                enabled = true,
                restartIdsByAttachmentId = mapOf(uploading.id to "picked-9"),
                expectedDraftKey = draftKey,
            )
        val now = draftOf(ready)
        assertEquals(now, now.withSendOriginalVideo(stale))
    }

    @Test
    fun theChoiceNeedsAServerAndADeviceThatCompress() {
        assertTrue(canChooseOriginalVideo(DEFAULT_VIDEO_COMPRESSION_CAPABILITY, compressorAvailable = true))
        assertFalse(canChooseOriginalVideo(null, compressorAvailable = true))
        assertFalse(canChooseOriginalVideo(DEFAULT_VIDEO_COMPRESSION_CAPABILITY, compressorAvailable = false))
    }
}
