@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.base.BridgeAttachmentDownloadProgress
import build.raft.app.downloads.RaftDownloadEntry
import build.raft.app.downloads.RaftDownloadStatus
import build.raft.app.transfer.RaftTransferPhase
import build.raft.app.transfer.RaftTransferProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The inline video / audio Download button (artin dm #212): idle → downloading(progress) →
 * done / failed, and no second save while one runs.
 */
class ThreadAttachmentDownloadIndicatorTest {
    private fun running(done: Long, total: Long?, percent: Int?) =
        RaftTransferProgress.decoded(
            bytesDone = done,
            bytesTotal = total,
            phase = RaftTransferPhase.Running,
            percent = percent,
            bytesPerSecond = null,
        )

    private fun page(status: String, percent: Int? = null, isSave: Boolean = true) =
        ThreadAttachmentOpenUiState(
            status = status,
            isSave = isSave,
            downloadId = "dl-1",
            progress =
                BridgeAttachmentDownloadProgress(
                    downloadId = "dl-1",
                    transfer =
                        if (percent == null) RaftTransferProgress.notStarted()
                        else running(done = percent.toLong(), total = 100L, percent = percent),
                ),
        )

    private fun center(
        status: RaftDownloadStatus,
        transfer: RaftTransferProgress? = null,
        saving: Boolean = false,
        completedThisProcess: Boolean = false,
    ) =
        RaftDownloadEntry(
            id = "entry-1",
            ownerKey = "owner-1",
            attachmentId = "vid-1",
            fileName = "clip.mp4",
            status = status,
            transfer = transfer,
            saving = saving,
            completedThisProcess = completedThisProcess,
            createdAtMillis = 1_000L,
            updatedAtMillis = 2_000L,
        )

    @Test
    fun nothingRunningOrSavedIsIdle() {
        assertEquals(ThreadAttachmentDownloadIndicator.Idle, threadAttachmentDownloadIndicator(null, null))
        assertTrue(ThreadAttachmentDownloadIndicator.Idle.acceptsTap)
    }

    @Test
    fun theTapShowsProgressAtOnceBeforeAnyByteArrives() {
        // saveAttachmentExternally records "downloading" before it asks for the file's address.
        val indicator = threadAttachmentDownloadIndicator(page("downloading"), null)
        assertEquals(ThreadAttachmentDownloadIndicator.InProgress(percent = null), indicator)
        assertFalse(indicator.acceptsTap, "a second tap while it runs starts nothing")
    }

    @Test
    fun pageProgressGivesADeterminateRing() {
        assertEquals(
            ThreadAttachmentDownloadIndicator.InProgress(percent = 42),
            threadAttachmentDownloadIndicator(page("downloading", percent = 42), null),
        )
    }

    @Test
    fun theDownloadCentreProgressWinsAndKeepsTheStateWithoutThePageEntry() {
        val entry = center(RaftDownloadStatus.Downloading, transfer = running(done = 30, total = 100, percent = 30))
        assertEquals(
            ThreadAttachmentDownloadIndicator.InProgress(percent = 30),
            threadAttachmentDownloadIndicator(page("downloading", percent = 10), entry),
        )
        // A save started on the file page (or before the thread was reopened) still shows here.
        val alone = threadAttachmentDownloadIndicator(null, entry)
        assertEquals(ThreadAttachmentDownloadIndicator.InProgress(percent = 30), alone)
        assertFalse(alone.acceptsTap)
    }

    @Test
    fun pausedAndSavingAreStillInProgress() {
        assertEquals(
            ThreadAttachmentDownloadIndicator.InProgress(percent = 50, paused = true),
            threadAttachmentDownloadIndicator(
                null,
                center(RaftDownloadStatus.Paused, transfer = running(done = 50, total = 100, percent = 50)),
            ),
        )
        assertEquals(
            ThreadAttachmentDownloadIndicator.InProgress(percent = null, paused = true),
            threadAttachmentDownloadIndicator(page("paused"), null),
        )
        val saving = threadAttachmentDownloadIndicator(null, center(RaftDownloadStatus.Downloading, saving = true))
        assertEquals(ThreadAttachmentDownloadIndicator.InProgress(percent = null, saving = true), saving)
        assertFalse(saving.acceptsTap)
    }

    @Test
    fun aSaveFinishedInThisProcessIsDoneAndATapSavesAgain() {
        // On "saved" the page drops its entry; the centre row stays Completed.
        val indicator =
            threadAttachmentDownloadIndicator(null, center(RaftDownloadStatus.Completed, completedThisProcess = true))
        assertEquals(ThreadAttachmentDownloadIndicator.Done, indicator)
        assertTrue(indicator.acceptsTap)
    }

    @Test
    fun aCompletedRowFromAnEarlierRunIsTheNormalDownloadButton() {
        // Persisted rows cannot say the file still exists: no check.
        assertEquals(
            ThreadAttachmentDownloadIndicator.Idle,
            threadAttachmentDownloadIndicator(null, center(RaftDownloadStatus.Completed)),
        )
    }

    @Test
    fun aFailedSaveOffersRetry() {
        for (status in listOf("download_failed", "storage_failed", "failed", "missing")) {
            val indicator = threadAttachmentDownloadIndicator(page(status), null)
            assertEquals(ThreadAttachmentDownloadIndicator.Failed, indicator, status)
            assertTrue(indicator.acceptsTap, "$status: a tap retries")
            assertEquals(
                ThreadAttachmentDownloadIndicator.Failed,
                threadAttachmentDownloadIndicator(page(status), center(RaftDownloadStatus.Failed)),
                "$status with the centre row failed too",
            )
        }
    }

    @Test
    fun anOpenOrShareFailureIsNotARetryOfTheSave() {
        for (status in listOf("download_failed", "storage_failed", "failed", "missing")) {
            assertEquals(
                ThreadAttachmentDownloadIndicator.Idle,
                threadAttachmentDownloadIndicator(page(status, isSave = false), null),
                status,
            )
        }
    }

    @Test
    fun aStalePageFailureGivesWayToTheCentreRetryOrFinish() {
        assertEquals(
            ThreadAttachmentDownloadIndicator.InProgress(percent = null),
            threadAttachmentDownloadIndicator(page("download_failed"), center(RaftDownloadStatus.Downloading)),
        )
        assertEquals(
            ThreadAttachmentDownloadIndicator.Done,
            threadAttachmentDownloadIndicator(
                page("download_failed"),
                center(RaftDownloadStatus.Completed, completedThisProcess = true),
            ),
        )
    }

    @Test
    fun aReSaveThatFailsAfterAnEarlierCompletedSaveOffersRetry() {
        // Saved earlier (row Completed at 2_000), then a re-save failed before the centre started
        // (offline, the address request failed): the failure is newer, so Try again, not the check.
        val earlier = center(RaftDownloadStatus.Completed, completedThisProcess = true)
        val newerFailure = page("download_failed").copy(failedAtMillis = 3_000L)
        val indicator = threadAttachmentDownloadIndicator(newerFailure, earlier)
        assertEquals(ThreadAttachmentDownloadIndicator.Failed, indicator)
        assertTrue(indicator.acceptsTap, "a tap retries")
        assertEquals(
            ThreadAttachmentDownloadIndicator.Failed,
            threadAttachmentDownloadIndicator(newerFailure, center(RaftDownloadStatus.Completed)),
            "an earlier run's completed row does not hide it either",
        )
        assertEquals(newerFailure, effectiveThreadAttachmentOpenState(newerFailure, earlier))

        // The same failure retried from Settings › Storage and completed after it: the check.
        val olderFailure = page("download_failed").copy(failedAtMillis = 1_500L)
        assertEquals(ThreadAttachmentDownloadIndicator.Done, threadAttachmentDownloadIndicator(olderFailure, earlier))
    }

    @Test
    fun aCancelledSaveReturnsToIdle() {
        assertEquals(
            ThreadAttachmentDownloadIndicator.Idle,
            threadAttachmentDownloadIndicator(page("cancelled"), null),
        )
        assertEquals(
            ThreadAttachmentDownloadIndicator.Idle,
            threadAttachmentDownloadIndicator(null, center(RaftDownloadStatus.Cancelled)),
        )
    }
}
