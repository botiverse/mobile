package build.raft.app.desktop

import build.hands.desktop.DesktopRelease
import build.hands.desktop.HandsUpdateException
import build.hands.desktop.InstallBlocker
import build.hands.desktop.InstallOutcome
import build.hands.desktop.InstallResult
import build.hands.desktop.InstallerAsset
import build.hands.desktop.IntegrityException
import build.hands.desktop.PreparePhase
import build.hands.desktop.PrepareProgress
import build.hands.desktop.PreparedUpdate
import build.hands.desktop.ProgressListener
import build.hands.desktop.RemoteAsset
import build.hands.desktop.UpdateCheck
import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedSettingsUpdateCheckSnapshot
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.data.toDeveloperSnapshot
import build.raft.app.data.toSharedUpdateDownloadProgress
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(RaftCoreInternalApi::class)
class RaftDesktopUpdaterTest {
    private val tempDirs = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        tempDirs.forEach { dir -> runCatching { dir.toFile().deleteRecursively() } }
        tempDirs.clear()
    }

    private fun newTempDir(prefix: String): Path =
        Files.createTempDirectory(prefix).also { tempDirs.add(it) }

    private fun sampleAvailable(
        version: String = "1.33.0",
        versionCode: Long = 13300000L,
        expiresAtMillis: Long = 2_000_000_000_000L,
    ): UpdateCheck.Available =
        UpdateCheck.Available(
            release =
                DesktopRelease(
                    id = "rel-$versionCode",
                    version = version,
                    versionCode = versionCode,
                    notesUrl = "https://hands.build/notes/$versionCode",
                    forceUpdate = false,
                    releasedAtMillis = 1_700_000_000_000L,
                ),
            manifest = RemoteAsset("https://hands.build/manifest.json", "a".repeat(64), 4_096L),
            fullArchive = RemoteAsset("https://hands.build/Raft-$version.zip", "b".repeat(64), 85_000_000L),
            installer = InstallerAsset("https://hands.build/Raft-$version.dmg", "c".repeat(64), 90_000_000L, "dmg"),
            filesUrlTemplate = "https://hands.build/files/{sha256}",
            expiresAtMillis = expiresAtMillis,
        )

    private fun samplePrepared(
        root: Path,
        version: String = "1.33.0",
        versionCode: Long = 13300000L,
    ): PreparedUpdate =
        PreparedUpdate(
            release =
                DesktopRelease(
                    id = "rel-$versionCode",
                    version = version,
                    versionCode = versionCode,
                    notesUrl = null,
                    forceUpdate = false,
                    releasedAtMillis = null,
                ),
            stagedRoot = root,
            manifestSha256 = "d".repeat(64),
            fileCount = 42,
            totalBytes = 12_000_000L,
            reusedFiles = 38,
            downloadedFiles = 4,
            downloadedBytes = 3_500_000L,
            usedFullArchive = false,
        )

    private class FakeBackend(
        override val channel: String = "main",
        override val target: String = "darwin-arm64",
        override val installRoot: Path = Path.of("/Applications/Raft.app"),
    ) : RaftDesktopUpdaterBackend {
        var blocker: InstallBlocker? = null
        var checkResult: UpdateCheck = UpdateCheck.NoUpdate(13200000L)
        var checkException: Throwable? = null
        var preparedOnDisk: PreparedUpdate? = null
        var installResultValue: InstallResult? = null
        var prepareHandler: (UpdateCheck.Available, ProgressListener) -> PreparedUpdate = { available, listener ->
            listener.onProgress(PrepareProgress(PreparePhase.DOWNLOADING, 500_000L, 1_000_000L))
            listener.onProgress(PrepareProgress(PreparePhase.VERIFYING, 1_000_000L, 1_000_000L))
            PreparedUpdate(
                release = available.release,
                stagedRoot = installRoot.resolveSibling("staged"),
                manifestSha256 = "e".repeat(64),
                fileCount = 10,
                totalBytes = 1_000_000L,
                reusedFiles = 8,
                downloadedFiles = 2,
                downloadedBytes = 1_000_000L,
                usedFullArchive = false,
            ).also { preparedOnDisk = it }
        }

        val checkCalls = AtomicInteger(0)
        val prepareCalls = AtomicInteger(0)
        val installAndRestartCalls = AtomicInteger(0)
        val markLaunchCalls = AtomicInteger(0)

        override fun installBlocker(): InstallBlocker? = blocker

        override fun checkForUpdate(): UpdateCheck {
            checkCalls.incrementAndGet()
            checkException?.let { throw it }
            return checkResult
        }

        override fun prepare(update: UpdateCheck.Available, listener: ProgressListener): PreparedUpdate {
            prepareCalls.incrementAndGet()
            return prepareHandler(update, listener)
        }

        override fun loadPrepared(): PreparedUpdate? = preparedOnDisk

        override fun installAndRestart(prepared: PreparedUpdate) {
            installAndRestartCalls.incrementAndGet()
        }

        override fun markLaunchSucceeded() {
            markLaunchCalls.incrementAndGet()
        }

        override fun lastInstallResult(): InstallResult? = installResultValue
    }

    private fun newController(
        installRoot: Path? = Path.of("/Applications/Raft.app"),
        backendFactory: (Path, String, String) -> RaftDesktopUpdaterBackend?,
        allowsAutomaticCheck: () -> Boolean = { true },
        publishSnapshot: (SharedSettingsUpdateCheckSnapshot) -> Unit = {},
        onExit: () -> Unit = {},
        executor: Executor = Executor { it.run() },
        nowMillis: () -> Long = { 1_750_000_000_000L },
    ): RaftDesktopUpdateController {
        val dir = newTempDir("raft-desktop-updater-test")
        return RaftDesktopUpdateController(
            versionName = "1.32.0",
            versionCode = 13200000L,
            appSlug = "raft-desktop-compose",
            defaultChannel = "main",
            installRoot = installRoot,
            deviceIdFile = File(dir.toFile(), "hands-device-id"),
            channelFile = File(dir.toFile(), "hands-channel"),
            backendFactory = backendFactory,
            developerEnvironmentProvider = {
                DesktopDeveloperEnvironment(
                    current = SharedApiEnvironmentStore.Production,
                    options = SharedApiEnvironmentStore.predefined,
                )
            },
            allowsAutomaticCheck = allowsAutomaticCheck,
            publishSnapshot = publishSnapshot,
            onRequestExitApplication = onExit,
            executor = executor,
            nowMillis = nowMillis,
            osName = "Mac OS X",
            osArch = "aarch64",
            javaVersion = "21.0.4",
        )
    }

    @Test
    fun resolveDesktopInstallRootDetectsMacBundleLinuxAndUnpackaged() {
        assertEquals(
            Path.of("/custom/Raft.app").toAbsolutePath().normalize(),
            resolveDesktopInstallRoot(
                explicitRoot = "/custom/Raft.app",
                jpackageAppPath = "/Applications/Other.app/Contents/MacOS/Raft",
                processCommand = null,
                osName = "Mac OS X",
            ),
        )
        assertEquals(
            Path.of("/Applications/Raft.app").toAbsolutePath().normalize(),
            resolveDesktopInstallRoot(
                explicitRoot = null,
                jpackageAppPath = "/Applications/Raft.app/Contents/MacOS/Raft",
                processCommand = null,
                osName = "Mac OS X",
            ),
        )
        assertEquals(
            Path.of("/Users/artin/Applications/Raft.app").toAbsolutePath().normalize(),
            resolveDesktopInstallRoot(
                explicitRoot = null,
                jpackageAppPath = null,
                processCommand = "/Users/artin/Applications/Raft.app/Contents/runtime/Contents/Home/bin/java",
                osName = "Mac OS X",
            ),
        )
        assertNull(
            resolveDesktopInstallRoot(
                explicitRoot = null,
                jpackageAppPath = null,
                processCommand = "/Library/Java/JavaVirtualMachines/jbr-21/Contents/Home/bin/java",
                osName = "Mac OS X",
            ),
        )
        assertEquals(
            Path.of("/opt/raft").toAbsolutePath().normalize(),
            resolveDesktopInstallRoot(
                explicitRoot = null,
                jpackageAppPath = "/opt/raft/bin/Raft",
                processCommand = null,
                osName = "Linux",
            ),
        )
        assertNull(
            resolveDesktopInstallRoot(
                explicitRoot = null,
                jpackageAppPath = null,
                processCommand = "/usr/bin/java",
                osName = "Linux",
            ),
        )
    }

    @Test
    fun deviceIdAndChannelPersistCleanly() {
        val dir = newTempDir("raft-desktop-updater-files").toFile()
        val deviceFile = File(dir, "hands-device-id")
        val first = loadOrCreateDeviceId(deviceFile)
        val second = loadOrCreateDeviceId(deviceFile)
        assertEquals(first, second)
        assertTrue(first.length >= 16)

        val channelFile = File(dir, "hands-channel")
        assertEquals("main", readPersistedChannel(channelFile, "main"))
        assertTrue(writePersistedChannel(channelFile, "Preview"))
        assertEquals("preview", readPersistedChannel(channelFile, "main"))
        assertNull(normalizeHandsChannel("BAD CHANNEL!"))
        assertFalse(writePersistedChannel(channelFile, "../escape"))
        assertEquals("preview", readPersistedChannel(channelFile, "main"))
    }

    @Test
    fun unpackagedBuildDisablesUpdaterCleanly() {
        val called = AtomicBoolean(false)
        val controller =
            newController(
                installRoot = null,
                backendFactory = { _, _, _ ->
                    called.set(true)
                    null
                },
            )

        val about = controller.aboutPayload()
        assertEquals("ok", about["status"]?.jsonPrimitive?.content)
        assertEquals("Development", about["sourceLabel"]?.jsonPrimitive?.content)
        assertEquals("1.32.0", about["versionLabel"]?.jsonPrimitive?.content)

        val status = controller.handleStatus().toDeveloperSnapshot().updateCheck
        assertFalse(status.supported)
        assertFalse(status.updateAvailable)
        assertFalse(called.get())
    }

    @Test
    fun confirmLaunchMarksSucceededAndPublishesExistingPreparedUpdate() {
        val backend =
            FakeBackend().apply {
                installResultValue = InstallResult(InstallOutcome.INSTALLED, 13200000L)
                preparedOnDisk = samplePrepared(newTempDir("staged-existing"))
            }
        val published = mutableListOf<SharedSettingsUpdateCheckSnapshot>()
        val controller =
            newController(
                backendFactory = { _, _, _ -> backend },
                publishSnapshot = { published += it },
            )

        controller.confirmLaunchOnFirstWindow()
        assertEquals(1, backend.markLaunchCalls.get())
        assertEquals(1, published.size)
        assertEquals(SharedSettingsUpdateTransactionState.ReadyToRestart, published.single().transactionState)
        assertEquals("1.33.0", published.single().latestVersionLabel)
        assertEquals("", published.single().downloadProgressToken)
    }

    @Test
    fun privacyGateBlocksAutomaticStatusCheckButAllowsExplicitUserCheck() {
        val backend = FakeBackend().apply { checkResult = sampleAvailable() }
        val controller =
            newController(
                backendFactory = { _, _, _ -> backend },
                allowsAutomaticCheck = { false },
            )

        val autoStatus = controller.handleStatus().toDeveloperSnapshot().updateCheck
        assertTrue(autoStatus.supported)
        assertFalse(autoStatus.updateAvailable)
        assertEquals(0, backend.checkCalls.get())

        // Explicit check bypasses privacy gate and starts preparing the available release.
        val manualCheck = controller.handleCheck().toDeveloperSnapshot().updateCheck
        assertTrue(manualCheck.supported)
        assertTrue(manualCheck.updateAvailable)
        assertEquals(1, backend.checkCalls.get())
        assertEquals(1, backend.prepareCalls.get())
    }

    @Test
    fun automaticStatusCheckCachesWithinTtlAndRefreshesAfterExpiry() {
        var now = 1_750_000_000_000L
        val backend = FakeBackend().apply { checkResult = sampleAvailable() }
        val controller =
            newController(
                backendFactory = { _, _, _ -> backend },
                nowMillis = { now },
            )

        val first = controller.handleStatus().toDeveloperSnapshot().updateCheck
        assertTrue(first.updateAvailable)
        assertEquals(SharedSettingsUpdateTransactionState.Idle, first.transactionState)
        assertEquals(85_000_000L, first.fullDownloadSizeBytes)
        assertEquals(1, backend.checkCalls.get())

        now += 30_000L
        controller.handleStatus()
        assertEquals(1, backend.checkCalls.get())

        now += 35_000L
        controller.handleStatus()
        assertEquals(2, backend.checkCalls.get())
    }

    @Test
    fun installDownloadsWithProgressTransitionsToReadyToRestartAndExitsOnRestart() {
        val progressGate = CountDownLatch(1)
        val progressRecorded = CountDownLatch(1)
        val prepareDone = CountDownLatch(1)
        val exitRequested = AtomicBoolean(false)
        val published = mutableListOf<SharedSettingsUpdateCheckSnapshot>()

        val backend =
            FakeBackend().apply {
                checkResult = sampleAvailable()
                prepareHandler = { available, listener ->
                    listener.onProgress(PrepareProgress(PreparePhase.DOWNLOADING, 2_500_000L, 10_000_000L))
                    progressRecorded.countDown()
                    assertTrue(progressGate.await(5, TimeUnit.SECONDS))
                    listener.onProgress(PrepareProgress(PreparePhase.VERIFYING, 10_000_000L, 10_000_000L))
                    samplePrepared(newTempDir("staged-133"), available.release.version, available.release.versionCode)
                        .also { preparedOnDisk = it }
                }
            }

        val bg = Executors.newSingleThreadExecutor()
        try {
            val controller =
                newController(
                    backendFactory = { _, _, _ -> backend },
                    publishSnapshot = {
                        published += it
                        if (it.transactionState == SharedSettingsUpdateTransactionState.ReadyToRestart) {
                            prepareDone.countDown()
                        }
                    },
                    onExit = { exitRequested.set(true) },
                    executor = bg,
                )

            val started = controller.handleInstall("").toDeveloperSnapshot().updateCheck
            assertEquals(SharedSettingsUpdateTransactionState.Downloading, started.transactionState)
            val token = started.downloadProgressToken
            assertTrue(token.isNotBlank())

            assertTrue(progressRecorded.await(5, TimeUnit.SECONDS))
            val inFlightProgress = assertNotNull(controller.handleDownloadProgress(token).toSharedUpdateDownloadProgress())
            assertEquals("downloading", inFlightProgress.phase)
            assertEquals(2_500_000L, inFlightProgress.downloadedBytes)
            assertEquals(10_000_000L, inFlightProgress.totalBytes)

            progressGate.countDown()
            assertTrue(prepareDone.await(5, TimeUnit.SECONDS))

            val doneProgress = assertNotNull(controller.handleDownloadProgress(token).toSharedUpdateDownloadProgress())
            assertEquals("ready", doneProgress.phase)

            val readyStatus = controller.handleStatus().toDeveloperSnapshot().updateCheck
            assertEquals(SharedSettingsUpdateTransactionState.ReadyToRestart, readyStatus.transactionState)
            assertEquals("", readyStatus.downloadProgressToken)
            assertEquals("Restart to update", readyStatus.statusLabel)

            // Tapping install/restart now launches the swap helper and requests app exit.
            val restarting = controller.handleInstall("").toDeveloperSnapshot().updateCheck
            assertEquals(SharedSettingsUpdateTransactionState.ReadyToRestart, restarting.transactionState)
            assertEquals(1, backend.installAndRestartCalls.get())
            assertTrue(exitRequested.get())
        } finally {
            bg.shutdownNow()
        }
    }

    @Test
    fun installBlockerSurfacesGuidanceAndPreventsPrepare() {
        val backend =
            FakeBackend().apply {
                blocker = InstallBlocker.TRANSLOCATED
                checkResult = sampleAvailable()
            }
        val controller = newController(backendFactory = { _, _, _ -> backend })

        val status = controller.handleStatus().toDeveloperSnapshot().updateCheck
        assertTrue(status.updateAvailable)
        assertTrue(status.detail.contains("Applications"))

        val blocked = controller.handleInstall("").toDeveloperSnapshot().updateCheck
        assertEquals(SharedSettingsUpdateTransactionState.Failed, blocked.transactionState)
        assertEquals("desktop_update_blocked_translocated", blocked.errorCode)
        assertTrue(blocked.detail.contains("Applications"))
        assertEquals(0, backend.prepareCalls.get())
    }

    @Test
    fun prepareFailureMarksProgressFailedAndAllowsRetry() {
        val failFirst = AtomicBoolean(true)
        val backend =
            FakeBackend().apply {
                checkResult = sampleAvailable()
                prepareHandler = { available, listener ->
                    listener.onProgress(PrepareProgress(PreparePhase.DOWNLOADING, 100L, 1_000L))
                    if (failFirst.getAndSet(false)) {
                        throw IntegrityException("sha256 mismatch")
                    }
                    samplePrepared(newTempDir("staged-retry"), available.release.version, available.release.versionCode)
                        .also { preparedOnDisk = it }
                }
            }
        val controller = newController(backendFactory = { _, _, _ -> backend })

        val firstAttempt = controller.handleInstall("").toDeveloperSnapshot().updateCheck
        val firstToken = firstAttempt.downloadProgressToken
        assertTrue(firstToken.isNotBlank())

        val failedProgress = assertNotNull(controller.handleDownloadProgress(firstToken).toSharedUpdateDownloadProgress())
        assertEquals("failed", failedProgress.phase)

        val failedStatus = controller.handleStatus().toDeveloperSnapshot().updateCheck
        assertEquals(SharedSettingsUpdateTransactionState.Failed, failedStatus.transactionState)
        assertTrue(failedStatus.transactionRetryable)
        assertEquals("settings_hands_update_integrity_failed", failedStatus.errorCode)

        // Retry succeeds and transitions to ready_to_restart.
        val retryAttempt = controller.handleInstall("").toDeveloperSnapshot().updateCheck
        assertNotEquals(firstToken, retryAttempt.downloadProgressToken)
        val readyStatus = controller.handleStatus().toDeveloperSnapshot().updateCheck
        assertEquals(SharedSettingsUpdateTransactionState.ReadyToRestart, readyStatus.transactionState)
    }

    @Test
    fun setChannelPersistsResetsCacheAndRejectsInvalidSlug() {
        val channelsCreated = mutableListOf<String>()
        val controller =
            newController(
                backendFactory = { root, channel, _ ->
                    channelsCreated += channel
                    FakeBackend(channel = channel, installRoot = root)
                },
            )

        assertEquals("main", controller.developerPayload().toDeveloperSnapshot().updateCheck.updateChannel)
        val switched = controller.handleSetChannel("preview").toDeveloperSnapshot().updateCheck
        assertEquals("preview", switched.updateChannel)
        assertTrue(switched.updateChannelSwitchSupported)
        assertEquals(listOf("main", "preview"), channelsCreated)

        val invalid = controller.handleSetChannel("Not Valid!")
        assertEquals("error", invalid["status"]?.jsonPrimitive?.content)
        assertEquals("settings_hands_update_channel_invalid", invalid["code"]?.jsonPrimitive?.content)
    }

    @Test
    fun checkErrorReturnsStructuredBridgeErrorPayload() {
        val backend =
            FakeBackend().apply {
                checkException = HandsUpdateException("network down")
            }
        val controller = newController(backendFactory = { _, _, _ -> backend })

        val response = controller.handleStatus()
        assertEquals("error", response["status"]?.jsonPrimitive?.content)
        assertEquals("settings_hands_update_check_failed", response["code"]?.jsonPrimitive?.content)
        assertEquals("network down", (response["message"] as? JsonPrimitive)?.content)
    }
}
