package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.PlayState
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.downloads.RaftDownloadEntry
import build.raft.app.downloads.RaftDownloadStatus
import build.raft.app.thread.LocalThreadAttachmentDownloadHost
import build.raft.app.thread.ThreadAttachmentDownloadHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import build.raft.app.thread.LocalThreadInlineVideoPlayer
import build.raft.app.thread.LocalThreadInlineVideoPreviewHost
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentOpenUiState
import build.raft.app.thread.ThreadInlineVideoAttachmentCard
import build.raft.app.base.BridgeAttachmentDownloadProgress
import build.raft.app.transfer.RaftTransferPhase
import build.raft.app.transfer.RaftTransferProgress
import build.raft.app.thread.ThreadInlineVideoPreviewHost
import build.raft.app.thread.ThreadInlineVideoPreviewStatus
import build.raft.app.thread.ThreadInlineVideoPreviewUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Web #16551: the inline video card offers its own Download left of "Open in preview" (the inline
 * player has no download of its own), and neither shows while the message is still sending.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadInlineVideoDownloadActionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class Calls {
        var download = 0
        var preview = 0
    }

    private val attachment =
        RaftThreadAttachmentItem(id = "vid-1", name = "clip.mp4", mimeType = "video/mp4", sizeLabel = "4.2 MB")

    private val host =
        ThreadInlineVideoPreviewHost(
            states = mapOf("vid-1" to ThreadInlineVideoPreviewUiState(ThreadInlineVideoPreviewStatus.Ready, url = "https://cdn.example/vid-1.mp4")),
            requestPreview = { _, _ -> },
        )

    private fun ComposeUiTest.show(
        pending: Boolean,
        calls: Calls,
        attachment: RaftThreadAttachmentItem = this@ThreadInlineVideoDownloadActionUiTest.attachment,
        openState: ThreadAttachmentOpenUiState? = null,
        centerEntry: RaftDownloadEntry? = null,
        downloadHost: ThreadAttachmentDownloadHost? =
            centerEntry?.let { entry -> ThreadAttachmentDownloadHost(entry = { flowOf(entry) }, currentEntry = { entry }) },
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadInlineVideoPreviewHost provides host,
                LocalThreadAttachmentDownloadHost provides downloadHost,
                // A prepared player: reports its first frame at once, so no spinner keeps the test from idling.
                LocalThreadInlineVideoPlayer provides { _, _, _, onPlayStateChanged, _, onFirstFrame, modifier ->
                    LaunchedEffect(Unit) {
                        onPlayStateChanged(PlayState.PAUSED)
                        onFirstFrame()
                    }
                    Box(modifier)
                },
            ) {
                RaftDesignSystemTheme {
                    ThreadInlineVideoAttachmentCard(
                        attachment = attachment,
                        onDownload = { calls.download++ },
                        onOpenPreview = { calls.preview++ },
                        pending = pending,
                        openState = openState,
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.shown(description: String): Boolean =
        onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun readyCardDownloadsDirectlyFromTheButtonLeftOfOpenInPreview() = runRobolectricComposeUiTest {
        val calls = Calls()
        show(pending = false, calls = calls)

        val download = onNodeWithContentDescription("Download clip.mp4").assertIsDisplayed()
        val preview = onNodeWithContentDescription("Open clip.mp4 in preview").assertIsDisplayed()
        val downloadBounds = download.getBoundsInRoot()
        val previewBounds = preview.getBoundsInRoot()
        assertTrue(downloadBounds.right <= previewBounds.left, "Download sits left of Open in preview")
        assertEquals(downloadBounds.top, previewBounds.top, "both actions share the top row")

        download.performClick()
        waitForIdle()
        assertEquals(1, calls.download)
        assertEquals(0, calls.preview, "Download does not open the preview")
    }

    @Test
    fun onlyAVideoSentAsPickedSaysOriginalQuality() = runRobolectricComposeUiTest {
        show(pending = false, calls = Calls(), attachment = attachment.copy(videoEncoding = "original"))
        onNodeWithText("Original quality").assertIsDisplayed()
    }

    @Test
    fun aCompressedVideoHasNoQualityBadge() = runRobolectricComposeUiTest {
        show(pending = false, calls = Calls(), attachment = attachment.copy(videoEncoding = "client_compressed"))
        onNodeWithText("Original quality").assertDoesNotExist()
    }

    @Test
    fun aMessageStillSendingShowsNeitherCornerAction() = runRobolectricComposeUiTest {
        show(pending = true, calls = Calls())

        assertFalse(shown("Download clip.mp4"), "no Download while the upload is in flight")
        assertFalse(shown("Open clip.mp4 in preview"), "no Open in preview while the upload is in flight")
    }

    @Test
    fun aSaveInFlightTurnsTheButtonIntoProgressAndIgnoresMoreTaps() = runRobolectricComposeUiTest {
        val calls = Calls()
        @OptIn(RaftCoreInternalApi::class)
        val transfer =
            RaftTransferProgress.decoded(
                bytesDone = 42L,
                bytesTotal = 100L,
                phase = RaftTransferPhase.Running,
                percent = 42,
                bytesPerSecond = null,
            )
        show(
            pending = false,
            calls = calls,
            openState =
                ThreadAttachmentOpenUiState(
                    status = "downloading",
                    downloadId = "dl-1",
                    progress = BridgeAttachmentDownloadProgress(downloadId = "dl-1", transfer = transfer),
                ),
        )

        assertFalse(shown("Downloaded · Download again"))
        assertFalse(shown("Try again"))
        // The button keeps its name and reports the progress as its state; taps are ignored (disabled).
        val button =
            onNode(hasContentDescription("Download clip.mp4") and hasStateDescription("Downloading 42%"))
                .assertIsDisplayed()
                .assertIsNotEnabled()
        button.performClick()
        button.performClick()
        waitForIdle()
        assertEquals(0, calls.download, "taps while it runs start no second download")
    }

    @Test
    fun aFailedSaveTurnsTheButtonIntoRetry() = runRobolectricComposeUiTest {
        val calls = Calls()
        show(
            pending = false,
            calls = calls,
            openState = ThreadAttachmentOpenUiState(status = "download_failed", downloadId = "dl-1", isSave = true),
        )

        onNodeWithContentDescription("Try again").assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, calls.download)
    }

    private fun completedRow(completedThisProcess: Boolean, updatedAtMillis: Long = 2_000L) =
        RaftDownloadEntry(
            id = "entry-1",
            ownerKey = "owner-1",
            attachmentId = "vid-1",
            fileName = "clip.mp4",
            status = RaftDownloadStatus.Completed,
            completedThisProcess = completedThisProcess,
            createdAtMillis = 1_000L,
            updatedAtMillis = updatedAtMillis,
        )

    @Test
    fun aSaveCompletedInThisProcessShowsTheCheckAndTapSavesAnotherCopy() = runRobolectricComposeUiTest {
        val calls = Calls()
        show(pending = false, calls = calls, centerEntry = completedRow(completedThisProcess = true))

        assertFalse(shown("Download clip.mp4"), "the arrow gives way to the check")
        onNodeWithContentDescription("Downloaded · Download again").assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, calls.download)
    }

    @Test
    fun aCompletedRowFromAnEarlierRunStillShowsTheNormalDownloadButton() = runRobolectricComposeUiTest {
        show(pending = false, calls = Calls(), centerEntry = completedRow(completedThisProcess = false))

        onNodeWithContentDescription("Download clip.mp4").assertIsDisplayed()
        assertFalse(shown("Downloaded · Download again"), "nothing vouches the old file still exists")
    }

    @Test
    fun anOpenFailureDoesNotTurnTheButtonIntoTryAgain() = runRobolectricComposeUiTest {
        show(
            pending = false,
            calls = Calls(),
            openState = ThreadAttachmentOpenUiState(status = "failed", downloadId = "dl-1", isSave = false),
        )

        onNodeWithContentDescription("Download clip.mp4").assertIsDisplayed()
        assertFalse(shown("Try again"))
    }

    @Test
    fun theCentreDrivesTheButtonFromProgressToTheCheck() = runRobolectricComposeUiTest {
        @OptIn(RaftCoreInternalApi::class)
        fun downloading(percent: Int) =
            completedRow(completedThisProcess = false).copy(
                status = RaftDownloadStatus.Downloading,
                transfer =
                    RaftTransferProgress.decoded(
                        bytesDone = percent.toLong(),
                        bytesTotal = 100L,
                        phase = RaftTransferPhase.Running,
                        percent = percent,
                        bytesPerSecond = null,
                    ),
            )
        val row = MutableStateFlow<RaftDownloadEntry?>(downloading(10))
        val calls = Calls()
        show(
            pending = false,
            calls = calls,
            downloadHost = ThreadAttachmentDownloadHost(entry = { row }, currentEntry = { row.value }),
        )

        fun inProgressAt(percent: Int) =
            onNode(hasContentDescription("Download clip.mp4") and hasStateDescription("Downloading $percent%"))
        inProgressAt(10).assertIsDisplayed().assertIsNotEnabled()

        row.value = downloading(60)
        waitForIdle()
        inProgressAt(60).assertIsDisplayed()
        assertTrue(onAllNodes(hasStateDescription("Downloading 10%")).fetchSemanticsNodes().isEmpty(), "the tick replaced 10%")

        row.value = completedRow(completedThisProcess = true)
        waitForIdle()
        onNodeWithContentDescription("Downloaded · Download again").assertIsDisplayed().assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(1, calls.download, "after it finishes a tap saves another copy")
    }

    @Test
    fun aReSaveThatFailedAfterAnEarlierSaveShowsTryAgainNotTheCheck() = runRobolectricComposeUiTest {
        val calls = Calls()
        show(
            pending = false,
            calls = calls,
            openState =
                ThreadAttachmentOpenUiState(
                    status = "download_failed",
                    downloadId = "dl-2",
                    isSave = true,
                    failedAtMillis = 3_000L,
                ),
            centerEntry = completedRow(completedThisProcess = true, updatedAtMillis = 2_000L),
        )

        assertFalse(shown("Downloaded · Download again"), "the earlier save does not hide the newer failure")
        onNodeWithContentDescription("Try again").assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, calls.download)
    }
}
