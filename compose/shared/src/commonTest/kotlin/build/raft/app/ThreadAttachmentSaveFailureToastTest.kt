package build.raft.app

import build.raft.app.base.BridgeModule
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
import build.raft.app.thread.ThreadAttachmentOpenResult
import build.raft.app.thread.ThreadAttachmentSaveToast
import build.raft.app.thread.ThreadLocalizedFeedbackPlaceholder
import build.raft.app.thread.raftAttachmentDownloadFailedMessage
import build.raft.app.thread.raftThreadAttachmentSaveToast
import build.raft.designsystem.components.RaftToastHostState
import build.raft.designsystem.components.RaftToastIntent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

class ThreadAttachmentSaveFailureToastTest {
    private val template = "Couldn't download $ThreadLocalizedFeedbackPlaceholder"
    private val previewTemplate = "Couldn't download $RaftSavedToFolderPlaceholder"

    @Test
    fun namedDownloadFailedMessageSubstitutesTrimmedFileNameOrFallsBack() {
        assertEquals(
            "Couldn't download quarterly-report.pdf",
            raftAttachmentDownloadFailedMessage(
                template = template,
                placeholder = ThreadLocalizedFeedbackPlaceholder,
                fileName = "  quarterly-report.pdf  ",
                fallback = "Download failed",
            ),
        )
        assertEquals(
            "Download failed",
            raftAttachmentDownloadFailedMessage(
                template = template,
                placeholder = ThreadLocalizedFeedbackPlaceholder,
                fileName = "   ",
                fallback = "Download failed",
            ),
        )
        assertEquals(
            "Unable to download attachment",
            raftAttachmentDownloadFailedMessage(
                template = "",
                placeholder = ThreadLocalizedFeedbackPlaceholder,
                fileName = "quarterly-report.pdf",
                fallback = "Unable to download attachment",
            ),
        )
    }

    @Test
    fun threadAttachmentSaveToastFormatsNamedRetryableFailureAndRespectsDesktopBarAndCancel() {
        // Mobile failure with filename: named retryable error toast.
        val mobileFailure =
            raftThreadAttachmentSaveToast(
                result = ThreadAttachmentOpenResult(status = "download_failed", handledByDownloadCenter = true),
                hasDesktopDownloadBar = false,
                savedMessage = "Saved to Downloads",
                fallbackSavedMessage = "Downloaded",
                downloadFailedMessage = "Download failed",
                storageUnavailableMessage = "Storage unavailable",
                unableToDownloadMessage = "Unable to download attachment",
                fileName = "quarterly-report.pdf",
                namedDownloadFailedTemplate = template,
            )
        assertEquals(
            ThreadAttachmentSaveToast.Error(
                message = "Couldn't download quarterly-report.pdf",
                traceId = null,
                retryable = true,
            ),
            mobileFailure,
        )

        // Mobile URL-fetch failure (before download center) with blank name falls back cleanly.
        val blankNameFailure =
            raftThreadAttachmentSaveToast(
                result = ThreadAttachmentOpenResult(status = "failed", traceId = "trace-123", handledByDownloadCenter = false),
                hasDesktopDownloadBar = false,
                savedMessage = "Saved to Downloads",
                fallbackSavedMessage = "Downloaded",
                downloadFailedMessage = "Download failed",
                storageUnavailableMessage = "Storage unavailable",
                unableToDownloadMessage = "Unable to download attachment",
                fileName = "",
                namedDownloadFailedTemplate = template,
            )
        assertEquals(
            ThreadAttachmentSaveToast.Error(
                message = "Unable to download attachment",
                traceId = "trace-123",
                retryable = true,
            ),
            blankNameFailure,
        )

        // Cancelled download stays completely silent.
        assertNull(
            raftThreadAttachmentSaveToast(
                result = ThreadAttachmentOpenResult(status = "cancelled", handledByDownloadCenter = true),
                hasDesktopDownloadBar = false,
                savedMessage = "Saved to Downloads",
                fallbackSavedMessage = "Downloaded",
                downloadFailedMessage = "Download failed",
                storageUnavailableMessage = "Storage unavailable",
                unableToDownloadMessage = "Unable to download attachment",
                fileName = "quarterly-report.pdf",
                namedDownloadFailedTemplate = template,
            ),
        )

        // Storage unavailable stays a non-retryable Info toast.
        assertEquals(
            ThreadAttachmentSaveToast.Info("Storage unavailable"),
            raftThreadAttachmentSaveToast(
                result = ThreadAttachmentOpenResult(status = "storage_failed", handledByDownloadCenter = true),
                hasDesktopDownloadBar = false,
                savedMessage = "Saved to Downloads",
                fallbackSavedMessage = "Downloaded",
                downloadFailedMessage = "Download failed",
                storageUnavailableMessage = "Storage unavailable",
                unableToDownloadMessage = "Unable to download attachment",
                fileName = "quarterly-report.pdf",
                namedDownloadFailedTemplate = template,
            ),
        )

        // Desktop: centre-handled save failure is suppressed because RaftDesktopDownloadBar already reports it.
        assertNull(
            raftThreadAttachmentSaveToast(
                result = ThreadAttachmentOpenResult(status = "download_failed", handledByDownloadCenter = true),
                hasDesktopDownloadBar = true,
                savedMessage = "Saved to Downloads",
                fallbackSavedMessage = "Downloaded",
                downloadFailedMessage = "Download failed",
                storageUnavailableMessage = "Storage unavailable",
                unableToDownloadMessage = "Unable to download attachment",
                fileName = "quarterly-report.pdf",
                namedDownloadFailedTemplate = template,
            ),
        )

        // Desktop: pre-centre URL fetch failure still shows the named retryable error toast (slock#18479).
        val desktopPreCenterFailure =
            raftThreadAttachmentSaveToast(
                result = ThreadAttachmentOpenResult(status = "failed", handledByDownloadCenter = false),
                hasDesktopDownloadBar = true,
                savedMessage = "Saved to Downloads",
                fallbackSavedMessage = "Downloaded",
                downloadFailedMessage = "Download failed",
                storageUnavailableMessage = "Storage unavailable",
                unableToDownloadMessage = "Unable to download attachment",
                fileName = "quarterly-report.pdf",
                namedDownloadFailedTemplate = template,
            )
        assertEquals(
            ThreadAttachmentSaveToast.Error(
                message = "Couldn't download quarterly-report.pdf",
                traceId = null,
                retryable = true,
            ),
            desktopPreCenterFailure,
        )
    }

    @Test
    fun filePreviewSaveFailureOutcomeMatchesNamedRetryAndDesktopSuppressionContract() {
        val mobileDownloadFailure =
            raftFilePreviewSaveFailureOutcome(
                failure = RaftAttachmentSaveFailure.DownloadFailed,
                fileName = "spec.pdf",
                namedDownloadFailedTemplate = previewTemplate,
                fallbackMessage = "Download failed",
                traceId = null,
                handledByDownloadCenter = true,
                hasDesktopDownloadBar = false,
            )
        assertEquals("Couldn't download spec.pdf", mobileDownloadFailure.errorMessage)
        assertTrue(mobileDownloadFailure.retryable)
        assertFalse(mobileDownloadFailure.suppressToast)

        val desktopCenterFailure =
            raftFilePreviewSaveFailureOutcome(
                failure = RaftAttachmentSaveFailure.DownloadFailed,
                fileName = "spec.pdf",
                namedDownloadFailedTemplate = previewTemplate,
                fallbackMessage = "Download failed",
                traceId = null,
                handledByDownloadCenter = true,
                hasDesktopDownloadBar = true,
            )
        assertTrue(desktopCenterFailure.suppressToast)

        val desktopUrlFailure =
            raftFilePreviewSaveFailureOutcome(
                failure = RaftAttachmentSaveFailure.UnableToDownload,
                fileName = "spec.pdf",
                namedDownloadFailedTemplate = previewTemplate,
                fallbackMessage = "Unable to download attachment",
                traceId = null,
                handledByDownloadCenter = false,
                hasDesktopDownloadBar = true,
            )
        assertEquals("Couldn't download spec.pdf", desktopUrlFailure.errorMessage)
        assertTrue(desktopUrlFailure.retryable)
        assertFalse(desktopUrlFailure.suppressToast)

        val photosFailure =
            raftFilePreviewSaveFailureOutcome(
                failure = RaftAttachmentSaveFailure.PhotosSaveFailed,
                fileName = "photo.jpg",
                namedDownloadFailedTemplate = previewTemplate,
                fallbackMessage = "Could not save to Photos",
                traceId = null,
                handledByDownloadCenter = false,
                hasDesktopDownloadBar = false,
            )
        assertEquals("Could not save to Photos", photosFailure.errorMessage)
        assertFalse(photosFailure.retryable)
        assertFalse(photosFailure.suppressToast)
    }

    @Test
    fun errorToastWithRetryPostsNamedErrorToastAndInvokesRetryAction() {
        val transport = HostBridgeTransport { _, _, cb -> cb?.invoke("""{"status":"ok"}""") }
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
                it.pagerId = "attachment-download-retry-toast-test"
                it.pageData = PageData(JSONObject())
                it.host =
                    RaftCmpHost(
                        capabilities,
                        object : RaftCmpNavigator {
                            override fun openPage(pageName: String, pageData: JsonObject) = Unit
                            override fun closePage() = Unit
                        },
                        bridgeTransport = transport,
                    )
                PagerManager.register(it)
            }
        try {
            val bridge = pager.acquireModule<BridgeModule>(BridgeModule.MODULE_NAME)
            var retries = 0
            bridge.errorToastWithRetry(
                content = "Couldn't download quarterly-report.pdf",
                retryLabel = "Try again",
                onRetry = { retries += 1 },
                traceId = null,
            )

            val toast = toastState.visible.single()
            assertEquals("Couldn't download quarterly-report.pdf", toast.title)
            assertEquals(RaftToastIntent.Error, toast.intent)
            assertEquals("Try again", toast.actionLabel)
            assertNotNull(toast.onAction).invoke()
            assertEquals(1, retries)

            // When the server returned a valid trace ID, errorToastWithRetry follows the trace-ID Copy rule.
            toastState.dismiss(toast.id)
            val traceId = "a1b2c3d4e5f678901234567890abcdef"
            bridge.errorToastWithRetry(
                content = "Couldn't download quarterly-report.pdf",
                retryLabel = "Try again",
                onRetry = { retries += 1 },
                traceId = traceId,
                strings = { RaftTraceIdToastStrings({ short -> "Trace ID $short" }, "Copy", "Copied") },
            )
            val traceToast = toastState.visible.single()
            assertEquals("Couldn't download quarterly-report.pdf", traceToast.title)
            assertEquals(RaftToastIntent.Error, traceToast.intent)
            assertEquals("Copy", traceToast.actionLabel)
            assertEquals(1, retries)
        } finally {
            PagerManager.unregister(pager)
            toastWindow.detach()
        }
    }
}
