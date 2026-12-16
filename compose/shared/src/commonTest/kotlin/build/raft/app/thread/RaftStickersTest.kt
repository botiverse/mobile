package build.raft.app.thread

import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.AttachmentUploadCapabilities
import build.raft.app.data.DataResult
import build.raft.app.data.MOBILE_STICKERS_V0_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.STICKER_PACKS
import build.raft.app.data.ScreenError
import build.raft.app.data.StickerLimits
import build.raft.app.data.StickerPackCapabilityDto
import build.raft.app.data.StickerRef
import build.raft.app.data.resolveSticker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun matchesOnlySupportedLegacyOtterFilesAndMapsToBundledRefs() {
        for (pose in 0..8) {
            assertEquals(pose, raftStickerPose("raft-sticker-otter-v1-$pose.webp", "image/webp"))
            assertNull(raftStickerPose("raft-sticker-otter-v1-$pose.webp", "image/png"))
            assertNull(raftStickerPose("raft-sticker-otter-v1-$pose.png", "image/webp"))
            assertEquals(pose, raftStickerPose("raft-sticker-otter-v1-$pose.png", "IMAGE/PNG; charset=binary"))
            val mapped = assertNotNull(legacyOtterPoseToStickerRef(pose))
            assertNotNull(resolveSticker(mapped))
        }
        assertNull(legacyOtterPoseToStickerRef(-1))
        assertNull(legacyOtterPoseToStickerRef(9))
        for (name in listOf("photo.png", "raft-sticker-otter-v1-9.png", "raft-sticker-otter-v2-1.png", "raft-sticker-otter-v1-1.png.html")) {
            assertNull(raftStickerPose(name, "image/png"))
        }
        for (mime in listOf(null, "text/html", "image/jpeg")) {
            assertNull(raftStickerPose("raft-sticker-otter-v1-0.png", mime))
        }
    }

    @Test
    fun savedFavoritesMigrateFromLegacyPosesAndRoundTripV2() {
        val migrated = migrateLegacyOtterFavorites("2, 0, 99, bad, 2, 8")
        assertEquals(
            listOf(
                StickerRef("raft.otters", 1, "heart"),
                StickerRef("raft.otters", 1, "thumbs-up"),
                StickerRef("raft.otters", 1, "shock"),
            ),
            migrated,
        )
        val encoded = encodeSavedStickerRefs(migrated)
        assertEquals("raft.otters@1:heart,raft.otters@1:thumbs-up,raft.otters@1:shock", encoded)
        assertEquals(migrated, decodeSavedStickerRefs("$encoded,unknown.pack@1:foo,broken"))
    }

    @Test
    fun capabilityIntersectionRestrictsPacksAndFallsBackOnOlderServers() {
        val otterRef = StickerRef("raft.otters", 1, "thumbs-up")
        val legacyLimits = StickerLimits(maxBytes = 262144, maxEdgePx = 512, mimeTypes = listOf("image/webp"), packs = null)
        assertFalse(legacyLimits.supportsSticker(otterRef))
        assertEquals(
            STICKER_PACKS.map { it.packId to it.version },
            availableStickerPacksForCapabilities(AttachmentUploadCapabilities(maxBytes = 1000, stickers = legacyLimits))
                .map { it.packId to it.version },
        )

        val v2Limits =
            legacyLimits.copy(
                packs = listOf(
                    StickerPackCapabilityDto(packId = "raft.otters", versions = listOf(1)),
                    StickerPackCapabilityDto(packId = "raft.future", versions = listOf(2)),
                )
            )
        assertTrue(v2Limits.supportsSticker(otterRef))
        assertFalse(v2Limits.supportsSticker(StickerRef("raft.otters", 2, "thumbs-up")))
        assertEquals(
            listOf("raft.otters" to 1),
            availableStickerPacksForCapabilities(AttachmentUploadCapabilities(maxBytes = 1000, stickers = v2Limits))
                .map { it.packId to it.version },
        )

        val emptyLimits = legacyLimits.copy(packs = emptyList())
        assertTrue(
            availableStickerPacksForCapabilities(AttachmentUploadCapabilities(maxBytes = 1000, stickers = emptyLimits))
                .isEmpty()
        )
    }

    @Test
    fun overlayCaptionFollowsSharedPlacementContract() {
        assertEquals("收到", stickerOverlayCaptionOrNull("  收到  "))
        assertEquals("12345678", stickerOverlayCaptionOrNull("12345678"))
        assertNull(stickerOverlayCaptionOrNull(""))
        assertNull(stickerOverlayCaptionOrNull("[1 attachment]"))
        assertNull(stickerOverlayCaptionOrNull("123456789"))
        assertNull(stickerOverlayCaptionOrNull("@artin"))
        assertNull(stickerOverlayCaptionOrNull("#general"))
        assertNull(stickerOverlayCaptionOrNull("line1\nline2"))
        assertNull(stickerOverlayCaptionOrNull("**bold**"))
    }

    @Test
    fun previewTextFormatsLocalizedStickerWithUserWordsFirst() {
        val ref = StickerRef("raft.otters", 1, "thumbs-up")
        val row = buildThreadPendingSendMessage(
            "m1",
            RaftThreadPendingSendContext(
                channelId = "ch",
                body = "先别发",
                stickerRef = ref,
                attachments = listOf(build.raft.app.RaftPendingAttachmentItem("a1", "thumbs-up.webp", mimeType = "image/webp")),
            ),
            null,
        )
        assertEquals("先别发 · [贴纸] 👍 水獭点赞", row.stickerPreviewTextOrNull("zh-CN"))
        assertEquals("先别发 · [Sticker] 👍 Otter giving a thumbs-up", row.stickerPreviewTextOrNull("en"))
        val plainLegacy = row.copy(
            body = "[1 attachment]",
            attachments = row.attachments.map { it.copy(sticker = null) },
        )
        assertEquals("[贴纸]", plainLegacy.stickerPreviewTextOrNull("zh-CN"))
        val canonical = assertNotNull(resolveSticker(ref)).item
        val file = stickerCanonicalFile(canonical, ByteArray(16))
        assertEquals("thumbs-up.webp", file.fileName)
        assertEquals("image/webp", file.mimeType)
        assertEquals(16L, file.sizeBytes)
    }
}
