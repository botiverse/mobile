package build.raft.app.markdown

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.ByteArrayOutputStream

internal actual fun ImageBitmap.raftEncodeToPngBytes(): ByteArray? =
    runCatching {
        val stream = ByteArrayOutputStream()
        if (asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream)) {
            stream.toByteArray().takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }.getOrNull()
