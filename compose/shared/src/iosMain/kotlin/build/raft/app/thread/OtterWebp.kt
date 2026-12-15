package build.raft.app.thread

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

internal actual fun encodeOtterWebp(bitmap: ImageBitmap, quality: Int): ByteArray {
    val scaled = ImageBitmap(512, 512)
    androidx.compose.ui.graphics.Canvas(scaled).drawImageRect(
        bitmap, androidx.compose.ui.unit.IntOffset.Zero, androidx.compose.ui.unit.IntSize(bitmap.width, bitmap.height),
        androidx.compose.ui.unit.IntOffset.Zero, androidx.compose.ui.unit.IntSize(512, 512),
        androidx.compose.ui.graphics.Paint().apply { filterQuality = androidx.compose.ui.graphics.FilterQuality.High }
    )
    val image = Image.makeFromBitmap(scaled.asSkiaBitmap())
    try {
        return checkNotNull(image.encodeToData(EncodedImageFormat.WEBP, quality)).bytes
    } finally {
        image.close()
    }
}
