package build.raft.app

import build.raft.app.base.BridgeAttachmentDownloadProgress
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadAttachmentOpenRoute
import build.raft.app.thread.requestedPreviewKind
import build.raft.app.thread.threadAttachmentOpenRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * In-app PDF preview: which attachments open the PDF viewer (web `attachmentPreview.ts` parity:
 * a `.pdf` name or `application/pdf`), and the page's download -> ready -> error states.
 */
class RaftFilePreviewPdfTest {
    @Test
    fun pdfIsRecognisedByMimeTypeOrByExtension() {
        val pdf =
            listOf(
                "report.pdf" to "application/pdf",
                "scan" to "application/pdf", // no extension: the type alone
                "scan.bin" to "Application/PDF; charset=binary", // type with parameters, any case
                "Quarterly.PDF" to "", // extension alone, any case
                "notes.pdf" to "application/octet-stream", // generic type, PDF name
                "export.pdf?download=1" to "", // URL-ish name
            )
        val notPdf =
            listOf(
                "report.pdf.zip" to "application/zip",
                "pdf" to "text/plain",
                "readme.md" to "text/markdown",
                "spec.pdfx" to "",
            )
        pdf.forEach { (name, mime) -> assertTrue(raftFilePreviewIsPdfAttachment(name, mime), "$name ($mime)") }
        notPdf.forEach { (name, mime) -> assertFalse(raftFilePreviewIsPdfAttachment(name, mime), "$name ($mime)") }
    }

    @Test
    fun pdfAttachmentsOpenThePdfPreviewFromTheCardAndTheFilesPanel() {
        // The message card and the channel files panel both route through threadAttachmentOpenRoute.
        listOf("spec.pdf" to "application/pdf", "spec.pdf" to "", "spec" to "application/pdf").forEach { (name, mime) ->
            val attachment = RaftThreadAttachmentItem(id = "att-pdf", name = name, mimeType = mime)
            val route = attachment.threadAttachmentOpenRoute()
            assertEquals(RaftThreadAttachmentOpenRoute.Preview(RaftFilePreviewPdfKind), route, "$name ($mime)")

            val payload = attachment.toThreadAttachmentLazyPreviewPayload(kind = route.requestedPreviewKind)
            val launch = raftFilePreviewLaunchDescriptor(sessionId = "s-pdf", payload = payload)
            assertEquals("loading", payload.kind)
            assertEquals(RaftFilePreviewPdfKind, payload.requestedKind)
            assertEquals(RaftFilePreviewRouteThreadAttachment, launch.routeKind)
            assertEquals("att-pdf", launch.attachmentId)
            assertEquals(RaftFilePreviewPdfKind, launch.previewKind)
        }
    }

    @Test
    fun downloadThenReadyShowsTheCachedCopy() {
        val progress = BridgeAttachmentDownloadProgress(percent = 40, downloadedBytes = 400L, totalBytes = 1000L)
        val downloading = raftFilePreviewPdfDownloadStarted()
        assertEquals(RaftFilePreviewPdfState.Downloading(), downloading)

        val moving = downloading.onPdfDownloadProgress(progress)
        assertEquals(40, (moving as RaftFilePreviewPdfState.Downloading).progress?.percent)

        val ready = moving.onPdfPrepared(status = "ready", path = " /cache/att/spec.pdf ")
        assertEquals(RaftFilePreviewPdfState.Ready("/cache/att/spec.pdf"), ready)
        // A late progress sample or a second answer does not move a shown document.
        assertEquals(ready, ready.onPdfDownloadProgress(progress))
        assertEquals(ready, ready.onPdfPrepared(status = "download_failed", path = null))
    }

    @Test
    fun aPasswordOrADamagedFileFailsTheShownDocumentWithoutRetry() {
        val ready = RaftFilePreviewPdfState.Ready("/cache/att/spec.pdf", reloaded = true)
        listOf(
            RaftPdfDocumentError.PasswordProtected to RaftFilePreviewPdfFailure.PasswordProtected,
            RaftPdfDocumentError.Corrupt to RaftFilePreviewPdfFailure.Corrupt,
        ).forEach { (error, failure) ->
            val failed = ready.onPdfRenderError(error)
            assertEquals(RaftFilePreviewPdfState.Failed(failure), failed, "$error")
            assertFalse(failed.canRetry, "$error: retrying the same file cannot help; open it elsewhere")
        }
        // A render error only applies to a shown document.
        assertIs<RaftFilePreviewPdfState.Downloading>(
            RaftFilePreviewPdfState.Downloading().onPdfRenderError(RaftPdfDocumentError.Corrupt)
        )
    }

    @Test
    fun shareIsOfferedOnceThePdfIsOnTheDevice() {
        val ready = RaftFilePreviewPdfState.Ready("/cache/att/spec.pdf")
        val idle = RaftFilePreviewPdfState.Idle
        val downloading = RaftFilePreviewPdfState.Downloading()
        // (canOpenWith, public download state, preview state) -> Share shown.
        listOf(
            Triple(true, RaftFilePreviewDownloadUiState.NotDownloaded, ready) to true, // the cached copy on screen
            Triple(true, RaftFilePreviewDownloadUiState.Downloaded, downloading) to true, // saved to Downloads
            Triple(true, RaftFilePreviewDownloadUiState.Downloaded, idle) to true, // saved to Downloads before preview prepares
            Triple(true, RaftFilePreviewDownloadUiState.NotDownloaded, idle) to false, // preview preparation not started yet
            Triple(true, RaftFilePreviewDownloadUiState.NotDownloaded, downloading) to false, // preview download in progress
            Triple(true, RaftFilePreviewDownloadUiState.Downloading, ready) to false, // a save is running
            Triple(false, RaftFilePreviewDownloadUiState.Downloaded, ready) to false, // not an attachment
        ).forEach { (input, expected) ->
            val (canOpenWith, downloadState, pdfState) = input
            assertEquals(
                expected,
                raftFilePreviewOverflowShowsShare(
                    canOpenWith = canOpenWith,
                    downloadState = downloadState,
                    supportsAttachmentShare = true,
                    previewPreparing = pdfState is RaftFilePreviewPdfState.Idle || pdfState is RaftFilePreviewPdfState.Downloading
                ),
                "$input"
            )
        }
    }

    @Test
    fun theCachedCopysFileUriOpensAsItsDecodedPath() {
        // #wg-mobile-sync:#503: iOS keeps the cache under "Library/Application Support"; the probe's
        // file:// URI is percent-encoded, and opening it as a path read a file that does not exist.
        val path = "/var/mobile/Containers/Data/Application/A1/Library/Application Support/Raft/Attachments/o-att/季度 报告 #2.pdf"
        val uri = raftAttachmentPathToFileUri(path)!!
        assertTrue("%20" in uri, uri)
        assertEquals(path, raftFilePreviewPdfLocalPath(uri))
        assertEquals(path, raftFilePreviewPdfLocalPath(" $path "))
        assertEquals("/tmp/a b.pdf", raftFilePreviewPdfLocalPath("file://localhost/tmp/a%20b.pdf"))
        assertEquals("/tmp/a.pdf", raftFilePreviewPdfLocalPath("file:/tmp/a.pdf"))
        assertEquals(null, raftFilePreviewPdfLocalPath("file://host/tmp/a.pdf"))
        assertEquals(null, raftFilePreviewPdfLocalPath("file:///tmp/%ZZ.pdf"))
        assertEquals(null, raftFilePreviewPdfLocalPath("  "))

        val ready = raftFilePreviewPdfDownloadStarted().onPdfPrepared(status = "ready", path = uri)
        assertEquals(RaftFilePreviewPdfState.Ready(path), ready)
        // A URI that names no local path is a failed preparation, never a viewer on a bad path.
        assertIs<RaftFilePreviewPdfState.Failed>(
            raftFilePreviewPdfDownloadStarted().onPdfPrepared(status = "ready", path = "file://host/a.pdf")
        )
    }

    @Test
    fun aShownDocumentThatCannotBeOpenedAgainReloadsOnceBeforeTheError() {
        // The viewer re-opens the document when it comes back (after the App was in the
        // background): a first failure prepares the copy again instead of "This PDF can't be shown".
        val shown = RaftFilePreviewPdfState.Ready("/cache/att/spec.pdf")
        val reloading = shown.onPdfRenderError(RaftPdfDocumentError.Corrupt)
        assertEquals(RaftFilePreviewPdfState.Downloading(reload = true), reloading)
        assertFalse(reloading.canRetry)

        val progress = BridgeAttachmentDownloadProgress(percent = 10, downloadedBytes = 1L, totalBytes = 10L)
        val moving = reloading.onPdfDownloadProgress(progress)
        assertEquals(RaftFilePreviewPdfState.Downloading(progress, reload = true), moving)

        val reloaded = moving.onPdfPrepared(status = "ready", path = "/cache/att/spec.pdf")
        assertEquals(RaftFilePreviewPdfState.Ready("/cache/att/spec.pdf", reloaded = true), reloaded)
        // The reload fails as well: the error stays.
        assertEquals(
            RaftFilePreviewPdfState.Failed(RaftFilePreviewPdfFailure.Corrupt),
            reloaded.onPdfRenderError(RaftPdfDocumentError.Corrupt)
        )
        // The reload shows its pages: the next failure to re-open gets its own reload.
        val rendered = reloaded.onPdfRendered()
        assertEquals(RaftFilePreviewPdfState.Ready("/cache/att/spec.pdf"), rendered)
        assertEquals(RaftFilePreviewPdfState.Downloading(reload = true), rendered.onPdfRenderError(RaftPdfDocumentError.Corrupt))
        // A password never reloads; rendered is a no-op elsewhere.
        assertEquals(
            RaftFilePreviewPdfState.Failed(RaftFilePreviewPdfFailure.PasswordProtected),
            shown.onPdfRenderError(RaftPdfDocumentError.PasswordProtected)
        )
        assertEquals(shown, shown.onPdfRendered())
        assertEquals(RaftFilePreviewPdfState.Idle, RaftFilePreviewPdfState.Idle.onPdfRendered())
        // A failed reload download is a download failure, which Retry can repeat.
        assertTrue(reloading.onPdfPrepared(status = "download_failed", path = null).canRetry)
    }
}
