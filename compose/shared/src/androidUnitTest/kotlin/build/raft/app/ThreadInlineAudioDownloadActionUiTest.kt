package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import build.raft.app.base.BridgeAttachmentDownloadProgress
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
import build.raft.app.thread.LocalThreadInlineAudioPlayer
import build.raft.app.thread.LocalThreadInlineAudioPreviewHost
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentDownloadHost
import build.raft.app.thread.ThreadAttachmentOpenUiState
import build.raft.app.thread.ThreadInlineAudioAttachmentCard
import build.raft.app.thread.ThreadInlineAudioPreviewHost
import build.raft.app.thread.ThreadInlineAudioPreviewStatus
import build.raft.app.thread.ThreadInlineAudioPreviewUiState
import build.raft.app.transfer.RaftTransferPhase
import build.raft.app.transfer.RaftTransferProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The inline audio card's own Download button: idle, progress, check after a save, and Try again. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadInlineAudioDownloadActionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val attachment =
        RaftThreadAttachmentItem(id = "aud-1", name = "note.m4a", mimeType = "audio/mp4", sizeLabel = "1.4 MB")

    private val host =
        ThreadInlineAudioPreviewHost(
            states = mapOf("aud-1" to ThreadInlineAudioPreviewUiState(ThreadInlineAudioPreviewStatus.Ready, url = "fixture://aud")),
            requestPreview = { _, _ -> },
        )

    private fun ComposeUiTest.show(
        downloads: () -> Int,
        onDownload: () -> Unit,
        openState: ThreadAttachmentOpenUiState? = null,
        centerEntry: RaftDownloadEntry? = null,
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadInlineAudioPreviewHost provides host,
                LocalThreadInlineAudioPlayer provides { source, _, _, onPlayStateChanged, onPlayTimeChanged, _ ->
                    LaunchedEffect(source) {
                        onPlayStateChanged(PlayState.PAUSED)
                        onPlayTimeChanged(0, 60_000)
                    }
                },
                LocalThreadAttachmentDownloadHost provides
                    centerEntry?.let { entry ->
                        ThreadAttachmentDownloadHost(entry = { flowOf(entry) }, currentEntry = { entry })
                    },
            ) {
                RaftDesignSystemTheme {
                    ThreadInlineAudioAttachmentCard(
                        attachment = attachment,
                        onDownload = onDownload,
                        openState = openState,
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.shown(description: String): Boolean =
        onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty()

    private fun completedRow(completedThisProcess: Boolean) =
        RaftDownloadEntry(
            id = "entry-1",
            ownerKey = "owner-1",
            attachmentId = "aud-1",
            fileName = "note.m4a",
            status = RaftDownloadStatus.Completed,
            completedThisProcess = completedThisProcess,
            createdAtMillis = 1_000L,
            updatedAtMillis = 2_000L,
        )

    @Test
    fun idleButtonDownloadsOnTap() = runRobolectricComposeUiTest {
        var downloads = 0
        show(downloads = { downloads }, onDownload = { downloads++ })

        onNodeWithContentDescription("Download").assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, downloads)
    }

    @Test
    fun aSaveInFlightShowsProgressAndIgnoresTaps() = runRobolectricComposeUiTest {
        var downloads = 0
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
            downloads = { downloads },
            onDownload = { downloads++ },
            openState =
                ThreadAttachmentOpenUiState(
                    status = "downloading",
                    downloadId = "dl-1",
                    isSave = true,
                    progress = BridgeAttachmentDownloadProgress(downloadId = "dl-1", transfer = transfer),
                ),
        )

        val button =
            onNode(hasContentDescription("Download") and hasStateDescription("Downloading 42%"))
                .assertIsDisplayed()
                .assertIsNotEnabled()
        button.performClick()
        waitForIdle()
        assertEquals(0, downloads)
    }

    @Test
    fun aSaveCompletedInThisProcessShowsTheCheck() = runRobolectricComposeUiTest {
        var downloads = 0
        show(downloads = { downloads }, onDownload = { downloads++ }, centerEntry = completedRow(true))

        onNodeWithContentDescription("Downloaded · Download again").assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, downloads)
    }

    @Test
    fun aCompletedRowFromAnEarlierRunShowsTheNormalDownloadButton() = runRobolectricComposeUiTest {
        show(downloads = { 0 }, onDownload = {}, centerEntry = completedRow(false))

        onNodeWithContentDescription("Download").assertIsDisplayed()
        assertFalse(shown("Downloaded · Download again"))
    }

    @Test
    fun aFailedSaveOffersTryAgainButAFailedOpenDoesNot() = runRobolectricComposeUiTest {
        var downloads = 0
        show(
            downloads = { downloads },
            onDownload = { downloads++ },
            openState = ThreadAttachmentOpenUiState(status = "failed", downloadId = "dl-1", isSave = true),
        )
        onNodeWithContentDescription("Try again").assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, downloads)
    }

    @Test
    fun anOpenFailureKeepsTheDownloadButton() = runRobolectricComposeUiTest {
        show(
            downloads = { 0 },
            onDownload = {},
            openState = ThreadAttachmentOpenUiState(status = "failed", downloadId = "dl-1", isSave = false),
        )
        onNodeWithContentDescription("Download").assertIsDisplayed()
        assertFalse(shown("Try again"))
    }
}
