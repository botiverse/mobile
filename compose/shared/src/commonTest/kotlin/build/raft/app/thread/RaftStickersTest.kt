package build.raft.app.thread

import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.*
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RaftStickersTest {
    @Test
    fun retryCanRefreshCredentialsButCannotSwitchOwner() {
        val first = ReplyCacheProvenance("prod", "me", "server", 1, authGeneration = 1)
        val refreshed = first.copy(authGeneration = 2)
        assertEquals(first.namespaceId, refreshed.raftStickerOwner("server", "me"))
        assertNull(refreshed.raftStickerOwner("other", "me"))
        assertNull(refreshed.raftStickerOwner("server", "other"))
        assertNull(null.raftStickerOwner("server", "me"))
        assertFalse(first.namespaceId == refreshed.copy(environmentId = "test").raftStickerOwner("server", "me"))
    }

    @Test
    fun capabilityTimeoutIsNotLegacySuccess() {
        val legacy = AttachmentUploadCapabilities(maxBytes = 52428800L)
        assertNull(DataResult.Error(ScreenError("timeout")).raftStickerCapabilities())
        assertEquals(legacy, DataResult.Content(legacy).raftStickerCapabilities())
    }

    @Test
    fun reduceQualityOnlyWhenOverLimit() {
        val attempts = mutableListOf<Int>()
        raftStickerBytes { attempts.add(it); ByteArray(262144) }
        assertEquals(listOf(95), attempts)
        attempts.clear()
        val bytes = raftStickerBytes { attempts.add(it); ByteArray(if (it == 95) 262145 else 200000) }
        assertEquals(listOf(95, 80), attempts)
        assertEquals(200000, bytes.size)
    }

    @Test
    fun stickersRequireExplicitServerOptIn() {
        assertTrue(MOBILE_STICKERS_V0_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_STICKERS_V0_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
    }

    @Test
    fun stickerPreviewYieldsToLocalAdmissionAndOwnServerEchoOnly() {
        val row = buildThreadPendingSendMessage(
            "local-1", RaftThreadPendingSendContext(channelId = "channel", body = "", randomId = "nonce"), null,
        )
        assertFalse(row.copy(isStickerUploadPreview = true).canShowRaftMessageMenu())
        assertTrue(row.canShowRaftMessageMenu())
        assertTrue(row.copy(randomId = null).matchesRaftSticker(row))
        assertTrue(row.copy(id = "remote").matchesRaftSticker(row))
        assertFalse(row.copy(id = "remote", authorId = "other").matchesRaftSticker(row))
        assertFalse(row.copy(id = "remote", randomId = "next").matchesRaftSticker(row))
        assertFalse(row.copy(id = "remote", randomId = null).matchesRaftSticker(row.copy(randomId = null)))
    }

    @Test
    fun onlySingleMarkedImagesUseStickerPresentation() {
        val image = RaftThreadAttachmentItem("a", "raft-sticker-otter-v1-0.webp", "image/webp")
        val sticker = image.copy(presentation = "sticker")
        assertEquals(sticker, listOf(sticker).raftStickerOrNull(true))
        assertNull(listOf(sticker).raftStickerOrNull(false))
        assertNull(listOf(image).raftStickerOrNull(true))
        assertNull(listOf(sticker, image).raftStickerOrNull(true))
        assertNull(listOf(sticker.copy(name = "doc.pdf", mimeType = "application/pdf")).raftStickerOrNull(true))
    }

    @Test
    fun matchesOnlySupportedOtterFiles() {
        for (pose in 0..8) {
            val webp = stickerFile(pose, byteArrayOf(1, 2))
            assertEquals(pose, raftStickerPose(webp.fileName, webp.mimeType))
            assertNull(raftStickerPose(webp.fileName, "image/png"))
            assertNull(raftStickerPose("raft-sticker-otter-v1-$pose.png", "image/webp"))
            assertEquals(pose, raftStickerPose("raft-sticker-otter-v1-$pose.png", "IMAGE/PNG; charset=binary"))
        }
        for (name in listOf("photo.png", "raft-sticker-otter-v1-9.png", "raft-sticker-otter-v2-1.png", "raft-sticker-otter-v1-1.png.html")) {
            assertNull(raftStickerPose(name, "image/png"))
        }
        for (mime in listOf(null, "text/html", "image/jpeg")) {
            assertNull(raftStickerPose("raft-sticker-otter-v1-0.png", mime))
        }
    }
}
