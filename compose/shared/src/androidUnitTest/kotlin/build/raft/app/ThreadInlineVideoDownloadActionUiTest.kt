package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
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
        openState: ThreadAttachmentOpenUiState? = null,
        centerEntry: RaftDownloadEntry? = null,
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadInlineVideoPreviewHost provides host,
                LocalThreadAttachmentDownloadHost provides
                    centerEntry?.let { entry ->
                        ThreadAttachmentDownloadHost(entry = { flowOf(entry) }, currentEntry = { entry })
                    },
                // A prepared player: reports its first frame at once, so no spinner keeps the test from idling.
                LocalThreadInlineVideoPlayer provides { _, _, onPlayStateChanged, onFirstFrame, modifier ->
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

        assertFalse(shown("Download clip.mp4"), "the arrow is gone while the save runs")
        val button = onNodeWithContentDescription("Downloading 42%").assertIsDisplayed()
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

    private fun completedRow(completedThisProcess: Boolean) =
        RaftDownloadEntry(
            id = "entry-1",
            ownerKey = "owner-1",
            attachmentId = "vid-1",
            fileName = "clip.mp4",
            status = RaftDownloadStatus.Completed,
            completedThisProcess = completedThisProcess,
            createdAtMillis = 1_000L,
            updatedAtMillis = 2_000L,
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
}
