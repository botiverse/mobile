package build.raft.app.shared

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RaftTakePictureContractTest {
    @Test
    fun createIntentSetsClipDataAndReadWriteUriGrantFlags() {
        val context = RuntimeEnvironment.getApplication()
        val outputUri = Uri.parse("content://build.raft.app.fileprovider/camera_capture/photo.jpg")
        val intent = RaftTakePictureContract().createIntent(context, outputUri)

        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
        assertEquals(outputUri, intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT))
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        val clip = intent.clipData
        assertNotNull(clip)
        assertEquals(1, clip!!.itemCount)
        assertEquals(outputUri, clip.getItemAt(0).uri)
    }

    @Test
    fun sanitizeCameraCaptureDiagnosticMessageStripsPathsUrisAndCapsLength() {
        assertEquals("", sanitizeCameraCaptureDiagnosticMessage(null))
        assertEquals("", sanitizeCameraCaptureDiagnosticMessage("   "))

        val withUriAndPath =
            "SecurityException: cannot write content://build.raft.app.fileprovider/cache/camera-1.jpg\n" +
                "at /data/user/0/build.raft.app/cache/camera-1.jpg"
        val sanitized = sanitizeCameraCaptureDiagnosticMessage(withUriAndPath)
        assertFalse(sanitized.contains("content://"))
        assertFalse(sanitized.contains("/data/user/0"))
        assertTrue(sanitized.contains("<uri>"))
        assertTrue(sanitized.contains("<path>"))
        assertFalse(sanitized.contains("\n"))

        val longMessage = "x".repeat(300)
        assertEquals(160, sanitizeCameraCaptureDiagnosticMessage(longMessage).length)
    }

    @Test
    fun mainManifestDeclaresImageCaptureQuery() {
        val main = File("src/main/AndroidManifest.xml").readText()
        assertTrue(main.contains("""<action android:name="android.media.action.IMAGE_CAPTURE" />"""))
        // MODIFY_AUDIO_SETTINGS is back for the agent voice call's audio routing (#wg-mobile-sync:#480); the
        // camera permission LiveKit used to add stays stripped (RaftAndroidBackgroundConnectionControlsTest).
        assertTrue(main.contains("android.permission.MODIFY_AUDIO_SETTINGS"))
    }
}
