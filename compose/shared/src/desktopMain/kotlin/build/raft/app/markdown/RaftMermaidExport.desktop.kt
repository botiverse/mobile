package build.raft.app.markdown

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

internal actual fun ImageBitmap.raftEncodeToPngBytes(): ByteArray? =
    runCatching {
        val skiaImage = Image.makeFromBitmap(asSkiaBitmap())
        try {
            val encoded = skiaImage.encodeToData(EncodedImageFormat.PNG)
            if (encoded != null) {
                try {
                    encoded.bytes.takeIf { it.isNotEmpty() }
                } finally {
                    encoded.close()
                }
            } else {
                null
            }
        } finally {
            skiaImage.close()
        }
    }.getOrNull()
