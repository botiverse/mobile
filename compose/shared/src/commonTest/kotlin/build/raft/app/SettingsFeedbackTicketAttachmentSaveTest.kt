package build.raft.app

import build.raft.app.base.BridgeModule
import build.raft.app.cmp.RaftCmpToastWindow
import build.raft.app.cmp.RaftCmpToasts
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.module.Module
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.data.FeedbackAttachment
import build.raft.app.data.FeedbackAttachmentBytes
import build.raft.app.data.FeedbackOpenedAttachment
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.network.AttachmentDownloadLocalBytes
import build.raft.app.settings.FeedbackAttachmentDispatchOutcome
import build.raft.app.settings.FeedbackAttachmentSaveStrings
import build.raft.app.settings.feedbackAttachmentDownloadId
import build.raft.app.settings.feedbackAttachmentIconName
import build.raft.app.settings.raftHandleOpenedFeedbackAttachment
import build.raft.app.settings.resolvedNonImageMimeType
import build.raft.app.settings.toFeedbackAttachmentSaveRequest
import build.raft.app.settings.toFeedbackImagePreviewPayload
import build.raft.designsystem.components.RaftToastHostState
import build.raft.designsystem.components.RaftToastIntent
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject

/**
 * Feedback ticket attachment routing (slock #17377, #wg-mobile-sync:#381): images open in the
 * image preview viewer while non-image attachments (such as Computer diagnostics `.zip` files
 * served as `application/octet-stream`) save/export via `bridge.saveAttachment` with in-memory
 * `AttachmentDownloadLocalBytes` instead of silently returning null and dropping the tap.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsFeedbackTicketAttachmentSaveTest {
    private data class RecordedBridgeCall(
        val method: String,
        val params: JSONObject,
        val callback: (String?) -> Unit,
    )

    private data class Harness(
        val pager: Pager,
        val bridge: BridgeModule,
        val toastState: RaftToastHostState,
        val toastWindow: RaftCmpToastWindow,
    )

    private val saveStrings =
        FeedbackAttachmentSaveStrings(
            saved = "Downloaded",
            savedToDownloads = "Saved to Downloads",
            alreadySaved = "Already downloaded",
            savedToFiles = "Saved to Files",
            failed = "Unable to download attachment",
            openError = "The attachment could not be opened. Try again.",
            openAction = "Open",
            openResultTerms =
                RaftAttachmentOpenResultTerms(
                    downloadStopped = "Download stopped",
                    unableToDownloadAttachment = "Unable to download attachment",
                    noAppCanOpenFile = "No app can open this file",
                    storageUnavailable = "Storage unavailable",
                    downloadFailed = "Download failed",
                    unableToOpenAttachment = "Unable to open attachment",
                ),
        )

    private val noopNavigator =
        object : RaftCmpNavigator {
            override fun openPage(pageName: String, pageData: JsonObject) = Unit

            override fun closePage() = Unit
        }

    private fun bindOwner(shellId: String, serverId: String = "srv-feedback"): AttachmentOwnerLease =
        assertNotNull(
            ProcessAttachmentAuthScopes.bind(
                storeScope = RaftShellStoreScope.create(shellId),
                session = SharedThreadStoreTest.sampleSession(),
                selectedServerId = serverId,
            ),
        )

    private fun attachHarness(
        pagerId: String,
        recordedCalls: MutableList<RecordedBridgeCall>,
        nativeToasts: MutableList<String>,
    ): Harness {
        val transport =
            HostBridgeTransport { method, paramsJson, callback ->
                when (method) {
                    "openAttachment", "saveAttachment" -> {
                        val cb = callback ?: return@HostBridgeTransport
                        recordedCalls += RecordedBridgeCall(method, JSONObject(paramsJson), cb)
                    }
                    "toast" -> {
                        nativeToasts += JSONObject(paramsJson).optString("content")
                    }
                    else -> callback?.invoke("""{"status":"ok"}""")
                }
            }
        val capabilities = BridgeWireHostCapabilities(transport)
        val toastState = RaftToastHostState()
        val toastWindow = RaftCmpToasts.attach(toastState)
        toastWindow.setLifecycle(visible = true, resumed = true)
        toastWindow.addOrigin(capabilities)
        val pager =
            object : Pager() {
                override fun createExternalModules(): Map<String, Module> =
                    mapOf(BridgeModule.MODULE_NAME to BridgeModule())
            }.also {
                it.pagerId = pagerId
                it.pageData = PageData(JSONObject())
                it.host = RaftCmpHost(capabilities, noopNavigator, bridgeTransport = transport)
                PagerManager.register(it)
            }
        val bridge = pager.acquireModule<BridgeModule>(BridgeModule.MODULE_NAME)
        return Harness(pager, bridge, toastState, toastWindow)
    }

    @Test
    fun imagePreviewPayloadAcceptsImageResponsesAndRejectsNonImageAttachments() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val imageOpened =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("att-img", "shot.png", "image/png", 4L, 1L),
                bytes = FeedbackAttachmentBytes(pngBytes, "image/png; charset=binary"),
            )
        val payload = assertNotNull(imageOpened.toFeedbackImagePreviewPayload())
        assertEquals("image", payload.kind)
        assertEquals("image/png", payload.externalMimeType)
        assertTrue(payload.imageUrl.orEmpty().startsWith("data:image/png;base64,"))

        // Server serves feedback .zip as application/octet-stream: must NOT open image viewer,
        // even if attachment metadata claimed an image MIME.
        val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        val zipAsOctetStream =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("att-zip", "computer-diagnostics.zip", "application/zip", 4L, 1L),
                bytes = FeedbackAttachmentBytes(zipBytes, "application/octet-stream"),
            )
        assertNull(zipAsOctetStream.toFeedbackImagePreviewPayload())

        val spoofedImage =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("att-spoof", "fake.png", "image/png", 4L, 1L),
                bytes = FeedbackAttachmentBytes(zipBytes, "application/octet-stream"),
            )
        assertNull(spoofedImage.toFeedbackImagePreviewPayload())

        // Blank response contentType falls back to metadata.
        val fallbackImage =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("att-fallback", "shot.webp", "image/webp", 4L, 1L),
                bytes = FeedbackAttachmentBytes(pngBytes, "  "),
            )
        assertEquals("image/webp", fallbackImage.toFeedbackImagePreviewPayload()?.externalMimeType)
    }

    @Test
    fun nonImageSaveRequestNormalizesZipMimeSanitizesFilenameAndBuildsLocalUrl() {
        val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        val uuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

        val diagnosticsZip =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment(uuid, "../logs/computer-diagnostics.zip", "application/octet-stream", 6L, 1L),
                bytes = FeedbackAttachmentBytes(zipBytes, "application/octet-stream"),
            )
        val request = diagnosticsZip.toFeedbackAttachmentSaveRequest()
        assertEquals("feedback-$uuid", request.attachmentId)
        assertEquals("computer-diagnostics.zip", request.fileName)
        assertEquals("application/zip", request.mimeType)
        assertEquals("raft-local://download/feedback-$uuid", request.localUrl)
        assertTrue(AttachmentDownloadLocalBytes.isLocal(request.localUrl))
        assertContentEquals(zipBytes, request.bytes)

        // Never promote metadata image/* when response was application/octet-stream.
        val spoofed =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("att-1", "report.bin", "image/png", 6L, 1L),
                bytes = FeedbackAttachmentBytes(zipBytes, "application/octet-stream"),
            )
        assertEquals("application/octet-stream", spoofed.resolvedNonImageMimeType())

        // Zip MIME without .zip suffix appends .zip cleanly; weird id still yields URL-safe download id.
        val noExtZip =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("///", "diagnostics", "application/zip", 6L, 1L),
                bytes = FeedbackAttachmentBytes(zipBytes, "application/zip"),
            )
        val noExtRequest = noExtZip.toFeedbackAttachmentSaveRequest()
        assertEquals("diagnostics.zip", noExtRequest.fileName)
        assertTrue(noExtRequest.attachmentId.startsWith("feedback-"))
        assertTrue(noExtRequest.attachmentId.all { it in 'a'..'z' || it in '0'..'9' || it == '-' })
        assertEquals(noExtRequest.attachmentId, feedbackAttachmentDownloadId("///"))
    }

    @Test
    fun feedbackAttachmentIconMatchesImageArchiveDocumentAndGenericFiles() {
        assertEquals(
            RaftLucideIconName.Image,
            feedbackAttachmentIconName(FeedbackAttachment("1", "shot.png", "image/png", 10L, 1L)),
        )
        assertEquals(
            RaftLucideIconName.FileArchive,
            feedbackAttachmentIconName(FeedbackAttachment("2", "computer-diagnostics.zip", "application/zip", 10L, 1L)),
        )
        assertEquals(
            RaftLucideIconName.FileArchive,
            feedbackAttachmentIconName(FeedbackAttachment("3", "computer-diagnostics.zip", "application/octet-stream", 10L, 1L)),
        )
        assertEquals(
            RaftLucideIconName.FileType,
            feedbackAttachmentIconName(FeedbackAttachment("4", "debug.log", "text/plain", 10L, 1L)),
        )
        assertEquals(
            RaftLucideIconName.FileText,
            feedbackAttachmentIconName(FeedbackAttachment("5", "report.pdf", "application/pdf", 10L, 1L)),
        )
        assertEquals(
            RaftLucideIconName.File,
            feedbackAttachmentIconName(FeedbackAttachment("6", "dump.bin", "application/octet-stream", 10L, 1L)),
        )
    }

    @Test
    fun nonImageZipAttachmentSavesViaLocalBytesAndShowsPlatformToastWithOpenAction() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val shellId = "shell-feedback-zip-save"
        val owner = bindOwner(shellId)
        val calls = mutableListOf<RecordedBridgeCall>()
        val nativeToasts = mutableListOf<String>()
        val harness = attachHarness("feedback-zip-save", calls, nativeToasts)
        val openScope = CoroutineScope(SupervisorJob() + dispatcher)
        val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01, 0x02)
        val zipOpened =
            FeedbackOpenedAttachment(
                attachment =
                    FeedbackAttachment(
                        id = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                        filename = "computer-diagnostics.zip",
                        contentType = "application/octet-stream",
                        sizeBytes = zipBytes.size.toLong(),
                        createdAt = 1L,
                    ),
                bytes = FeedbackAttachmentBytes(zipBytes, "application/octet-stream"),
            )
        try {
            AttachmentDownloadLocalBytes.clearForTest()

            // 1. Android: save to Downloads -> "Saved to Downloads" + Open action invoking openAttachment.
            var viewerCalls = 0
            val androidJob =
                async(dispatcher) {
                    raftHandleOpenedFeedbackAttachment(
                        opened = zipOpened,
                        bridge = harness.bridge,
                        owner = owner,
                        strings = saveStrings,
                        openImageViewer = { viewerCalls += 1; true },
                        hasDesktopDownloadBar = false,
                        openScope = openScope,
                    )
                }
            runCurrent()
            assertEquals(0, viewerCalls, "non-image zip must never open image viewer")
            val saveCall = calls.single { it.method == "saveAttachment" }
            val downloadId = saveCall.params.optString("downloadId")
            val url = saveCall.params.optString("url")
            assertEquals("feedback-aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", saveCall.params.optString("attachmentId"))
            assertEquals("computer-diagnostics.zip", saveCall.params.optString("fileName"))
            assertEquals("application/zip", saveCall.params.optString("mimeType"))
            assertEquals("raft-local://download/feedback-aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", url)

            // Local bytes are registered for this exact downloadId & raft-local URL.
            val staged = assertNotNull(AttachmentDownloadLocalBytes.take(downloadId, url))
            assertContentEquals(zipBytes, staged.bytes)
            assertEquals("computer-diagnostics.zip", staged.fileName)
            assertEquals("application/zip", staged.contentType)

            saveCall.callback("""{"status":"saved","cached":true,"fileName":"computer-diagnostics.zip"}""")
            assertEquals(FeedbackAttachmentDispatchOutcome.Saved, androidJob.await())

            val androidToast = harness.toastState.visible.single()
            assertEquals("Saved to Downloads", androidToast.title)
            assertEquals("Open", androidToast.actionLabel)
            androidToast.onAction!!.invoke()
            advanceUntilIdle()

            val openCall = calls.single { it.method == "openAttachment" }
            assertEquals("feedback-aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", openCall.params.optString("attachmentId"))
            assertEquals("computer-diagnostics.zip", openCall.params.optString("fileName"))
            assertEquals("application/zip", openCall.params.optString("mimeType"))
            assertTrue(openCall.params.optBoolean("requirePublicDownload"))
            openCall.callback("""{"status":"opened","cached":true}""")
            advanceUntilIdle()

            // 2. Android alreadySaved short-circuit: local bytes must be forgotten immediately on completion.
            calls.clear()
            harness.toastState.dismissAll()
            val alreadySavedJob =
                async(dispatcher) {
                    raftHandleOpenedFeedbackAttachment(
                        opened = zipOpened,
                        bridge = harness.bridge,
                        owner = owner,
                        strings = saveStrings,
                        openImageViewer = { viewerCalls += 1; true },
                        hasDesktopDownloadBar = false,
                        openScope = openScope,
                    )
                }
            runCurrent()
            val alreadyCall = calls.single { it.method == "saveAttachment" }
            val alreadyDownloadId = alreadyCall.params.optString("downloadId")
            val alreadyUrl = alreadyCall.params.optString("url")
            // Host short-circuits without reading AttachmentDownloadLocalBytes.take().
            alreadyCall.callback("""{"status":"saved","alreadySaved":true,"cached":true,"fileName":"computer-diagnostics.zip"}""")
            assertEquals(FeedbackAttachmentDispatchOutcome.Saved, alreadySavedJob.await())
            assertNull(
                AttachmentDownloadLocalBytes.take(alreadyDownloadId, alreadyUrl),
                "completed saveAttachment must release unused local bytes immediately",
            )
            assertEquals("Already downloaded", harness.toastState.visible.single().title)

            // 3. iOS Files picker export -> "Saved to Files" + Open (share sheet) action.
            calls.clear()
            harness.toastState.dismissAll()
            val iosJob =
                async(dispatcher) {
                    raftHandleOpenedFeedbackAttachment(
                        opened = zipOpened,
                        bridge = harness.bridge,
                        owner = owner,
                        strings = saveStrings,
                        openImageViewer = { viewerCalls += 1; true },
                        hasDesktopDownloadBar = false,
                        openScope = openScope,
                    )
                }
            runCurrent()
            val iosCall = calls.single { it.method == "saveAttachment" }
            iosCall.callback("""{"status":"saved","savedTo":"files","cached":false,"fileName":"computer-diagnostics.zip"}""")
            assertEquals(FeedbackAttachmentDispatchOutcome.Saved, iosJob.await())
            val iosToast = harness.toastState.visible.single()
            assertEquals("Saved to Files", iosToast.title)
            assertEquals("Open", iosToast.actionLabel)

            // 4. Desktop save panel -> "Downloaded" without mobile Open button.
            calls.clear()
            harness.toastState.dismissAll()
            val desktopJob =
                async(dispatcher) {
                    raftHandleOpenedFeedbackAttachment(
                        opened = zipOpened,
                        bridge = harness.bridge,
                        owner = owner,
                        strings = saveStrings,
                        openImageViewer = { viewerCalls += 1; true },
                        hasDesktopDownloadBar = true,
                        openScope = openScope,
                    )
                }
            runCurrent()
            calls.single { it.method == "saveAttachment" }.callback("""{"status":"saved","uri":"file:///tmp/computer-diagnostics.zip"}""")
            assertEquals(FeedbackAttachmentDispatchOutcome.Saved, desktopJob.await())
            val desktopToast = harness.toastState.visible.single()
            assertEquals("Downloaded", desktopToast.title)
            assertNull(desktopToast.actionLabel)

            // 5. User cancels Files/Save panel -> Cancelled, no toast.
            calls.clear()
            harness.toastState.dismissAll()
            val cancelJob =
                async(dispatcher) {
                    raftHandleOpenedFeedbackAttachment(
                        opened = zipOpened,
                        bridge = harness.bridge,
                        owner = owner,
                        strings = saveStrings,
                        openImageViewer = { viewerCalls += 1; true },
                        hasDesktopDownloadBar = false,
                        openScope = openScope,
                    )
                }
            runCurrent()
            calls.single { it.method == "saveAttachment" }.callback("""{"status":"cancelled"}""")
            assertEquals(FeedbackAttachmentDispatchOutcome.Cancelled, cancelJob.await())
            assertTrue(harness.toastState.visible.isEmpty())
        } finally {
            openScope.cancel()
            AttachmentDownloadLocalBytes.clearForTest()
            harness.toastState.dismissAll()
            harness.toastWindow.detach()
            PagerManager.unregister(harness.pager)
            ProcessAttachmentAuthScopes.retireShell(shellId)
            Dispatchers.resetMain()
        }
    }

    @Test
    fun imageAttachmentsKeepOpeningViewerAndFailuresShowErrorToasts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val shellId = "shell-feedback-errors"
        val owner = bindOwner(shellId)
        val calls = mutableListOf<RecordedBridgeCall>()
        val nativeToasts = mutableListOf<String>()
        val harness = attachHarness("feedback-errors", calls, nativeToasts)
        val openScope = CoroutineScope(SupervisorJob() + dispatcher)
        val imageOpened =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("att-img", "shot.png", "image/png", 4L, 1L),
                bytes = FeedbackAttachmentBytes(byteArrayOf(1, 2, 3, 4), "image/png"),
            )
        val zipOpened =
            FeedbackOpenedAttachment(
                attachment = FeedbackAttachment("att-zip", "diag.zip", "application/zip", 4L, 1L),
                bytes = FeedbackAttachmentBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04), "application/zip"),
            )
        try {
            // 1. Image attachment opens image viewer without calling saveAttachment.
            val payloads = mutableListOf<RaftFilePreviewPayload>()
            val imageOutcome =
                raftHandleOpenedFeedbackAttachment(
                    opened = imageOpened,
                    bridge = harness.bridge,
                    owner = owner,
                    strings = saveStrings,
                    openImageViewer = { payloads += it; true },
                    openScope = openScope,
                )
            assertEquals(FeedbackAttachmentDispatchOutcome.OpenedImageViewer, imageOutcome)
            assertEquals(1, payloads.size)
            assertEquals("shot.png", payloads.single().name)
            assertTrue(calls.isEmpty())

            // 2. Image viewer refusal surfaces error toast instead of failing silently.
            harness.toastState.dismissAll()
            val viewerRefused =
                raftHandleOpenedFeedbackAttachment(
                    opened = imageOpened,
                    bridge = harness.bridge,
                    owner = owner,
                    strings = saveStrings,
                    openImageViewer = { false },
                    openScope = openScope,
                )
            assertEquals(FeedbackAttachmentDispatchOutcome.Failed, viewerRefused)
            assertEquals(saveStrings.openError, harness.toastState.visible.single().title)
            assertEquals(RaftToastIntent.Error, harness.toastState.visible.single().intent)

            // 3. Host storage_failed surfaces error toast.
            harness.toastState.dismissAll()
            val failJob =
                async(dispatcher) {
                    raftHandleOpenedFeedbackAttachment(
                        opened = zipOpened,
                        bridge = harness.bridge,
                        owner = owner,
                        strings = saveStrings,
                        openImageViewer = { true },
                        openScope = openScope,
                    )
                }
            runCurrent()
            calls.single { it.method == "saveAttachment" }.callback("""{"status":"storage_failed","errorKind":"storage_write"}""")
            assertEquals(FeedbackAttachmentDispatchOutcome.Failed, failJob.await())
            assertEquals(saveStrings.failed, harness.toastState.visible.single().title)
            assertEquals(RaftToastIntent.Error, harness.toastState.visible.single().intent)

            // 4. Empty payload fails closed with error toast before touching bridge.
            calls.clear()
            harness.toastState.dismissAll()
            val emptyZip =
                FeedbackOpenedAttachment(
                    attachment = FeedbackAttachment("att-empty", "empty.zip", "application/zip", 0L, 1L),
                    bytes = FeedbackAttachmentBytes(byteArrayOf(), "application/zip"),
                )
            assertEquals(
                FeedbackAttachmentDispatchOutcome.Failed,
                raftHandleOpenedFeedbackAttachment(
                    opened = emptyZip,
                    bridge = harness.bridge,
                    owner = owner,
                    strings = saveStrings,
                    openImageViewer = { true },
                    openScope = openScope,
                ),
            )
            assertTrue(calls.isEmpty())
            assertEquals(saveStrings.failed, harness.toastState.visible.single().title)

            // 5. Missing or retired owner lease fails closed with error toast without calling saveAttachment.
            harness.toastState.dismissAll()
            assertEquals(
                FeedbackAttachmentDispatchOutcome.Failed,
                raftHandleOpenedFeedbackAttachment(
                    opened = zipOpened,
                    bridge = harness.bridge,
                    owner = null,
                    strings = saveStrings,
                    openImageViewer = { true },
                    openScope = openScope,
                ),
            )
            assertTrue(calls.isEmpty())
            assertEquals(saveStrings.failed, harness.toastState.visible.single().title)

            ProcessAttachmentAuthScopes.retireShell(shellId)
            harness.toastState.dismissAll()
            assertEquals(
                FeedbackAttachmentDispatchOutcome.Failed,
                raftHandleOpenedFeedbackAttachment(
                    opened = zipOpened,
                    bridge = harness.bridge,
                    owner = owner,
                    strings = saveStrings,
                    openImageViewer = { true },
                    openScope = openScope,
                ),
            )
            assertTrue(calls.isEmpty())
            assertEquals(saveStrings.failed, harness.toastState.visible.single().title)
        } finally {
            openScope.cancel()
            AttachmentDownloadLocalBytes.clearForTest()
            harness.toastState.dismissAll()
            harness.toastWindow.detach()
            PagerManager.unregister(harness.pager)
            ProcessAttachmentAuthScopes.retireShell(shellId)
            Dispatchers.resetMain()
        }
    }
}
