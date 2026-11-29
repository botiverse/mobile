package build.raft.app.desktop

import build.hands.desktop.HandsDesktopUpdater
import build.hands.desktop.HandsUpdateException
import build.hands.desktop.HttpStatusException
import build.hands.desktop.InstallBlockedException
import build.hands.desktop.InstallBlocker
import build.hands.desktop.InstallOutcome
import build.hands.desktop.InstallResult
import build.hands.desktop.IntegrityException
import build.hands.desktop.PreparePhase
import build.hands.desktop.PrepareProgress
import build.hands.desktop.PreparedUpdate
import build.hands.desktop.ProgressListener
import build.hands.desktop.UpdateCheck
import build.raft.app.data.RaftAppUpdates
import build.raft.app.data.RaftDesktopPaths
import build.raft.app.data.RaftServicesPrivacyGate
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedSettingsApiEnvironmentOption
import build.raft.app.data.SharedSettingsUpdateCheckSnapshot
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.data.raftDesktopAppScopeKeyValueStore
import build.raft.app.toRaftJsonString
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Hands auto-updater for packaged Raft Desktop builds (`raft-desktop-compose`, #wg-mobile-sync:#222).
 *
 * Bridges [HandsDesktopUpdater] to the shared `settingsCapability` actions (`loadAbout`,
 * `loadDeveloper`, `handsUpdateStatus`, `handsUpdateCheck`, `handsUpdateInstall`,
 * `handsDownloadProgress`, `setHandsUpdateChannel`) so Home's update banner, Settings > About,
 * App Update page, and the signed-out banner work natively on desktop without duplicating UI.
 */
object RaftDesktopUpdater {
    internal const val DEFAULT_APP_SLUG = "raft-desktop-compose"
    internal const val DEFAULT_API_ORIGIN = "https://hands.build"
    internal const val DEFAULT_CHANNEL = "main"

    internal const val PROP_APP_SLUG = "raft.desktop.handsAppSlug"
    internal const val PROP_API_ORIGIN = "raft.desktop.handsApiOrigin"
    internal const val PROP_CHANNEL = "raft.desktop.handsChannel"
    internal const val PROP_INSTALL_ROOT = "raft.desktop.installRoot"
    internal const val PROP_VERSION = "raft.desktop.version"
    internal const val PROP_BUILD = "raft.desktop.build"

    private val exitApplicationCallback = AtomicReference<(() -> Unit)?>(null)
    private val launchConfirmed = AtomicBoolean(false)

    private val ioExecutor: Executor =
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "RaftDesktopUpdater").apply { isDaemon = true }
        }

    private val controller: RaftDesktopUpdateController by lazy { createDefaultController() }

    /** Registers the Compose Desktop `application { exitApplication() }` handle for post-swap exit. */
    fun registerExitApplication(exit: () -> Unit) {
        exitApplicationCallback.set(exit)
    }

    /**
     * Confirms launch health with the Hands swap helper once the first window is shown (must run
     * within 60 s of relaunch after an update, otherwise the helper rolls back). Also surfaces any
     * already-staged update in [RaftAppUpdates.coordinator] so banners appear immediately.
     */
    fun confirmLaunchOnFirstWindow() {
        if (!launchConfirmed.compareAndSet(false, true)) return
        controller.confirmLaunchOnFirstWindow()
    }

    fun aboutPayload(): JsonObject = controller.aboutPayload()

    fun developerPayload(feedback: String? = null): JsonObject =
        controller.developerPayload(feedback = feedback)

    fun handleUpdateAction(
        action: String,
        command: JsonObject,
        callback: ((String?) -> Unit)?,
    ) {
        ioExecutor.execute {
            val response =
                runCatching {
                    when (action) {
                        "handsDownloadProgress" ->
                            controller.handleDownloadProgress(command.string("token"))
                        "handsUpdateStatus" -> controller.handleStatus()
                        "handsUpdateCheck" -> controller.handleCheck()
                        "handsUpdateInstall" ->
                            controller.handleInstall(command.string("token"))
                        "setHandsUpdateChannel" ->
                            controller.handleSetChannel(command.string("channel"))
                        else ->
                            JsonObject(
                                mapOf(
                                    "status" to JsonPrimitive("error"),
                                    "code" to JsonPrimitive("settings_hands_update_unknown_action"),
                                ),
                            )
                    }
                }.getOrElse { throwable ->
                    log("desktop updater action=$action failed: ${throwable.javaClass.simpleName}: ${throwable.message}")
                    errorPayload(
                        code = "settings_hands_update_failed",
                        message = throwable.message ?: throwable.javaClass.simpleName,
                    )
                }
            callback?.invoke(response.toRaftJsonString())
        }
    }

    private fun createDefaultController(): RaftDesktopUpdateController {
        val versionName = System.getProperty(PROP_VERSION)?.trim().orEmpty().ifBlank { "1.0.0" }
        val versionCode = System.getProperty(PROP_BUILD)?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val appSlug = System.getProperty(PROP_APP_SLUG)?.trim().orEmpty().ifBlank { DEFAULT_APP_SLUG }
        val apiOrigin = System.getProperty(PROP_API_ORIGIN)?.trim().orEmpty().ifBlank { DEFAULT_API_ORIGIN }
        val defaultChannel = normalizeHandsChannel(System.getProperty(PROP_CHANNEL)) ?: DEFAULT_CHANNEL
        val installRoot =
            resolveDesktopInstallRoot(
                explicitRoot = System.getProperty(PROP_INSTALL_ROOT),
                jpackageAppPath = System.getProperty("jpackage.app-path"),
                processCommand = runCatching { ProcessHandle.current().info().command().orElse(null) }.getOrNull(),
                osName = System.getProperty("os.name").orEmpty(),
            )
        val dataDir = RaftDesktopPaths.dataDir
        val stateDir = File(dataDir, "hands-updates").toPath().toAbsolutePath().normalize()
        val deviceIdFile = File(dataDir, "hands-device-id")
        val channelFile = File(dataDir, "hands-channel")
        return RaftDesktopUpdateController(
            versionName = versionName,
            versionCode = versionCode,
            appSlug = appSlug,
            defaultChannel = defaultChannel,
            installRoot = installRoot,
            deviceIdFile = deviceIdFile,
            channelFile = channelFile,
            backendFactory = { root, channel, deviceId ->
                createHandsDesktopBackend(
                    appSlug = appSlug,
                    apiOrigin = apiOrigin,
                    channel = channel,
                    currentVersionCode = versionCode,
                    installRoot = root,
                    stateDir = stateDir,
                    deviceId = deviceId,
                )
            },
            developerEnvironmentProvider = { readDesktopDeveloperEnvironment() },
            allowsAutomaticCheck = { RaftServicesPrivacyGate.allowsAutomatic() },
            publishSnapshot = { snapshot -> RaftAppUpdates.coordinator.publishSnapshot(snapshot) },
            onRequestExitApplication = {
                ioExecutor.execute {
                    runCatching { Thread.sleep(EXIT_HANDOFF_DELAY_MS) }
                    val exit = exitApplicationCallback.get()
                    if (exit != null) {
                        SwingUtilities.invokeLater {
                            runCatching(exit).onFailure { Runtime.getRuntime().exit(0) }
                        }
                    } else {
                        Runtime.getRuntime().exit(0)
                    }
                }
            },
            executor = ioExecutor,
        )
    }

    private fun readDesktopDeveloperEnvironment(): DesktopDeveloperEnvironment {
        val store = SharedApiEnvironmentStore(raftDesktopAppScopeKeyValueStore(SharedApiEnvironmentStore.Namespace))
        val current = store.current()
        return DesktopDeveloperEnvironment(
            current = current,
            options = SharedApiEnvironmentStore.predefined,
        )
    }

    private fun createHandsDesktopBackend(
        appSlug: String,
        apiOrigin: String,
        channel: String,
        currentVersionCode: Long,
        installRoot: Path,
        stateDir: Path,
        deviceId: String,
    ): RaftDesktopUpdaterBackend? =
        runCatching {
            val updater =
                HandsDesktopUpdater(
                    appSlug = appSlug,
                    apiOrigin = apiOrigin,
                    channel = channel,
                    target = HandsDesktopUpdater.detectTarget(),
                    currentVersionCode = currentVersionCode,
                    installRoot = installRoot,
                    stateDir = stateDir,
                    deviceId = deviceId,
                )
            HandsDesktopUpdaterBackend(updater)
        }.onFailure { throwable ->
            log("desktop updater unavailable for installRoot=$installRoot: ${throwable.javaClass.simpleName}: ${throwable.message}")
        }.getOrNull()

    private const val EXIT_HANDOFF_DELAY_MS = 150L
}

internal data class DesktopDeveloperEnvironment(
    val current: SharedSettingsApiEnvironmentOption,
    val options: List<SharedSettingsApiEnvironmentOption>,
)

internal interface RaftDesktopUpdaterBackend {
    val channel: String
    val target: String
    val installRoot: Path

    fun installBlocker(): InstallBlocker?

    fun checkForUpdate(): UpdateCheck

    fun prepare(update: UpdateCheck.Available, listener: ProgressListener): PreparedUpdate

    fun loadPrepared(): PreparedUpdate?

    fun installAndRestart(prepared: PreparedUpdate)

    fun markLaunchSucceeded()

    fun lastInstallResult(): InstallResult?
}

private class HandsDesktopUpdaterBackend(
    private val delegate: HandsDesktopUpdater,
) : RaftDesktopUpdaterBackend {
    override val channel: String get() = delegate.channel
    override val target: String get() = delegate.target
    override val installRoot: Path get() = delegate.installRoot

    override fun installBlocker(): InstallBlocker? = delegate.installBlocker()

    override fun checkForUpdate(): UpdateCheck = delegate.checkForUpdate()

    override fun prepare(update: UpdateCheck.Available, listener: ProgressListener): PreparedUpdate =
        delegate.prepare(update, listener)

    override fun loadPrepared(): PreparedUpdate? = delegate.loadPrepared()

    override fun installAndRestart(prepared: PreparedUpdate) {
        delegate.installAndRestart(prepared)
    }

    override fun markLaunchSucceeded() {
        delegate.markLaunchSucceeded()
    }

    override fun lastInstallResult(): InstallResult? = delegate.lastInstallResult()
}

internal class RaftDesktopUpdateController(
    private val versionName: String,
    private val versionCode: Long,
    private val appSlug: String,
    private val defaultChannel: String,
    private val installRoot: Path?,
    private val deviceIdFile: File,
    private val channelFile: File,
    private val backendFactory: (installRoot: Path, channel: String, deviceId: String) -> RaftDesktopUpdaterBackend?,
    private val developerEnvironmentProvider: () -> DesktopDeveloperEnvironment,
    private val allowsAutomaticCheck: () -> Boolean,
    private val publishSnapshot: (SharedSettingsUpdateCheckSnapshot) -> Unit = {},
    private val onRequestExitApplication: () -> Unit,
    private val executor: Executor,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val osName: String = System.getProperty("os.name").orEmpty(),
    private val osArch: String = System.getProperty("os.arch").orEmpty(),
    private val javaVersion: String = System.getProperty("java.version").orEmpty(),
) {
    private val lock = Any()
    private val tokenCounter = AtomicLong(0L)
    private val progressByToken = ConcurrentHashMap<String, DesktopDownloadProgressState>()

    private var activeChannel: String = readPersistedChannel(channelFile, defaultChannel)
    private var cachedDeviceId: String? = null
    private var cachedBackend: RaftDesktopUpdaterBackend? = null
    private var cachedBackendChannel: String? = null

    private var lastCheckResult: CachedCheck? = null
    private var activePrepare: ActivePrepareState? = null
    private var lastFailure: PrepareFailureState? = null

    private data class CachedCheck(
        val channel: String,
        val checkedAtMs: Long,
        val result: UpdateCheck,
    )

    private data class ActivePrepareState(
        val token: String,
        val channel: String,
        val available: UpdateCheck.Available,
        @Volatile var phase: PreparePhase = PreparePhase.MANIFEST,
    )

    private data class PrepareFailureState(
        val channel: String,
        val targetVersionLabel: String,
        val targetVersionCode: Long,
        val errorCode: String,
        val detail: String,
    )

    private data class DesktopDownloadProgressState(
        val token: String,
        val phase: String,
        val downloadedBytes: Long,
        val totalBytes: Long?,
    )

    fun confirmLaunchOnFirstWindow() {
        executor.execute {
            val backend = resolveBackend() ?: return@execute
            runCatching {
                backend.markLaunchSucceeded()
                val lastResult = backend.lastInstallResult()
                if (lastResult != null) {
                    val outcome =
                        when (lastResult.outcome) {
                            InstallOutcome.INSTALLED -> "installed"
                            InstallOutcome.ROLLED_BACK -> "rolled_back"
                            InstallOutcome.ABORTED -> "aborted"
                        }
                    log("desktop updater launch confirmed: lastInstallResult=$outcome versionCode=${lastResult.versionCode}")
                } else {
                    log("desktop updater launch confirmed: installRoot=${backend.installRoot} channel=${backend.channel} version=$versionName ($versionCode)")
                }
                val prepared = backend.loadPrepared()?.takeIf { it.release.versionCode > versionCode }
                if (prepared != null) {
                    publishSnapshot(readyToRestartSharedSnapshot(prepared, backend.channel))
                }
            }.onFailure { throwable ->
                log("desktop updater launch confirmation failed: ${throwable.javaClass.simpleName}: ${throwable.message}")
            }
        }
    }

    fun aboutPayload(): JsonObject {
        val channel = currentChannel()
        val backend = resolveBackend()
        val sourceLabel =
            if (backend != null) {
                "Hands ($channel)"
            } else {
                "Development"
            }
        val platformLabel =
            listOf(osName.trim(), osArch.trim())
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .ifBlank { "Desktop" }
        return JsonObject(
            mapOf(
                "status" to JsonPrimitive("ok"),
                "appName" to JsonPrimitive("Raft"),
                "versionLabel" to JsonPrimitive(versionName),
                "versionCodeLabel" to JsonPrimitive(versionCode.toString()),
                "buildLabel" to JsonPrimitive(versionCode.toString()),
                "sourceLabel" to JsonPrimitive(sourceLabel),
                "packageName" to JsonPrimitive("build.raft.app.desktop"),
                "platformLabel" to JsonPrimitive(platformLabel),
                "sdkLabel" to JsonPrimitive(if (javaVersion.isNotBlank()) "JVM $javaVersion" else ""),
            ),
        )
    }

    fun developerPayload(feedback: String? = null): JsonObject {
        val updateFields = localSnapshotFields()
        return buildDeveloperJson(updateFields = updateFields, feedback = feedback)
    }

    fun handleStatus(): JsonObject {
        val backend = resolveBackend() ?: return buildDeveloperJson(disabledUpdateFields())
        val channel = backend.channel

        activePrepareSnapshotFields(channel)?.let { return buildDeveloperJson(it) }

        val prepared = runCatching { backend.loadPrepared() }.getOrNull()?.takeIf { it.release.versionCode > versionCode }
        if (prepared != null) {
            return buildDeveloperJson(readyToRestartFields(prepared, channel, backend.installBlocker()))
        }

        if (!allowsAutomaticCheck()) {
            log("desktop updater check skipped: action=handsUpdateStatus reason=privacy_mode")
            return buildDeveloperJson(statusWithoutCheckFields(channel))
        }

        return checkRemoteAndBuild(backend = backend, allowCache = true, startPrepare = false)
    }

    fun handleCheck(): JsonObject {
        val backend = resolveBackend() ?: return buildDeveloperJson(disabledUpdateFields())
        val channel = backend.channel

        activePrepareSnapshotFields(channel)?.let { return buildDeveloperJson(it) }

        val prepared = runCatching { backend.loadPrepared() }.getOrNull()?.takeIf { it.release.versionCode > versionCode }
        if (prepared != null) {
            return performInstallAndRestart(backend, prepared)
        }

        return checkRemoteAndBuild(backend = backend, allowCache = false, startPrepare = true)
    }

    fun handleInstall(token: String): JsonObject {
        val backend = resolveBackend() ?: return buildDeveloperJson(disabledUpdateFields())
        val channel = backend.channel

        val prepared = runCatching { backend.loadPrepared() }.getOrNull()?.takeIf { it.release.versionCode > versionCode }
        if (prepared != null) {
            return performInstallAndRestart(backend, prepared)
        }

        activePrepareSnapshotFields(channel)?.let { return buildDeveloperJson(it) }

        // Reuse a recent unexpired Available offer if we already checked on this channel.
        val cachedAvailable =
            synchronized(lock) {
                lastFailure = null
                val cached = lastCheckResult
                val available = cached?.result as? UpdateCheck.Available
                if (cached != null && cached.channel == channel && available != null &&
                    nowMillis() < available.expiresAtMillis - OFFER_EXPIRY_SAFETY_MS
                ) {
                    available
                } else {
                    null
                }
            }
        if (cachedAvailable != null) {
            return startPrepareOrReportBlocker(backend, cachedAvailable)
        }

        return checkRemoteAndBuild(backend = backend, allowCache = false, startPrepare = true)
    }

    fun handleDownloadProgress(token: String): JsonObject {
        val clean = token.trim()
        if (clean.isEmpty()) {
            return JsonObject(mapOf("status" to JsonPrimitive("unavailable")))
        }
        val state = progressByToken[clean] ?: return JsonObject(mapOf("status" to JsonPrimitive("unavailable")))
        return JsonObject(
            mapOf(
                "status" to JsonPrimitive("ok"),
                "token" to JsonPrimitive(state.token),
                "phase" to JsonPrimitive(state.phase),
                "downloadedBytes" to JsonPrimitive(state.downloadedBytes.coerceAtLeast(0L)),
                "totalBytes" to JsonPrimitive(state.totalBytes ?: -1L),
            ),
        )
    }

    fun handleSetChannel(rawChannel: String): JsonObject {
        val normalized = normalizeHandsChannel(rawChannel)
            ?: return errorPayload(
                code = "settings_hands_update_channel_invalid",
                message = "Invalid Hands update channel.",
            )
        synchronized(lock) {
            if (activePrepare != null) {
                return errorPayload(
                    code = "settings_hands_update_busy",
                    message = "Wait for the current update download to finish before changing channels.",
                )
            }
            if (!writePersistedChannel(channelFile, normalized)) {
                return errorPayload(
                    code = "settings_hands_update_channel_failed",
                    message = "Could not save the selected update channel.",
                )
            }
            activeChannel = normalized
            cachedBackend = null
            cachedBackendChannel = null
            lastCheckResult = null
            lastFailure = null
        }
        log("desktop updater channel switched to $normalized")
        return developerPayload(feedback = "Update channel set to $normalized.")
    }

    private fun checkRemoteAndBuild(
        backend: RaftDesktopUpdaterBackend,
        allowCache: Boolean,
        startPrepare: Boolean,
    ): JsonObject {
        val channel = backend.channel
        val now = nowMillis()
        val cached =
            if (allowCache) {
                synchronized(lock) {
                    lastCheckResult?.takeIf {
                        it.channel == channel && (now - it.checkedAtMs) < AUTO_CHECK_CACHE_TTL_MS
                    }
                }
            } else {
                null
            }

        val check =
            cached?.result ?: try {
                backend.checkForUpdate().also { result ->
                    synchronized(lock) {
                        lastCheckResult = CachedCheck(channel = channel, checkedAtMs = nowMillis(), result = result)
                        if (startPrepare) lastFailure = null
                    }
                    when (result) {
                        is UpdateCheck.NoUpdate ->
                            log("desktop updater check ok: slug=$appSlug channel=$channel target=${backend.target} current=$versionCode latest=${result.latestVersionCode ?: versionCode} available=false")
                        is UpdateCheck.Available ->
                            log("desktop updater check ok: slug=$appSlug channel=$channel target=${backend.target} current=$versionCode latest=${result.release.versionCode} (${result.release.version}) available=true")
                    }
                }
            } catch (e: HttpStatusException) {
                log("desktop updater check failed: http=${e.status} code=${e.code} message=${e.message}")
                return errorPayload(
                    code = e.code?.takeIf { it.isNotBlank() } ?: "settings_hands_update_http_${e.status}",
                    message = e.message ?: "Update check failed (HTTP ${e.status}).",
                )
            } catch (e: HandsUpdateException) {
                log("desktop updater check failed: ${e.javaClass.simpleName}: ${e.message}")
                return errorPayload(
                    code = "settings_hands_update_check_failed",
                    message = e.message ?: "Update check failed.",
                )
            }

        val checkedAtMs = cached?.checkedAtMs ?: nowMillis()
        return when (check) {
            is UpdateCheck.NoUpdate -> buildDeveloperJson(upToDateFields(check, channel, checkedAtMs))
            is UpdateCheck.Available ->
                if (startPrepare) {
                    startPrepareOrReportBlocker(backend, check)
                } else {
                    val failure =
                        synchronized(lock) {
                            lastFailure?.takeIf {
                                it.channel == channel && it.targetVersionCode == check.release.versionCode
                            }
                        }
                    if (failure != null) {
                        buildDeveloperJson(failedFields(failure, channel, check))
                    } else {
                        buildDeveloperJson(availableFields(check, channel, checkedAtMs, backend.installBlocker()))
                    }
                }
        }
    }

    private fun startPrepareOrReportBlocker(
        backend: RaftDesktopUpdaterBackend,
        available: UpdateCheck.Available,
    ): JsonObject {
        val channel = backend.channel
        val blocker = backend.installBlocker()
        if (blocker != null && blocker != InstallBlocker.MISSING) {
            val code = blockerErrorCode(blocker)
            val detail = blockerUserMessage(blocker)
            log("desktop updater install blocked: blocker=$blocker installRoot=${backend.installRoot}")
            return buildDeveloperJson(
                blockedFields(
                    available = available,
                    channel = channel,
                    errorCode = code,
                    detail = detail,
                ),
            )
        }

        val state =
            synchronized(lock) {
                activePrepare?.let { existing ->
                    return buildDeveloperJson(inProgressFields(existing))
                }
                lastFailure = null
                val token = "desktop-prepare-${tokenCounter.incrementAndGet()}"
                val created = ActivePrepareState(token = token, channel = channel, available = available)
                activePrepare = created
                progressByToken[token] =
                    DesktopDownloadProgressState(
                        token = token,
                        phase = "downloading",
                        downloadedBytes = 0L,
                        totalBytes = null,
                    )
                created
            }

        executor.execute {
            runPrepare(backend, state)
        }
        return buildDeveloperJson(inProgressFields(state))
    }

    private fun runPrepare(
        backend: RaftDesktopUpdaterBackend,
        state: ActivePrepareState,
    ) {
        val listener =
            ProgressListener { progress: PrepareProgress ->
                state.phase = progress.phase
                progressByToken[state.token] =
                    DesktopDownloadProgressState(
                        token = state.token,
                        phase = "downloading",
                        downloadedBytes = progress.doneBytes.coerceAtLeast(0L),
                        totalBytes = progress.totalBytes.takeIf { it > 0L },
                    )
            }
        try {
            val prepared = backend.prepare(state.available, listener)
            log(
                "desktop updater prepared: version=${prepared.release.version} (${prepared.release.versionCode}) " +
                    "reused=${prepared.reusedFiles} downloaded=${prepared.downloadedFiles} " +
                    "downloadedBytes=${prepared.downloadedBytes} fullArchive=${prepared.usedFullArchive}",
            )
            progressByToken[state.token] =
                DesktopDownloadProgressState(
                    token = state.token,
                    phase = "ready",
                    downloadedBytes = prepared.totalBytes.coerceAtLeast(prepared.downloadedBytes),
                    totalBytes = prepared.totalBytes.takeIf { it > 0L },
                )
            synchronized(lock) {
                if (activePrepare?.token == state.token) {
                    activePrepare = null
                }
                lastFailure = null
            }
            publishSnapshot(readyToRestartSharedSnapshot(prepared, state.channel))
        } catch (e: InstallBlockedException) {
            val code = blockerErrorCode(e.blocker)
            val detail = blockerUserMessage(e.blocker)
            recordPrepareFailure(state, code, detail, e)
        } catch (e: IntegrityException) {
            recordPrepareFailure(
                state = state,
                code = "settings_hands_update_integrity_failed",
                detail = e.message ?: "Downloaded update failed integrity verification.",
                cause = e,
            )
        } catch (e: Throwable) {
            recordPrepareFailure(
                state = state,
                code = "settings_hands_update_download_failed",
                detail = e.message ?: "Update download failed.",
                cause = e,
            )
        }
    }

    private fun recordPrepareFailure(
        state: ActivePrepareState,
        code: String,
        detail: String,
        cause: Throwable,
    ) {
        log("desktop updater prepare failed: token=${state.token} code=$code error=${cause.javaClass.simpleName}: ${cause.message}")
        val prior = progressByToken[state.token]
        progressByToken[state.token] =
            DesktopDownloadProgressState(
                token = state.token,
                phase = "failed",
                downloadedBytes = prior?.downloadedBytes ?: 0L,
                totalBytes = prior?.totalBytes,
            )
        synchronized(lock) {
            if (activePrepare?.token == state.token) {
                activePrepare = null
            }
            lastFailure =
                PrepareFailureState(
                    channel = state.channel,
                    targetVersionLabel = state.available.release.version,
                    targetVersionCode = state.available.release.versionCode,
                    errorCode = code,
                    detail = detail,
                )
        }
    }

    private fun performInstallAndRestart(
        backend: RaftDesktopUpdaterBackend,
        prepared: PreparedUpdate,
    ): JsonObject {
        val blocker = backend.installBlocker()
        if (blocker != null) {
            val code = blockerErrorCode(blocker)
            val detail = blockerUserMessage(blocker)
            log("desktop updater restart blocked: blocker=$blocker installRoot=${backend.installRoot}")
            return buildDeveloperJson(
                readyToRestartFields(prepared, backend.channel, blocker).toMutableMap().apply {
                    put("updateTransactionState", JsonPrimitive("failed"))
                    put("updateTransactionRetryable", JsonPrimitive(true))
                    put("updateCheckErrorCode", JsonPrimitive(code))
                    put("updateCheckDetail", JsonPrimitive(detail))
                },
            )
        }
        return try {
            backend.installAndRestart(prepared)
            log("desktop updater swap helper started: targetVersion=${prepared.release.version} (${prepared.release.versionCode}); exiting app")
            onRequestExitApplication()
            buildDeveloperJson(
                readyToRestartFields(prepared, backend.channel, blocker = null).toMutableMap().apply {
                    put("updateCheckStatusLabel", JsonPrimitive("Restarting..."))
                    put("updateCheckActionLabel", JsonPrimitive("Restarting..."))
                    put("updateCheckDetail", JsonPrimitive("Installing Raft ${prepared.release.version} and restarting..."))
                },
            )
        } catch (e: InstallBlockedException) {
            log("desktop updater swap helper blocked: blocker=${e.blocker} message=${e.message}")
            errorPayload(
                code = blockerErrorCode(e.blocker),
                message = blockerUserMessage(e.blocker),
            )
        } catch (e: HandsUpdateException) {
            log("desktop updater swap helper failed: ${e.javaClass.simpleName}: ${e.message}")
            errorPayload(
                code = "settings_hands_update_install_failed",
                message = e.message ?: "Could not start the update installer.",
            )
        }
    }

    private fun localSnapshotFields(): Map<String, JsonPrimitive> {
        val backend = resolveBackend() ?: return disabledUpdateFields()
        val channel = backend.channel
        activePrepareSnapshotFields(channel)?.let { return it }
        val prepared = runCatching { backend.loadPrepared() }.getOrNull()?.takeIf { it.release.versionCode > versionCode }
        if (prepared != null) {
            return readyToRestartFields(prepared, channel, backend.installBlocker())
        }
        val cached = synchronized(lock) { lastCheckResult?.takeIf { it.channel == channel } }
        if (cached != null) {
            return when (val r = cached.result) {
                is UpdateCheck.NoUpdate -> upToDateFields(r, channel, cached.checkedAtMs)
                is UpdateCheck.Available -> availableFields(r, channel, cached.checkedAtMs, backend.installBlocker())
            }
        }
        return statusWithoutCheckFields(channel)
    }

    private fun activePrepareSnapshotFields(channel: String): Map<String, JsonPrimitive>? {
        val current = synchronized(lock) { activePrepare?.takeIf { it.channel == channel } } ?: return null
        return inProgressFields(current)
    }

    private fun resolveBackend(): RaftDesktopUpdaterBackend? {
        val root = installRoot ?: return null
        val channel = currentChannel()
        return synchronized(lock) {
            if (cachedBackend != null && cachedBackendChannel == channel) {
                return@synchronized cachedBackend
            }
            val deviceId = cachedDeviceId ?: loadOrCreateDeviceId(deviceIdFile).also { cachedDeviceId = it }
            val created = backendFactory(root, channel, deviceId)
            cachedBackend = created
            cachedBackendChannel = channel
            created
        }
    }

    private fun currentChannel(): String = synchronized(lock) { activeChannel }

    private fun buildDeveloperJson(
        updateFields: Map<String, JsonPrimitive>,
        feedback: String? = null,
    ): JsonObject {
        val env = developerEnvironmentProvider()
        val optionsArray =
            JsonArray(
                env.options.map { option ->
                    JsonObject(
                        mapOf(
                            "key" to JsonPrimitive(option.key),
                            "label" to JsonPrimitive(option.label),
                            "apiBaseUrl" to JsonPrimitive(option.apiBaseUrl),
                            "socketBaseUrl" to JsonPrimitive(option.socketBaseUrl),
                            "webUrl" to JsonPrimitive(option.webUrl),
                        ),
                    )
                },
            )
        val fields = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        fields["status"] = JsonPrimitive("ok")
        fields["environmentKey"] = JsonPrimitive(env.current.key)
        fields["environmentLabel"] = JsonPrimitive(env.current.label)
        fields["apiBaseUrl"] = JsonPrimitive(env.current.apiBaseUrl)
        fields["socketBaseUrl"] = JsonPrimitive(env.current.socketBaseUrl)
        fields["webUrl"] = JsonPrimitive(env.current.webUrl)
        fields["options"] = optionsArray
        fields["feedback"] = JsonPrimitive(feedback.orEmpty())
        fields.putAll(updateFields)
        return JsonObject(fields)
    }

    private fun disabledUpdateFields(): Map<String, JsonPrimitive> =
        mapOf(
            "updateCheckSupported" to JsonPrimitive(false),
            "updateAvailable" to JsonPrimitive(false),
            "updateTransactionState" to JsonPrimitive("idle"),
            "updateTransactionTargetVersionCode" to JsonPrimitive(0L),
            "updateTransactionRetryable" to JsonPrimitive(false),
            "updateCheckStatusLabel" to JsonPrimitive("Disabled"),
            "updateCheckDetail" to JsonPrimitive("In-app updates are available only in installed Raft desktop builds."),
            "updateCheckActionLabel" to JsonPrimitive(""),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(versionName),
            "latestVersionCode" to JsonPrimitive(versionCode),
            "updateDownloadProgressToken" to JsonPrimitive(""),
            "updateChannel" to JsonPrimitive(currentChannel()),
            "updateChannelSwitchSupported" to JsonPrimitive(false),
        )

    private fun statusWithoutCheckFields(channel: String): Map<String, JsonPrimitive> =
        mapOf(
            "updateCheckSupported" to JsonPrimitive(true),
            "updateAvailable" to JsonPrimitive(false),
            "updateTransactionState" to JsonPrimitive("idle"),
            "updateTransactionTargetVersionCode" to JsonPrimitive(0L),
            "updateTransactionRetryable" to JsonPrimitive(false),
            "updateCheckStatusLabel" to JsonPrimitive("Check"),
            "updateCheckDetail" to JsonPrimitive("Check Hands channel $channel for a newer Raft desktop build."),
            "updateCheckActionLabel" to JsonPrimitive("Check"),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(versionName),
            "latestVersionCode" to JsonPrimitive(versionCode),
            "updateDownloadProgressToken" to JsonPrimitive(""),
            "updateChannel" to JsonPrimitive(channel),
            "updateChannelSwitchSupported" to JsonPrimitive(true),
        )

    private fun upToDateFields(
        check: UpdateCheck.NoUpdate,
        channel: String,
        checkedAtMs: Long,
    ): Map<String, JsonPrimitive> =
        mapOf(
            "updateCheckSupported" to JsonPrimitive(true),
            "updateAvailable" to JsonPrimitive(false),
            "updateTransactionState" to JsonPrimitive("idle"),
            "updateTransactionTargetVersionCode" to JsonPrimitive(0L),
            "updateTransactionRetryable" to JsonPrimitive(false),
            "updateCheckStatusLabel" to JsonPrimitive("Up to date"),
            "updateCheckDetail" to JsonPrimitive("Raft $versionName is up to date on channel $channel."),
            "updateCheckActionLabel" to JsonPrimitive("Check"),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(versionName),
            "latestVersionCode" to JsonPrimitive(check.latestVersionCode ?: versionCode),
            "updateDownloadProgressToken" to JsonPrimitive(""),
            "updateCheckedAtLabel" to JsonPrimitive(formatCheckedAt(checkedAtMs)),
            "updateChannel" to JsonPrimitive(channel),
            "updateChannelSwitchSupported" to JsonPrimitive(true),
        )

    private fun availableFields(
        available: UpdateCheck.Available,
        channel: String,
        checkedAtMs: Long,
        blocker: InstallBlocker?,
    ): Map<String, JsonPrimitive> {
        val fullSize = available.fullArchive?.size ?: available.installer?.size ?: 0L
        val detail =
            if (blocker != null && blocker != InstallBlocker.MISSING) {
                blockerUserMessage(blocker)
            } else {
                "Raft ${available.release.version} is available on channel $channel."
            }
        return mapOf(
            "updateCheckSupported" to JsonPrimitive(true),
            "updateAvailable" to JsonPrimitive(true),
            "updateTransactionState" to JsonPrimitive("idle"),
            "updateTransactionTargetVersionCode" to JsonPrimitive(available.release.versionCode),
            "updateTransactionRetryable" to JsonPrimitive(true),
            "updateCheckStatusLabel" to JsonPrimitive("Update available"),
            "updateCheckDetail" to JsonPrimitive(detail),
            "updateCheckActionLabel" to JsonPrimitive("Download"),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(available.release.version),
            "latestVersionCode" to JsonPrimitive(available.release.versionCode),
            "updateDownloadUrl" to JsonPrimitive(available.installer?.url ?: available.fullArchive?.url.orEmpty()),
            "updateDownloadProgressToken" to JsonPrimitive(""),
            "updateDownloadSizesResolved" to JsonPrimitive(fullSize > 0L),
            "updateFullDownloadSizeBytes" to JsonPrimitive(fullSize.coerceAtLeast(0L)),
            "updatePatchDownloadSizeBytes" to JsonPrimitive(0L),
            "updateCheckedAtLabel" to JsonPrimitive(formatCheckedAt(checkedAtMs)),
            "updateForceUpdate" to JsonPrimitive(available.forceUpdate),
            "updateChannel" to JsonPrimitive(channel),
            "updateChannelSwitchSupported" to JsonPrimitive(true),
        )
    }

    private fun inProgressFields(state: ActivePrepareState): Map<String, JsonPrimitive> {
        val txState =
            when (state.phase) {
                PreparePhase.ASSEMBLING, PreparePhase.VERIFYING -> "patching"
                PreparePhase.MANIFEST, PreparePhase.COMPARING, PreparePhase.DOWNLOADING -> "downloading"
            }
        val statusLabel = if (txState == "patching") "Preparing" else "Downloading"
        val fullSize = state.available.fullArchive?.size ?: state.available.installer?.size ?: 0L
        return mapOf(
            "updateCheckSupported" to JsonPrimitive(true),
            "updateAvailable" to JsonPrimitive(true),
            "updateTransactionState" to JsonPrimitive(txState),
            "updateTransactionTargetVersionCode" to JsonPrimitive(state.available.release.versionCode),
            "updateTransactionRetryable" to JsonPrimitive(false),
            "updateCheckStatusLabel" to JsonPrimitive(statusLabel),
            "updateCheckDetail" to JsonPrimitive("$statusLabel Raft ${state.available.release.version}..."),
            "updateCheckActionLabel" to JsonPrimitive(statusLabel),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(state.available.release.version),
            "latestVersionCode" to JsonPrimitive(state.available.release.versionCode),
            "updateDownloadUrl" to JsonPrimitive(state.available.installer?.url ?: state.available.fullArchive?.url.orEmpty()),
            "updateDownloadProgressToken" to JsonPrimitive(state.token),
            "updateDownloadSizesResolved" to JsonPrimitive(fullSize > 0L),
            "updateFullDownloadSizeBytes" to JsonPrimitive(fullSize.coerceAtLeast(0L)),
            "updatePatchDownloadSizeBytes" to JsonPrimitive(0L),
            "updateForceUpdate" to JsonPrimitive(state.available.forceUpdate),
            "updateChannel" to JsonPrimitive(state.channel),
            "updateChannelSwitchSupported" to JsonPrimitive(true),
        )
    }

    private fun readyToRestartFields(
        prepared: PreparedUpdate,
        channel: String,
        blocker: InstallBlocker?,
    ): Map<String, JsonPrimitive> {
        val detail =
            if (blocker != null) {
                blockerUserMessage(blocker)
            } else {
                "Raft ${prepared.release.version} is ready. Restart to finish updating."
            }
        return mapOf(
            "updateCheckSupported" to JsonPrimitive(true),
            "updateAvailable" to JsonPrimitive(true),
            "updateTransactionState" to JsonPrimitive("ready_to_restart"),
            "updateTransactionTargetVersionCode" to JsonPrimitive(prepared.release.versionCode),
            "updateTransactionRetryable" to JsonPrimitive(true),
            "updateCheckStatusLabel" to JsonPrimitive("Restart to update"),
            "updateCheckDetail" to JsonPrimitive(detail),
            "updateCheckActionLabel" to JsonPrimitive("Restart to update"),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(prepared.release.version),
            "latestVersionCode" to JsonPrimitive(prepared.release.versionCode),
            "updateDownloadProgressToken" to JsonPrimitive(""),
            "updateForceUpdate" to JsonPrimitive(prepared.release.forceUpdate),
            "updateChannel" to JsonPrimitive(channel),
            "updateChannelSwitchSupported" to JsonPrimitive(true),
        )
    }

    private fun readyToRestartSharedSnapshot(
        prepared: PreparedUpdate,
        channel: String,
    ): SharedSettingsUpdateCheckSnapshot =
        SharedSettingsUpdateCheckSnapshot(
            supported = true,
            transactionState = SharedSettingsUpdateTransactionState.ReadyToRestart,
            transactionTargetVersionCode = prepared.release.versionCode,
            transactionRetryable = true,
            statusLabel = "Restart to update",
            detail = "Raft ${prepared.release.version} is ready. Restart to finish updating.",
            actionLabel = "Restart to update",
            updateAvailable = true,
            currentVersionLabel = versionName,
            currentVersionCode = versionCode,
            latestVersionLabel = prepared.release.version,
            latestVersionCode = prepared.release.versionCode,
            forceUpdate = prepared.release.forceUpdate,
            updateChannel = channel,
            updateChannelSwitchSupported = true,
        )

    private fun blockedFields(
        available: UpdateCheck.Available,
        channel: String,
        errorCode: String,
        detail: String,
    ): Map<String, JsonPrimitive> =
        mapOf(
            "updateCheckSupported" to JsonPrimitive(true),
            "updateAvailable" to JsonPrimitive(true),
            "updateTransactionState" to JsonPrimitive("failed"),
            "updateTransactionTargetVersionCode" to JsonPrimitive(available.release.versionCode),
            "updateTransactionRetryable" to JsonPrimitive(true),
            "updateCheckStatusLabel" to JsonPrimitive("Retry"),
            "updateCheckDetail" to JsonPrimitive(detail),
            "updateCheckActionLabel" to JsonPrimitive("Retry"),
            "updateCheckErrorCode" to JsonPrimitive(errorCode),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(available.release.version),
            "latestVersionCode" to JsonPrimitive(available.release.versionCode),
            "updateDownloadProgressToken" to JsonPrimitive(""),
            "updateForceUpdate" to JsonPrimitive(available.forceUpdate),
            "updateChannel" to JsonPrimitive(channel),
            "updateChannelSwitchSupported" to JsonPrimitive(true),
        )

    private fun failedFields(
        failure: PrepareFailureState,
        channel: String,
        available: UpdateCheck.Available,
    ): Map<String, JsonPrimitive> =
        mapOf(
            "updateCheckSupported" to JsonPrimitive(true),
            "updateAvailable" to JsonPrimitive(true),
            "updateTransactionState" to JsonPrimitive("failed"),
            "updateTransactionTargetVersionCode" to JsonPrimitive(failure.targetVersionCode),
            "updateTransactionRetryable" to JsonPrimitive(true),
            "updateCheckStatusLabel" to JsonPrimitive("Retry"),
            "updateCheckDetail" to JsonPrimitive(failure.detail),
            "updateCheckActionLabel" to JsonPrimitive("Retry"),
            "updateCheckErrorCode" to JsonPrimitive(failure.errorCode),
            "currentVersionLabel" to JsonPrimitive(versionName),
            "currentVersionCode" to JsonPrimitive(versionCode),
            "latestVersionLabel" to JsonPrimitive(failure.targetVersionLabel),
            "latestVersionCode" to JsonPrimitive(failure.targetVersionCode),
            "updateDownloadProgressToken" to JsonPrimitive(""),
            "updateForceUpdate" to JsonPrimitive(available.forceUpdate),
            "updateChannel" to JsonPrimitive(channel),
            "updateChannelSwitchSupported" to JsonPrimitive(true),
        )

    companion object {
        internal const val AUTO_CHECK_CACHE_TTL_MS = 60_000L
        private const val OFFER_EXPIRY_SAFETY_MS = 30_000L
        private val CHECKED_AT_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)

        private fun formatCheckedAt(epochMs: Long): String =
            CHECKED_AT_FORMATTER.format(Instant.ofEpochMilli(epochMs))
    }
}

private fun errorPayload(code: String, message: String): JsonObject =
    JsonObject(
        mapOf(
            "status" to JsonPrimitive("error"),
            "code" to JsonPrimitive(code),
            "message" to JsonPrimitive(message),
        ),
    )

/**
 * Resolves the packaged desktop install root (`/Applications/Raft.app` on macOS, or the install
 * directory on Linux/Windows), or returns `null` when running unpackaged (e.g. `./gradlew run`).
 */
internal fun resolveDesktopInstallRoot(
    explicitRoot: String?,
    jpackageAppPath: String?,
    processCommand: String?,
    osName: String,
): Path? {
    explicitRoot?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        return runCatching { Path.of(raw).toAbsolutePath().normalize() }.getOrNull()
    }
    val lowerOs = osName.lowercase()
    val isMac = lowerOs.contains("mac") || lowerOs.contains("darwin")
    val candidate = jpackageAppPath?.trim()?.takeIf { it.isNotEmpty() }
    if (isMac) {
        val fromAppPath = candidate?.let(::findEnclosingMacAppBundle)
        if (fromAppPath != null) return fromAppPath
        return processCommand?.trim()?.takeIf { it.isNotEmpty() }?.let(::findEnclosingMacAppBundle)
    }
    if (candidate != null) {
        val executable = runCatching { Path.of(candidate).toAbsolutePath().normalize() }.getOrNull() ?: return null
        val parent = executable.parent ?: return null
        return if (parent.fileName?.toString().equals("bin", ignoreCase = true)) {
            parent.parent ?: parent
        } else {
            parent
        }
    }
    return null
}

private fun findEnclosingMacAppBundle(pathString: String): Path? {
    var cursor = runCatching { Path.of(pathString).toAbsolutePath().normalize() }.getOrNull()
    while (cursor != null) {
        val name = cursor.fileName?.toString().orEmpty()
        if (name.endsWith(".app", ignoreCase = true)) {
            return cursor
        }
        cursor = cursor.parent
    }
    return null
}

private val HANDS_CHANNEL_PATTERN = Regex("^[a-z0-9][a-z0-9-]{0,31}$")

internal fun normalizeHandsChannel(raw: String?): String? {
    val clean = raw?.trim()?.lowercase().orEmpty()
    return clean.takeIf { HANDS_CHANNEL_PATTERN.matches(it) }
}

internal fun readPersistedChannel(file: File, defaultChannel: String): String {
    val persisted = runCatching { if (file.isFile) file.readText().trim() else null }.getOrNull()
    return normalizeHandsChannel(persisted) ?: normalizeHandsChannel(defaultChannel) ?: RaftDesktopUpdater.DEFAULT_CHANNEL
}

internal fun writePersistedChannel(file: File, channel: String): Boolean {
    val clean = normalizeHandsChannel(channel) ?: return false
    return runCatching {
        file.parentFile?.mkdirs()
        file.writeText(clean + "\n")
        true
    }.getOrDefault(false)
}

internal fun loadOrCreateDeviceId(file: File): String {
    val existing =
        runCatching { if (file.isFile) file.readText().trim() else "" }
            .getOrDefault("")
            .takeIf { it.length in 8..128 && it.all { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' } }
    if (existing != null) return existing
    val created = UUID.randomUUID().toString()
    runCatching {
        file.parentFile?.mkdirs()
        file.writeText(created + "\n")
        runCatching {
            Files.setPosixFilePermissions(
                file.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }
    return created
}

internal fun blockerErrorCode(blocker: InstallBlocker): String =
    when (blocker) {
        InstallBlocker.TRANSLOCATED -> "desktop_update_blocked_translocated"
        InstallBlocker.READ_ONLY_VOLUME -> "desktop_update_blocked_read_only_volume"
        InstallBlocker.NOT_WRITABLE -> "desktop_update_blocked_not_writable"
        InstallBlocker.MISSING -> "desktop_update_blocked_missing"
    }

internal fun blockerUserMessage(blocker: InstallBlocker): String =
    when (blocker) {
        InstallBlocker.TRANSLOCATED ->
            "Move Raft.app to Applications and reopen it before installing updates."
        InstallBlocker.READ_ONLY_VOLUME ->
            "Copy Raft.app from the disk image to Applications before installing updates."
        InstallBlocker.NOT_WRITABLE ->
            "Raft cannot update in place because its installation folder is not writable by this user."
        InstallBlocker.MISSING ->
            "The installed Raft application bundle could not be found."
    }
