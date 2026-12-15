package build.raft.app.thread

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RaftStickersTest {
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
