package build.raft.app.thread

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

@Suppress("DEPRECATION")
internal actual fun encodeOtterWebp(bitmap: ImageBitmap): ByteArray {
    val source = bitmap.asAndroidBitmap()
    val scaled = Bitmap.createScaledBitmap(source, 512, 512, true)
    val output = ByteArrayOutputStream()
    check(scaled.compress(Bitmap.CompressFormat.WEBP, 95, output))
    return output.toByteArray()
}
