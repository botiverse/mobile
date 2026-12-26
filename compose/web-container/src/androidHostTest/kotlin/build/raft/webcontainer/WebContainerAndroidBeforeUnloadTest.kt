package build.raft.webcontainer

import android.app.Activity
import android.content.MutableContextWrapper
import android.os.Looper
import android.view.View
import android.webkit.JsResult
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
import org.robolectric.shadow.api.Shadow
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebContainerAndroidBeforeUnloadTest {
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
        allowScripts: Boolean = true,
        allowJsDialogs: Boolean = true,
        events: WebContainerEvents = WebContainerEvents(),
    ): WebContainerAndroidView {
        val activityController = Robolectric.buildActivity(Activity::class.java).create()
        val activity = activityController.get()
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig =
                    WebContainerConfig(
                        url = "https://vault.example.com/keys/new",
                        surfaceId = "in_app_browser",
                        allowScripts = allowScripts,
                        allowJsDialogs = allowJsDialogs,
                        navigationPolicy =
                            WebNavigationPolicy(
                                allowNavigation = true,
                                allowedSchemes = setOf("http", "https"),
                            ),
                    ),
                events = events,
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
            )
        createdHosts += host
        activity.setContentView(host)
        activityController.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(34))
        return host
    }

    private fun readJsResultBoolean(jsResult: JsResult): Boolean {
        val field = JsResult::class.java.getDeclaredField("mResult")
        field.isAccessible = true
        return field.getBoolean(jsResult)
    }

    @Test
    fun checkBeforeUnloadEvaluatesStandardScriptDecodesResultAndFailsOpenWhenScriptsOffOrStale() {
        val host = createAttachedHost(allowScripts = true)
        val controller = WebContainerController()
        host.bindController(controller)
        val webView = host.getChildAt(0) as WebView

        // 1) Page reports unsaved changes ("\"1\"") -> true.
        val dirtyResults = mutableListOf<Boolean>()
        assertTrue(controller.checkBeforeUnload(WebBeforeUnloadCheck { dirtyResults += it }))
        assertEquals(WEB_BEFORE_UNLOAD_CHECK_SCRIPT, shadowOf(webView).lastEvaluatedJavascript)
        val dirtyCallback = assertNotNull(shadowOf(webView).lastEvaluatedJavascriptCallback)
        dirtyCallback.onReceiveValue("\"1\"")
        assertEquals(listOf(true), dirtyResults)

        // 2) Clean page ("\"0\"") -> false.
        val cleanResults = mutableListOf<Boolean>()
        assertTrue(controller.checkBeforeUnload(WebBeforeUnloadCheck { cleanResults += it }))
        val cleanCallback = assertNotNull(shadowOf(webView).lastEvaluatedJavascriptCallback)
        cleanCallback.onReceiveValue("\"0\"")
        assertEquals(listOf(false), cleanResults)

        // 3) Stale callback after new loadGeneration starts fails open (false).
        val staleResults = mutableListOf<Boolean>()
        assertTrue(controller.checkBeforeUnload(WebBeforeUnloadCheck { staleResults += it }))
        val staleCallback = assertNotNull(shadowOf(webView).lastEvaluatedJavascriptCallback)
        shadowOf(webView).webViewClient.onPageStarted(webView, "https://vault.example.com/other", null)
        staleCallback.onReceiveValue("\"1\"")
        assertEquals(listOf(false), staleResults)

        // 4) Scripts disabled fails open immediately without invoking JS.
        val noScriptsHost = createAttachedHost(allowScripts = false)
        val noScriptsController = WebContainerController()
        noScriptsHost.bindController(noScriptsController)
        val noScriptsResults = mutableListOf<Boolean>()
        noScriptsController.checkBeforeUnload(WebBeforeUnloadCheck { noScriptsResults += it })
        assertEquals(listOf(false), noScriptsResults)
    }

    @Test
    fun onJsBeforeUnloadRoutesThroughJsDialogWhenPermittedAndFailsOpenWhenHiddenOrDisabled() {
        val requests = mutableListOf<WebJsDialogRequest>()
        val host =
            createAttachedHost(
                allowJsDialogs = true,
                events = WebContainerEvents(onJsDialog = { requests += it }),
            )
        val webView = host.getChildAt(0) as WebView
        val chromeClient = shadowOf(webView).webChromeClient

        // 1) Foreground & opted-in -> routed as BeforeUnload, ignoring page message.
        val stayResult = Shadow.newInstanceOf(JsResult::class.java)
        assertTrue(
            chromeClient.onJsBeforeUnload(
                webView,
                "https://vault.example.com/keys/new",
                "Page custom text",
                stayResult,
            ),
        )
        assertEquals(1, requests.size)
        assertEquals(WebJsDialogKind.BeforeUnload, requests[0].kind)
        assertEquals("", requests[0].message)
        requests[0].cancel()
        assertTrue(shadowOf(stayResult).wasCancelled())
        assertFalse(readJsResultBoolean(stayResult))

        val leaveResult = Shadow.newInstanceOf(JsResult::class.java)
        assertTrue(
            chromeClient.onJsBeforeUnload(
                webView,
                "https://vault.example.com/keys/new",
                null,
                leaveResult,
            ),
        )
        assertEquals(2, requests.size)
        requests[1].confirm()
        assertFalse(shadowOf(leaveResult).wasCancelled())
        assertTrue(readJsResultBoolean(leaveResult))

        // 2) Hidden window -> fails open via confirm() without prompting.
        host.dispatchWindowVisibilityChanged(View.GONE)
        val hiddenResult = Shadow.newInstanceOf(JsResult::class.java)
        assertTrue(
            chromeClient.onJsBeforeUnload(
                webView,
                "https://vault.example.com/keys/new",
                null,
                hiddenResult,
            ),
        )
        assertEquals(2, requests.size)
        assertFalse(shadowOf(hiddenResult).wasCancelled())
        assertTrue(readJsResultBoolean(hiddenResult))
    }
}
