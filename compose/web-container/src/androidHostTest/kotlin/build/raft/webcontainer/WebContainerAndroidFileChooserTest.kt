package build.raft.webcontainer

import android.app.Activity
import android.content.Intent
import android.content.MutableContextWrapper
import android.net.Uri
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import build.raft.webcontainer.jsb.JsbRegistry
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebContainerAndroidFileChooserTest {
    private val createdHosts = mutableListOf<WebContainerAndroidView>()

    @Before
    fun setUp() {
        WebContainerAndroidKeepAlive.clearAll()
    }

    @After
    fun tearDown() {
        for (host in createdHosts) {
            host.destroy()
        }
        createdHosts.clear()
        WebContainerAndroidKeepAlive.clearAll()
    }

    private fun createAttachedHost(
        fileChooser: WebContainerAndroidFileChooser? = null,
    ): Pair<WebContainerAndroidView, WebView> {
        val activityController = Robolectric.buildActivity(Activity::class.java).create()
        val activity = activityController.get()
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig =
                    WebContainerConfig(
                        url = "https://app.raft.build/artifacts/pt_test",
                        surfaceId = "artifact_viewer",
                        allowScripts = true,
                        navigationPolicy =
                            WebNavigationPolicy(
                                allowNavigation = true,
                                allowedSchemes = setOf("http", "https"),
                            ),
                    ),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                fileChooser = fileChooser,
            )
        createdHosts += host
        activity.setContentView(host)
        activityController.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(34))
        return host to (host.getChildAt(0) as WebView)
    }

    private fun fakeParams(
        mode: Int = WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE,
        acceptTypes: Array<String> = arrayOf("image/png", "image/jpeg"),
    ): WebChromeClient.FileChooserParams =
        object : WebChromeClient.FileChooserParams() {
            override fun getMode(): Int = mode
            override fun getAcceptTypes(): Array<String> = acceptTypes
            override fun isCaptureEnabled(): Boolean = false
            override fun getTitle(): CharSequence? = null
            override fun getFilenameHint(): String? = null
            override fun createIntent(): Intent = Intent(Intent.ACTION_GET_CONTENT)
        }

    @Test
    fun onShowFileChooserReturnsTrueAndSettlesOnceOnEveryCancelOrErrorPath() {
        val (host, webView) = createAttachedHost(fileChooser = null)
        val chromeClient = shadowOf(webView).webChromeClient

        // Null callback has nothing to settle -> returns false.
        assertFalse(chromeClient.onShowFileChooser(webView, null, fakeParams()))

        // Missing fileChooser -> cancels callback strictly once and returns true (Chromium contract).
        val missingChooserResults = mutableListOf<Array<Uri>?>()
        assertTrue(chromeClient.onShowFileChooser(webView, ValueCallback { missingChooserResults += it }, fakeParams()))
        assertEquals(1, missingChooserResults.size)
        assertNull(missingChooserResults[0])

        // Null params -> cancels callback strictly once and returns true.
        val nullParamsResults = mutableListOf<Array<Uri>?>()
        assertTrue(chromeClient.onShowFileChooser(webView, ValueCallback { nullParamsResults += it }, null))
        assertEquals(1, nullParamsResults.size)
        assertNull(nullParamsResults[0])

        // Chooser returns false -> cancels callback strictly once and returns true.
        host.fileChooser = WebContainerAndroidFileChooser { _, _, _ -> false }
        val returnedFalseResults = mutableListOf<Array<Uri>?>()
        assertTrue(chromeClient.onShowFileChooser(webView, ValueCallback { returnedFalseResults += it }, fakeParams()))
        assertEquals(1, returnedFalseResults.size)
        assertNull(returnedFalseResults[0])

        // Chooser cancels and returns false anyway -> single-shot guard still settles strictly once and returns true.
        host.fileChooser =
            WebContainerAndroidFileChooser { _, _, callback ->
                callback.onReceiveValue(null)
                false
            }
        val cancelAndFalseResults = mutableListOf<Array<Uri>?>()
        assertTrue(chromeClient.onShowFileChooser(webView, ValueCallback { cancelAndFalseResults += it }, fakeParams()))
        assertEquals(1, cancelAndFalseResults.size)
        assertNull(cancelAndFalseResults[0])

        // Chooser throws -> cancels callback strictly once and returns true.
        host.fileChooser = WebContainerAndroidFileChooser { _, _, _ -> error("boom") }
        val throwingResults = mutableListOf<Array<Uri>?>()
        assertTrue(chromeClient.onShowFileChooser(webView, ValueCallback { throwingResults += it }, fakeParams()))
        assertEquals(1, throwingResults.size)
        assertNull(throwingResults[0])

        // Destroyed host -> cancels callback strictly once and returns true.
        host.destroy()
        val destroyedResults = mutableListOf<Array<Uri>?>()
        assertTrue(chromeClient.onShowFileChooser(webView, ValueCallback { destroyedResults += it }, fakeParams()))
        assertEquals(1, destroyedResults.size)
        assertNull(destroyedResults[0])
    }

    @Test
    fun onShowFileChooserDeliversPickedUrisStrictlyOnceAndReturnsTrue() {
        var capturedCallback: ValueCallback<Array<Uri>>? = null
        val (_, webView) =
            createAttachedHost(
                fileChooser =
                    WebContainerAndroidFileChooser { _, _, callback ->
                        capturedCallback = callback
                        true
                    },
            )
        val chromeClient = shadowOf(webView).webChromeClient
        val delivered = mutableListOf<Array<Uri>?>()
        assertTrue(chromeClient.onShowFileChooser(webView, ValueCallback { delivered += it }, fakeParams()))
        assertTrue(delivered.isEmpty())

        val first = Uri.parse("content://media/picker/0/media/1")
        val second = Uri.parse("content://media/picker/0/media/2")
        capturedCallback?.onReceiveValue(arrayOf(first, second))
        capturedCallback?.onReceiveValue(null)

        assertEquals(1, delivered.size)
        assertContentEquals(arrayOf(first, second), delivered[0])
    }
}
