package build.raft.webcontainer

import android.app.Activity
import android.content.Intent
import android.content.MutableContextWrapper
import android.os.Looper
import android.os.SystemClock
import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.resilience.WebContainerWatchdogPolicy
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.Executor
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebContainerAndroidShareTest {
    private val createdHosts = mutableListOf<WebContainerAndroidView>()
    private val directExecutor = Executor { runnable -> runnable.run() }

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

    private fun createHost(
        shareConfig: WebContainerAndroidShareConfig = WebContainerAndroidShareConfig(),
        onDownloadRequested: ((WebDownloadResult) -> Unit)? = null,
        allowScripts: Boolean = true,
        shareExecutor: Executor = directExecutor,
    ): Pair<Activity, WebContainerAndroidView> {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val config =
            WebContainerConfig(
                url = "https://app.raft.build/recap/2026",
                allowScripts = allowScripts,
                navigationPolicy =
                    WebNavigationPolicy(
                        allowNavigation = true,
                        allowedSchemes = setOf("http", "https"),
                        lockedMainFrameOrigin = parseWebContainerOrigin("https://app.raft.build"),
                    ),
            )
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events = WebContainerEvents(onDownloadRequested = onDownloadRequested),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                fileChooser = null,
                shareConfig = shareConfig,
                watchdogPolicy = WebContainerWatchdogPolicy(),
                nowMs = SystemClock::uptimeMillis,
                shareExecutor = shareExecutor,
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return activity to host
    }

    private fun shareStart(id: String, name: String, mimeType: String, size: Long): String =
        buildJsonObject {
            put("k", "share-start")
            put("title", "")
            put("text", "")
            put("url", "")
            put(
                "files",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("name", name)
                            put("type", mimeType)
                            put("size", size)
                        },
                    )
                },
            )
            put("s", id)
        }.toString()

    private fun shareChunk(id: String, bytes: ByteArray, index: Int = 0): String =
        buildJsonObject {
            put("k", "share-chunk")
            put("f", 0)
            put("i", index)
            put("d", Base64.encode(bytes))
            put("s", id)
        }.toString()

    private fun shareEnd(id: String): String =
        buildJsonObject {
            put("k", "share-end")
            put("s", id)
        }.toString()

    @Test
    fun originLockedPageWithoutDownloadHandlerStagesAndPresentsSharedJpeg() {
        val presented = mutableListOf<Pair<WebContainerShareRequest, File?>>()
        val shareConfig =
            WebContainerAndroidShareConfig(
                stagingDirName = "app-share-files",
                presenter = WebContainerAndroidSharePresenter { _, req, folder -> presented += req to folder },
            )
        val (activity, host) = createHost(shareConfig = shareConfig, onDownloadRequested = null)
        val session =
            WebContainerAndroidShareSession(
                defaultShareRoot = File(activity.cacheDir, shareConfig.stagingDirName),
            )
        host.attachTestShareSession(session)

        val payload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8, 7, 6)
        host.dispatchDownloadPortMessage(
            session = session,
            expectedOriginRule = "https://app.raft.build",
            sourceOrigin = "https://app.raft.build",
            isMainFrame = true,
            raw = shareStart("s1_1", "raft-2026-recap.jpg", "image/jpeg", payload.size.toLong()),
        )
        host.dispatchDownloadPortMessage(
            session = session,
            expectedOriginRule = "https://app.raft.build",
            sourceOrigin = "https://app.raft.build",
            isMainFrame = true,
            raw = shareChunk("s1_1", payload),
        )
        host.dispatchDownloadPortMessage(
            session = session,
            expectedOriginRule = "https://app.raft.build",
            sourceOrigin = "https://app.raft.build",
            isMainFrame = true,
            raw = shareEnd("s1_1"),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, presented.size)
        val (request, folder) = presented.single()
        assertEquals("s1_1", request.id)
        assertEquals(1, request.files.size)
        assertEquals("raft-2026-recap.jpg", request.files.single().name)
        assertEquals("image/jpeg", request.files.single().mimeType)
        val stagedFile = File(assertNotNull(folder), "raft-2026-recap.jpg")
        assertTrue(stagedFile.isFile)
        assertEquals(File(activity.cacheDir, "app-share-files"), folder.parentFile)
        assertContentEquals(payload, stagedFile.readBytes())
    }

    @Test
    fun rejectsSubframeAndCrossOriginShareMessages() {
        val presented = mutableListOf<WebContainerShareRequest>()
        val shareConfig =
            WebContainerAndroidShareConfig(
                presenter = WebContainerAndroidSharePresenter { _, req, _ -> presented += req },
            )
        val (activity, host) = createHost(shareConfig = shareConfig)
        val session = WebContainerAndroidShareSession(defaultShareRoot = File(activity.cacheDir, "web-share-files"))
        host.attachTestShareSession(session)

        val textStart =
            buildJsonObject {
                put("k", "share-start")
                put("title", "Note")
                put("text", "Hello")
                put("url", "")
                put("files", buildJsonArray {})
                put("s", "s_bad")
            }.toString()

        host.dispatchDownloadPortMessage(session, "https://app.raft.build", "https://app.raft.build", isMainFrame = false, raw = textStart)
        host.dispatchDownloadPortMessage(session, "https://app.raft.build", "https://evil.example", isMainFrame = true, raw = textStart)
        host.dispatchDownloadPortMessage(session, "https://app.raft.build", "https://app.raft.build", isMainFrame = true, raw = shareEnd("s_bad"))
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(presented.isEmpty())
        assertFalse(session.hasPending())
    }

    @Test
    fun detachForKeepAliveAbortsInFlightShareButAllowsReuseAfterReattach() {
        val presented = mutableListOf<WebContainerShareRequest>()
        val shareConfig =
            WebContainerAndroidShareConfig(
                stagingDirName = "app-share-files",
                presenter = WebContainerAndroidSharePresenter { _, req, _ -> presented += req },
            )
        val (activity, host) = createHost(shareConfig = shareConfig)
        val shareRoot = File(activity.cacheDir, shareConfig.stagingDirName)
        val session = WebContainerAndroidShareSession(defaultShareRoot = shareRoot)
        host.attachTestShareSession(session)

        // Start a share, send partial bytes, then park for keep-alive before share-end.
        host.dispatchDownloadPortMessage(
            session,
            "https://app.raft.build",
            "https://app.raft.build",
            isMainFrame = true,
            raw = shareStart("s_inflight", "partial.jpg", "image/jpeg", 8L),
        )
        host.dispatchDownloadPortMessage(
            session,
            "https://app.raft.build",
            "https://app.raft.build",
            isMainFrame = true,
            raw = shareChunk("s_inflight", byteArrayOf(1, 2, 3, 4)),
        )
        assertTrue(session.hasPending())

        host.detachForKeepAlive()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(session.hasPending())
        assertTrue(shareRoot.listFiles().orEmpty().isEmpty())

        // Re-attach from keep-alive and share again on the reused document.
        host.attachFromKeepAlive(
            hostContext = activity,
            nextEvents = WebContainerEvents(),
            nextRegistry = JsbRegistry.Empty,
            nextInterceptor = null,
            nextTelemetry = null,
            nextFileChooser = null,
            nextShareConfig = shareConfig,
        )
        val payload = byteArrayOf(5, 6, 7, 8)
        host.dispatchDownloadPortMessage(
            session,
            "https://app.raft.build",
            "https://app.raft.build",
            isMainFrame = true,
            raw = shareStart("s_after", "reused.jpg", "image/jpeg", payload.size.toLong()),
        )
        host.dispatchDownloadPortMessage(
            session,
            "https://app.raft.build",
            "https://app.raft.build",
            isMainFrame = true,
            raw = shareChunk("s_after", payload),
        )
        host.dispatchDownloadPortMessage(
            session,
            "https://app.raft.build",
            "https://app.raft.build",
            isMainFrame = true,
            raw = shareEnd("s_after"),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("s_after"), presented.map { it.id })
    }

    @Test
    fun textOnlyShareStartsChooserIntentOnUnwrappedActivity() {
        val (activity, _) = createHost()
        val request =
            WebContainerShareRequest(
                id = "s_text",
                title = "2026 Recap",
                text = "Check this out",
                url = "https://app.raft.build/recap/2026",
                files = emptyList(),
            )
        val result =
            presentAndroidWebContainerShare(
                context = MutableContextWrapper(activity),
                request = request,
                folder = null,
                shareConfig = WebContainerAndroidShareConfig(),
            )
        assertTrue(result.isSuccess)
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        assertEquals(0, started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        @Suppress("DEPRECATION")
        val target = started.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(target)
        assertEquals(Intent.ACTION_SEND, target.action)
        assertEquals("text/plain", target.type)
        assertEquals("Check this out\nhttps://app.raft.build/recap/2026", target.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("2026 Recap", target.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    @Test
    fun queuedShareStartBeforeDetachForKeepAliveIsAbortedWithoutLeakingFiles() {
        val fifoQueue = ArrayDeque<Runnable>()
        val shareConfig = WebContainerAndroidShareConfig(stagingDirName = "app-share-files")
        val (activity, host) =
            createHost(
                shareConfig = shareConfig,
                shareExecutor = Executor { runnable -> fifoQueue.addLast(runnable) },
            )
        val shareRoot = File(activity.cacheDir, shareConfig.stagingDirName)
        val defaultRoot = File(activity.cacheDir, DEFAULT_WEB_CONTAINER_SHARE_STAGING_DIR_NAME)
        val session = WebContainerAndroidShareSession(defaultShareRoot = shareRoot)
        host.attachTestShareSession(session)

        // Queue share-start on the IO executor without running it yet, then immediately park.
        host.dispatchDownloadPortMessage(
            session = session,
            expectedOriginRule = "https://app.raft.build",
            sourceOrigin = "https://app.raft.build",
            isMainFrame = true,
            raw = shareStart("s_raced", "recap.jpg", "image/jpeg", 16L),
        )
        assertFalse(session.hasPending())
        host.detachForKeepAlive()

        // Drain FIFO queue: share-start runs first, then abortPending("parked") cleans it up cleanly.
        while (fifoQueue.isNotEmpty()) {
            fifoQueue.removeFirst().run()
        }
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(session.hasPending())
        assertTrue(shareRoot.listFiles().orEmpty().isEmpty())
        assertFalse(defaultRoot.exists())
    }
}
