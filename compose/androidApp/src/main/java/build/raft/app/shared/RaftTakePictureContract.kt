package build.raft.app.shared

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts

/**
 * [ActivityResultContracts.TakePicture] hardened with explicit [ClipData] and URI read/write grant
 * flags on the `ACTION_IMAGE_CAPTURE` intent so strict Android 16 / OEM containers reliably
 * propagate `FileProvider` grants to the system camera app.
 */
internal class RaftTakePictureContract : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent =
        super.createIntent(context, input).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            clipData = ClipData.newRawUri("", input)
        }
}

private val CAMERA_DIAGNOSTIC_URI_REGEX = Regex("""(?:content|file|https?)://\S+""")
private val CAMERA_DIAGNOSTIC_PATH_REGEX = Regex("""/(?:[\w.@+-]+/)+[\w.@+-]*""")
private val CAMERA_DIAGNOSTIC_WHITESPACE_REGEX = Regex("""\s+""")

/**
 * Strips URIs and filesystem paths from an exception message and caps length at 160 chars so
 * camera launch failure diagnostics stay non-PII and bounded.
 */
internal fun sanitizeCameraCaptureDiagnosticMessage(rawMessage: String?): String {
    if (rawMessage.isNullOrBlank()) return ""
    return rawMessage
        .replace(CAMERA_DIAGNOSTIC_URI_REGEX, "<uri>")
        .replace(CAMERA_DIAGNOSTIC_PATH_REGEX, "<path>")
        .replace(CAMERA_DIAGNOSTIC_WHITESPACE_REGEX, " ")
        .trim()
        .take(160)
}
