package build.raft.app

import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.RAFT_APP_UPDATE_SNOOZE_DURATION_MS
import build.raft.app.data.RaftAppUpdatePromptStore
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedSettingsUpdateCheckSnapshot
import build.raft.app.data.SharedSettingsUpdateTarget
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.data.updateTarget
import build.raft.app.settings.appUpdateCanSkipVersion
import build.raft.app.settings.appUpdateErrorMessage
import build.raft.app.settings.appUpdateFormatTransferBytes
import build.raft.app.settings.appUpdateHeaderIcon
import build.raft.app.settings.appUpdatePageShouldRefreshOnResume
import build.raft.app.settings.appUpdatePrimaryActionIcon
import build.raft.app.settings.appUpdatePrimaryActionLabel
import build.raft.app.settings.appUpdateShouldShowReleaseNotesLoadingCover
import build.raft.app.settings.appUpdateVersionLabels
import build.raft.app.settings.saveSkippedAppUpdateVersionCode
import build.raft.app.settings.skippedAppUpdateVersionCode
import build.raft.app.settings.withAppUpdateDisplayFallback
import build.raft.app.settings.withSkippedAppUpdateVersionApplied
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppUpdatePageTest {
    private val errorStrings = englishErrorPresentationStringsForTest()

    @Test
    fun appUpdateErrorsUseHonestStateMessagesInsteadOfBareCodes() {
        assertEquals(
            "Update service maintenance is in progress",
            DataResult.Error(
                ScreenError(
                    code = "update_backend_restarting",
                    serverMessage = "Update service maintenance is in progress"
                )
            ).appUpdateErrorMessage("Updates are unavailable", errorStrings)
        )
        assertEquals(
            "Something went wrong. Please try again.",
            DataResult.Error(ScreenError(code = "update_unknown"))
                .appUpdateErrorMessage("Updates are unavailable", errorStrings)
        )
        assertEquals(
            "You do not have permission to view this page.",
            DataResult.NoPermission(PermissionBlocker(code = "forbidden"))
                .appUpdateErrorMessage("Updates are unavailable", errorStrings)
        )
        assertEquals(
            "Updates are unavailable",
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
                .appUpdateErrorMessage("Updates are unavailable", errorStrings)
        )
    }

    @Test
    fun appUpdateRefreshesAfterReturningFromTheSystemInstaller() {
        assertFalse(appUpdatePageShouldRefreshOnResume(0))
        assertTrue(appUpdatePageShouldRefreshOnResume(1))
        assertTrue(appUpdatePageShouldRefreshOnResume(2))
    }

    @Test
    fun installCommandKeepsSameTargetReleaseCopyWhenStatusResponseIsSparse() {
        val previous =
            SharedSettingsUpdateCheckSnapshot(
                latestVersionLabel = "1.0.0-alpha",
                latestVersionCode = 1_000_011L,
                latestChangelog = "# 中文更新说明",
                downloadUrl = "https://example.test/1000011.apk",
                detail = "更新大小 93.0 KB",
                downloadSizesResolved = true,
                patchDownloadSizeBytes = 95_256L,
                fullDownloadSizeBytes = 94_411_540L
            )
        val sparse =
            SharedSettingsUpdateCheckSnapshot(
                transactionState = SharedSettingsUpdateTransactionState.Downloading,
                transactionTargetVersionCode = 1_000_011L
            ).withAppUpdateDisplayFallback(previous)
        val successor =
            SharedSettingsUpdateCheckSnapshot(
                latestVersionCode = 1_000_012L
            ).withAppUpdateDisplayFallback(previous)
        val sparseSuccessor =
            SharedSettingsUpdateCheckSnapshot(
                transactionState = SharedSettingsUpdateTransactionState.Checking,
                transactionTargetVersionCode = 1_000_012L
            ).withAppUpdateDisplayFallback(previous)

        assertEquals("1.0.0-alpha", sparse.latestVersionLabel)
        assertEquals(1_000_011L, sparse.latestVersionCode)
        assertEquals("# 中文更新说明", sparse.latestChangelog)
        assertEquals("https://example.test/1000011.apk", sparse.downloadUrl)
        assertEquals("更新大小 93.0 KB", sparse.detail)
        assertTrue(sparse.downloadSizesResolved)
        assertEquals(95_256L, sparse.patchDownloadSizeBytes)
        assertEquals(94_411_540L, sparse.fullDownloadSizeBytes)
        assertEquals("", successor.latestVersionLabel)
        assertEquals("", successor.latestChangelog)
        assertEquals("", successor.downloadUrl)
        assertEquals("", sparseSuccessor.latestVersionLabel)
        assertEquals("", sparseSuccessor.latestChangelog)
        assertEquals("", sparseSuccessor.downloadUrl)
    }

    @Test
    fun freshSameTargetSizeAuthorityClearsAWithdrawnPatch() {
        val previous =
            SharedSettingsUpdateCheckSnapshot(
                latestVersionCode = 1_000_011L,
                detail = "更新大小 93.0 KB",
                downloadSizesResolved = true,
                patchDownloadSizeBytes = 95_256L,
                fullDownloadSizeBytes = 94_411_540L
            )
        val refreshed =
            SharedSettingsUpdateCheckSnapshot(
                latestVersionCode = 1_000_011L,
                detail = "更新大小 90.0 MB",
                downloadSizesResolved = true,
                patchDownloadSizeBytes = 0L,
                fullDownloadSizeBytes = 94_411_540L
            ).withAppUpdateDisplayFallback(previous)

        assertTrue(refreshed.downloadSizesResolved)
        assertEquals("更新大小 90.0 MB", refreshed.detail)
        assertEquals(0L, refreshed.patchDownloadSizeBytes)
        assertEquals(94_411_540L, refreshed.fullDownloadSizeBytes)
    }

    @Test
    fun skippedVersionSuppressesOnlyMatchingHandsBuild() {
        val version160 =
            SharedSettingsUpdateCheckSnapshot(
                updateAvailable = true,
                latestVersionCode = 1_060_000L
            )
        assertFalse(version160.withSkippedAppUpdateVersionApplied(1_060_000L).updateAvailable)
        assertTrue(version160.withSkippedAppUpdateVersionApplied(1_061_000L).updateAvailable)
        // Ready-to-complete states stay visible even if previously snoozed so user can finish updating.
        assertTrue(
            version160
                .copy(transactionState = SharedSettingsUpdateTransactionState.ReadyToInstall)
                .withSkippedAppUpdateVersionApplied(1_060_000L)
                .updateAvailable
        )
        assertTrue(
            version160
                .copy(transactionState = SharedSettingsUpdateTransactionState.ReadyToRestart)
                .withSkippedAppUpdateVersionApplied(1_060_000L)
                .updateAvailable
        )
    }

    @Test
    fun remindLaterSnoozePersistsFor24HoursAndAutomaticallyReappearsAfterExpiry() {
        val store = InMemoryRaftKeyValueStore()
        // Seed a legacy permanent skip key to confirm snoozing clears it.
        store.putString(RaftAppUpdatePromptStore.LegacySkippedVersionCodeKey, "1060000")
        val t0 = 1_700_000_000_000L

        saveSkippedAppUpdateVersionCode(versionCode = 1_060_000L, store = store, nowMs = t0)

        assertEquals(null, store.getString(RaftAppUpdatePromptStore.LegacySkippedVersionCodeKey))
        assertEquals(1_060_000L, skippedAppUpdateVersionCode(store = store, nowMs = t0 + 1_000L))
        assertEquals(
            1_060_000L,
            skippedAppUpdateVersionCode(store = store, nowMs = t0 + RAFT_APP_UPDATE_SNOOZE_DURATION_MS - 1L),
        )
        assertEquals(
            0L,
            skippedAppUpdateVersionCode(store = store, nowMs = t0 + RAFT_APP_UPDATE_SNOOZE_DURATION_MS),
        )
    }

    @Test
    fun appUpdateActionMapsEveryTransactionStateWithoutReadingEnglishHostLabels() {
        val labels =
            SharedSettingsUpdateTransactionState.entries
                .filterNot { it == SharedSettingsUpdateTransactionState.Unknown }
                .associateWith { state ->
                    appUpdatePrimaryActionLabel(
                        snapshot =
                            SharedSettingsUpdateCheckSnapshot(
                                transactionState = state,
                                statusLabel = "not-an-action",
                                actionLabel = "not-an-action"
                            ),
                        actionRunning = false
                    )
                }

        assertEquals("Download", labels[SharedSettingsUpdateTransactionState.Idle])
        assertEquals("Checking", labels[SharedSettingsUpdateTransactionState.Checking])
        assertEquals("Preparing", labels[SharedSettingsUpdateTransactionState.Patching])
        assertEquals("Downloading", labels[SharedSettingsUpdateTransactionState.Downloading])
        assertEquals("Install", labels[SharedSettingsUpdateTransactionState.ReadyToInstall])
        assertEquals("Install", labels[SharedSettingsUpdateTransactionState.InstallerOpened])
        assertEquals("Restart to update", labels[SharedSettingsUpdateTransactionState.ReadyToRestart])
        assertEquals("Download", labels[SharedSettingsUpdateTransactionState.Failed])
        assertEquals("Download", labels[SharedSettingsUpdateTransactionState.Stale])
        assertEquals("Installed", labels[SharedSettingsUpdateTransactionState.Installed])

        // Google Play Flexible downloaded update also resolves to Restart to update (not generic Update).
        assertEquals(
            "Restart to update",
            appUpdatePrimaryActionLabel(
                snapshot =
                    SharedSettingsUpdateCheckSnapshot(
                        supported = true,
                        updateAvailable = true,
                        storeChannel = "google_play",
                        transactionState = SharedSettingsUpdateTransactionState.ReadyToRestart,
                    ),
                actionRunning = false,
            )
        )
    }

    @Test
    fun skipVersionDisappearsOnceAnUpdateTransactionStarts() {
        fun snapshot(state: SharedSettingsUpdateTransactionState) =
            SharedSettingsUpdateCheckSnapshot(
                supported = true,
                updateAvailable = true,
                currentVersionCode = 1_000_010L,
                latestVersionCode = 1_000_011L,
                transactionState = state
            )

        assertTrue(appUpdateCanSkipVersion(snapshot(SharedSettingsUpdateTransactionState.Idle)))
        assertTrue(appUpdateCanSkipVersion(snapshot(SharedSettingsUpdateTransactionState.Stale)))
        assertFalse(appUpdateCanSkipVersion(snapshot(SharedSettingsUpdateTransactionState.Patching)))
        assertFalse(appUpdateCanSkipVersion(snapshot(SharedSettingsUpdateTransactionState.Downloading)))
        assertFalse(appUpdateCanSkipVersion(snapshot(SharedSettingsUpdateTransactionState.ReadyToInstall)))
        assertFalse(appUpdateCanSkipVersion(snapshot(SharedSettingsUpdateTransactionState.ReadyToRestart)))
        assertFalse(appUpdateCanSkipVersion(snapshot(SharedSettingsUpdateTransactionState.Installed)))
    }

    @Test
    fun sameVersionNameShowsTheBuildOnBothSides() {
        assertEquals(
            "1.13.0 (11300001)" to "1.13.0 (11300008)",
            appUpdateVersionLabels("1.13.0", 11_300_001L, "1.13.0", 11_300_008L),
        )
        // Different versions keep the plain names.
        assertEquals("1.13.0" to "1.13.1", appUpdateVersionLabels("1.13.0", 11_300_008L, "1.13.1", 11_301_001L))
        // Unknown build on either side, or the very same build: nothing to add.
        assertEquals("1.13.0" to "1.13.0", appUpdateVersionLabels("1.13.0", 0L, "1.13.0", 11_300_008L))
        assertEquals("1.13.0" to "1.13.0", appUpdateVersionLabels("1.13.0", 11_300_008L, "1.13.0", 11_300_008L))
        // Unknown names stay blank (the page shows "-"), never "- (1)".
        assertEquals("" to "", appUpdateVersionLabels("", 1L, "", 2L))
    }

    @Test
    fun targetVersionShowsWhilePreparingWithoutAnOffer() {
        // artin 2026-12-09: the page opened while the Hands delta patch was preparing (99%), so the
        // check skipped the network offer; the snapshot carries the target the transaction recorded.
        for (state in listOf(
            SharedSettingsUpdateTransactionState.Downloading,
            SharedSettingsUpdateTransactionState.Patching,
            SharedSettingsUpdateTransactionState.ReadyToInstall,
            SharedSettingsUpdateTransactionState.ReadyToRestart,
        )) {
            val underWay =
                SharedSettingsUpdateCheckSnapshot(
                    currentVersionLabel = "1.37.1",
                    currentVersionCode = 13_701_002L,
                    transactionState = state,
                    transactionTargetVersionCode = 13_800_001L,
                    transactionTargetVersionLabel = "1.38.0",
                    transactionTargetChangelog = "# 1.38.0",
                ).withAppUpdateDisplayFallback(null)
            val target = underWay.updateTarget()
            assertEquals(SharedSettingsUpdateTarget("1.38.0", 13_800_001L, "# 1.38.0"), target, state.name)
            assertEquals(
                "1.37.1" to "1.38.0",
                appUpdateVersionLabels(underWay.currentVersionLabel, underWay.currentVersionCode, target.versionLabel, target.versionCode),
                state.name,
            )
        }
    }

    @Test
    fun runningTransactionNamesItsOwnTargetNotANewerOffer() {
        // The offer already names 1.39.0 while 1.38.0 is still being prepared: the page shows the build
        // being installed.
        val preparing =
            SharedSettingsUpdateCheckSnapshot(
                transactionState = SharedSettingsUpdateTransactionState.Patching,
                transactionTargetVersionCode = 13_800_001L,
                transactionTargetVersionLabel = "1.38.0",
                latestVersionLabel = "1.39.0",
                latestVersionCode = 13_900_001L,
                latestChangelog = "# 1.39.0",
            )
        assertEquals(SharedSettingsUpdateTarget("1.38.0", 13_800_001L, ""), preparing.updateTarget())
        // No transaction under way: the offer.
        for (state in listOf(
            SharedSettingsUpdateTransactionState.Idle,
            SharedSettingsUpdateTransactionState.Failed,
            SharedSettingsUpdateTransactionState.Stale,
            SharedSettingsUpdateTransactionState.Installed,
            SharedSettingsUpdateTransactionState.Unknown,
        )) {
            assertEquals(
                SharedSettingsUpdateTarget("1.39.0", 13_900_001L, "# 1.39.0"),
                preparing.copy(transactionState = state).updateTarget(),
                state.name,
            )
        }
    }

    @Test
    fun transactionWithoutARecordedNameNeverGuessesOne() {
        // A host that records only the build (Play, desktop): the offer's name when it is that build.
        val sameBuild =
            SharedSettingsUpdateCheckSnapshot(
                transactionState = SharedSettingsUpdateTransactionState.Downloading,
                transactionTargetVersionCode = 13_800_001L,
                latestVersionLabel = "1.38.0",
                latestVersionCode = 13_800_001L,
                latestChangelog = "# 1.38.0",
            )
        assertEquals(SharedSettingsUpdateTarget("1.38.0", 13_800_001L, "# 1.38.0"), sameBuild.updateTarget())
        // Otherwise no name: not one worked out of the build number.
        val noName = sameBuild.copy(latestVersionLabel = "", latestVersionCode = 0L, latestChangelog = "")
        assertEquals(SharedSettingsUpdateTarget("", 13_800_001L, ""), noName.updateTarget())
        assertEquals("1.37.1" to "", appUpdateVersionLabels("1.37.1", 13_701_002L, "", 13_800_001L))
    }

    @Test
    fun releaseNotesLoadingCoverStopsOnErrorOrIdleWithoutVersionCode() {
        assertTrue(appUpdateShouldShowReleaseNotesLoadingCover(versionCode = "", loading = true, errorMessage = null))
        assertFalse(appUpdateShouldShowReleaseNotesLoadingCover(versionCode = "", loading = false, errorMessage = null))
        assertFalse(appUpdateShouldShowReleaseNotesLoadingCover(versionCode = "", loading = true, errorMessage = "Network error"))
        assertFalse(appUpdateShouldShowReleaseNotesLoadingCover(versionCode = "", loading = false, errorMessage = "Network error"))
        assertFalse(appUpdateShouldShowReleaseNotesLoadingCover(versionCode = "13500001", loading = true, errorMessage = null))
    }

    @Test
    fun googlePlayInAppUpdatesUseUpdateLabelIconsDecimalBytesAndPreserveStoreChannel() {
        fun playSnapshot(
            state: SharedSettingsUpdateTransactionState,
            updateAvailable: Boolean = true,
            retryable: Boolean = true,
        ) = SharedSettingsUpdateCheckSnapshot(
            supported = true,
            storeChannel = "play",
            updateAvailable = updateAvailable,
            transactionState = state,
            transactionRetryable = retryable,
            currentVersionLabel = "1.46.0",
            currentVersionCode = 14_600_006L,
            latestVersionLabel = "1.47.0",
            latestVersionCode = 14_700_003L,
        )

        assertEquals("Update", appUpdatePrimaryActionLabel(playSnapshot(SharedSettingsUpdateTransactionState.Idle), actionRunning = false))
        assertEquals("Working...", appUpdatePrimaryActionLabel(playSnapshot(SharedSettingsUpdateTransactionState.Idle), actionRunning = true))
        assertEquals(
            "Update",
            appUpdatePrimaryActionLabel(
                playSnapshot(SharedSettingsUpdateTransactionState.Idle, updateAvailable = false),
                actionRunning = false,
            ),
        )
        assertEquals("Downloading", appUpdatePrimaryActionLabel(playSnapshot(SharedSettingsUpdateTransactionState.Downloading), actionRunning = false))
        assertEquals("Restart to update", appUpdatePrimaryActionLabel(playSnapshot(SharedSettingsUpdateTransactionState.ReadyToRestart), actionRunning = false))
        assertEquals("Update", appUpdatePrimaryActionLabel(playSnapshot(SharedSettingsUpdateTransactionState.Failed), actionRunning = false))
        assertEquals(
            "Installed",
            appUpdatePrimaryActionLabel(
                playSnapshot(SharedSettingsUpdateTransactionState.Installed, updateAvailable = false, retryable = false),
                actionRunning = false,
            ),
        )

        assertEquals(RaftLucideIconName.CircleArrowUp, appUpdateHeaderIcon(playSnapshot(SharedSettingsUpdateTransactionState.Idle)))
        assertEquals(RaftLucideIconName.Download, appUpdateHeaderIcon(SharedSettingsUpdateCheckSnapshot(supported = true, updateAvailable = true)))
        assertEquals(RaftLucideIconName.CircleArrowUp, appUpdatePrimaryActionIcon(playSnapshot(SharedSettingsUpdateTransactionState.Idle), errorMessage = null))
        assertEquals(RaftLucideIconName.PackageCheck, appUpdatePrimaryActionIcon(playSnapshot(SharedSettingsUpdateTransactionState.ReadyToRestart), errorMessage = null))
        assertEquals(RaftLucideIconName.RefreshCw, appUpdatePrimaryActionIcon(playSnapshot(SharedSettingsUpdateTransactionState.Failed, retryable = true), errorMessage = null))
        assertEquals(RaftLucideIconName.Download, appUpdatePrimaryActionIcon(SharedSettingsUpdateCheckSnapshot(supported = true, updateAvailable = true), errorMessage = null))

        // Play uses decimal MB (10^6 bytes, matching Android/Google Play); Hands keeps binary MiB (1024^2).
        assertEquals("36.0 MB", appUpdateFormatTransferBytes(36_000_000L, storeChannel = "play"))
        assertEquals("34.3 MB", appUpdateFormatTransferBytes(36_000_000L, storeChannel = ""))

        val fallback =
            SharedSettingsUpdateCheckSnapshot(
                supported = true,
                updateAvailable = true,
                latestVersionCode = 14_700_003L,
            ).withAppUpdateDisplayFallback(playSnapshot(SharedSettingsUpdateTransactionState.Idle))
        assertEquals("play", fallback.storeChannel)

        val bumpedTarget =
            SharedSettingsUpdateCheckSnapshot(
                supported = true,
                updateAvailable = true,
                latestVersionLabel = "1.48.0",
                latestVersionCode = 14_800_003L,
            ).withAppUpdateDisplayFallback(playSnapshot(SharedSettingsUpdateTransactionState.Idle))
        assertEquals("play", bumpedTarget.storeChannel)
        assertEquals(14_800_003L, bumpedTarget.latestVersionCode)
    }

    @Test
    fun googlePlayStateTransitionsKeepFreshDetailCopyAcrossDisplayFallback() {
        val idle =
            SharedSettingsUpdateCheckSnapshot(
                supported = true,
                storeChannel = "play",
                updateAvailable = true,
                transactionState = SharedSettingsUpdateTransactionState.Idle,
                latestVersionLabel = "1.47.0",
                latestVersionCode = 14_700_003L,
                detail = "Update available on Google Play.",
            )
        val downloading =
            idle.copy(
                transactionState = SharedSettingsUpdateTransactionState.Downloading,
                detail = "Downloading update from Google Play. Restart Raft once it’s ready.",
            ).withAppUpdateDisplayFallback(idle)
        assertEquals("Downloading update from Google Play. Restart Raft once it’s ready.", downloading.detail)

        val ready =
            downloading.copy(
                transactionState = SharedSettingsUpdateTransactionState.ReadyToRestart,
                detail = "Update downloaded from Google Play. Tap Restart to update.",
            ).withAppUpdateDisplayFallback(downloading)
        assertEquals("Update downloaded from Google Play. Tap Restart to update.", ready.detail)

        val installing =
            ready.copy(
                statusLabel = "Installing",
                actionLabel = "Installing",
                detail = "Installing update from Google Play.",
            ).withAppUpdateDisplayFallback(ready)
        assertEquals("Installing update from Google Play.", installing.detail)

        val failed =
            downloading.copy(
                transactionState = SharedSettingsUpdateTransactionState.Failed,
                errorCode = "play_in_app_update_failed_-6",
                detail = "Couldn’t download or install the update. Try again.",
            ).withAppUpdateDisplayFallback(downloading)
        assertEquals("Couldn’t download or install the update. Try again.", failed.detail)

        val retriedDownloading =
            failed.copy(
                transactionState = SharedSettingsUpdateTransactionState.Downloading,
                errorCode = "",
                detail = "Downloading update from Google Play. Restart Raft once it’s ready.",
            ).withAppUpdateDisplayFallback(failed)
        assertEquals("Downloading update from Google Play. Restart Raft once it’s ready.", retriedDownloading.detail)
    }
}
