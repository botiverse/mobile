package build.raft.app

import build.raft.app.data.*
import build.raft.app.settings.appUpdatePrimaryActionEnabled
import build.raft.app.settings.appUpdatePrimaryActionLabel
import build.raft.app.settings.observe
import build.raft.app.settings.toAppUpdateResultProjection
import build.raft.app.settings.withLocalDownloadTerminal
import build.raft.app.transfer.RaftTransferMeter
import kotlin.test.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class UpdateDownloadProgressTest {
    private fun payload(total: Long, downloaded: Long = 25L) = buildJsonObject {
        put("status", "ok")
        put("token", "42")
        put("phase", "downloading")
        put("totalBytes", total)
        put("downloadedBytes", downloaded)
    }

    private fun observed(vararg samples: SharedUpdateDownloadProgress) =
        RaftTransferMeter().let { meter -> samples.map { meter.observe(it) }.last() }

    @Test fun realByteCountsProduceBoundedPercentAndHundredOnlyWhenReady() {
        assertEquals(25, observed(assertNotNull(payload(100).toSharedUpdateDownloadProgress())).percent)
        // Every byte in, the APK is not ready yet: 99.
        assertEquals(99, observed(assertNotNull(payload(100, 101).toSharedUpdateDownloadProgress())).percent)
        assertNull(observed(assertNotNull(payload(100, -1).toSharedUpdateDownloadProgress())).percent)
        assertEquals(99, observed(assertNotNull(payload(Long.MAX_VALUE, Long.MAX_VALUE).toSharedUpdateDownloadProgress())).percent)
        val ready = SharedUpdateDownloadProgress("42", 100, 100, "ready")
        assertEquals(100, observed(SharedUpdateDownloadProgress("42", 60, 100, "downloading"), ready).percent)
        // A paused poll keeps the bar where it was.
        val paused = observed(SharedUpdateDownloadProgress("42", 60, 100, "downloading"), SharedUpdateDownloadProgress("42", 60, 100, "paused"))
        assertEquals(60, paused.percent)
        assertEquals(build.raft.app.transfer.RaftTransferPhase.Paused, paused.phase)
    }

    @Test fun failedDownloadOffersRetry() {
        val snapshot = SharedSettingsUpdateCheckSnapshot(supported = true, updateAvailable = true,
            statusLabel = "Failed", actionLabel = "Download", errorCode = "settings_hands_update_download_failed")
        assertEquals("Retry", appUpdatePrimaryActionLabel(snapshot, false))
        assertTrue(appUpdatePrimaryActionEnabled(snapshot, false, false, "failed"))
    }

    @Test fun localTerminalSurvivesFailedOfferRefresh() {
        val initial = SharedSettingsUpdateCheckSnapshot(supported = true, updateAvailable = true,
            statusLabel = "Downloading", actionLabel = "Downloading", downloadProgressToken = "42")
        for (phase in listOf("ready", "failed")) {
            val progress = SharedUpdateDownloadProgress("42", 100, 100, phase)
            val local = initial.withLocalDownloadTerminal(progress)
            val remoteFailure: DataResult<SharedSettingsUpdateCheckSnapshot> = DataResult.Error(ScreenError("network_error"))
            val result = remoteFailure.toAppUpdateResultProjection(local, "unavailable", englishErrorPresentationStringsForTest())
            val retained = assertNotNull(result.snapshot).withLocalDownloadTerminal(progress)
            assertTrue(appUpdatePrimaryActionEnabled(retained, false, false, result.errorMessage))
            assertEquals(if (phase == "ready") "Install" else "Retry", appUpdatePrimaryActionLabel(retained, false))
        }
    }

    @Test fun oldAttemptCannotOverrideNewDownload() {
        val current = SharedSettingsUpdateCheckSnapshot(downloadProgressToken = "new")
        assertEquals(current, current.withLocalDownloadTerminal(SharedUpdateDownloadProgress("old", 100, 100, "failed")))
    }

    @Test fun patchingDeltaDownloadShowsDownloadingWhileTransferringAndPreparingWhenApplying() {
        val patching =
            SharedSettingsUpdateCheckSnapshot(
                supported = true,
                updateAvailable = true,
                transactionState = SharedSettingsUpdateTransactionState.Patching,
                downloadProgressToken = "hands_sdk:raft-android:beta:13501001"
            )
        val transferring = SharedUpdateDownloadProgress("hands_sdk:raft-android:beta:13501001", 1_500_000L, 4_500_000L, "downloading")
        val applying = SharedUpdateDownloadProgress("hands_sdk:raft-android:beta:13501001", 4_500_000L, 4_500_000L, "downloading")
        assertEquals("Downloading", appUpdatePrimaryActionLabel(patching, actionRunning = true, progress = transferring))
        assertEquals("Preparing", appUpdatePrimaryActionLabel(patching, actionRunning = true, progress = applying))
        assertEquals("Preparing", appUpdatePrimaryActionLabel(patching, actionRunning = true, progress = null))
    }

    @Test fun googlePlayLocalTerminalMapsReadyToRestartAndFailedToRetry() {
        val downloading =
            SharedSettingsUpdateCheckSnapshot(
                supported = true,
                storeChannel = "play",
                updateAvailable = true,
                transactionState = SharedSettingsUpdateTransactionState.Downloading,
                latestVersionCode = 14_700_003L,
                downloadProgressToken = "play_in_app:14700003",
                statusLabel = "Downloading",
                actionLabel = "Downloading",
            )
        val readyProgress = SharedUpdateDownloadProgress("play_in_app:14700003", 36_000_000L, 36_000_000L, "ready")
        val readyLocal = downloading.withLocalDownloadTerminal(readyProgress)
        assertEquals(SharedSettingsUpdateTransactionState.ReadyToRestart, readyLocal.transactionState)
        assertEquals("play", readyLocal.storeChannel)
        assertEquals("Restart to update", appUpdatePrimaryActionLabel(readyLocal, actionRunning = false))

        val failedProgress = SharedUpdateDownloadProgress("play_in_app:14700003", 12_000_000L, 36_000_000L, "failed")
        val failedLocal = downloading.withLocalDownloadTerminal(failedProgress)
        assertEquals(SharedSettingsUpdateTransactionState.Failed, failedLocal.transactionState)
        assertEquals("play", failedLocal.storeChannel)
        assertEquals("Retry", appUpdatePrimaryActionLabel(failedLocal, actionRunning = false))
        assertEquals("Working...", appUpdatePrimaryActionLabel(failedLocal, actionRunning = true))
        assertTrue(appUpdatePrimaryActionEnabled(failedLocal, loading = false, actionRunning = false, errorMessage = "failed"))

        val remoteFailure: DataResult<SharedSettingsUpdateCheckSnapshot> = DataResult.Error(ScreenError("network_error"))
        val retainedReady =
            assertNotNull(
                remoteFailure.toAppUpdateResultProjection(readyLocal, "unavailable", englishErrorPresentationStringsForTest()).snapshot
            ).withLocalDownloadTerminal(readyProgress)
        assertEquals(SharedSettingsUpdateTransactionState.ReadyToRestart, retainedReady.transactionState)
        assertEquals("Restart to update", appUpdatePrimaryActionLabel(retainedReady, actionRunning = false))
    }
}
