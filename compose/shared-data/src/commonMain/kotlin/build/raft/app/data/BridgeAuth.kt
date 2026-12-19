package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.RaftBuildFlags
import build.raft.app.flushRaftPlatformDiagnosticsDownstream
import build.raft.app.flushRaftPlatformLogs
import build.raft.app.host.HostCapabilities
import build.raft.app.network.RaftAppIdentityRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMutationResult
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideSnapshot
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.optBoolean
import build.raft.app.optInt
import build.raft.app.optJsonArray
import build.raft.app.optJsonObject
import build.raft.app.optLong
import build.raft.app.optString
import build.raft.app.parseRaftJsonArray
import build.raft.app.parseRaftJsonObject
import build.raft.app.raftLogInfo
import build.raft.app.toRaftJsonString
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val bridgeAuthJson = Json { ignoreUnknownKeys = true }

/** Tag `BridgeModule.log` always wrote under, kept so host log rings keep matching. */
@RaftCoreInternalApi const val HOST_BRIDGE_LOG_TAG = "SlockKuikly"

@Serializable
private data class HandsUpdateBridgeErrorBody(
    val status: String? = null,
    val code: String? = null,
    val message: String? = null
)

class SettingsDiagnosticsFeedbackDraft(
    val message: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val bytes: ByteArray
)

class SettingsHandsFeedbackSubmission(
    val ticketId: String,
    val shareText: String
)

@RaftCoreInternalApi class BridgeSettingsPlatformCapabilities(
    private val host: HostCapabilities,
    private val copiedMessage: String,
    private val bridgeCallContext: CoroutineContext = EmptyCoroutineContext,
    private val feedbackVisualSubmission: SettingsHandsFeedbackSubmission? = null,
    private val openUrlHandler: ((String) -> Unit)? = null,
    private val diagnosticsFlush: suspend () -> Boolean = { flushRaftPlatformDiagnosticsDownstream() },
    /** Store installs' update check, used when the host has no in-app update (Play, App Store). */
    private val storeUpdates: () -> RaftStoreUpdateChecker? = { RaftStoreUpdates.checker },
    /** True while the minimum build gate blocks the app: no new-version notice next to it. */
    private val minBuildGateBlocking: () -> Boolean = { RaftMinBuildGate.decision.value is RaftMinBuildGateDecision.Block },
) : SharedSettingsPlatformCapabilities {
    fun bridgeCopyToClipboard(content: String) {
        host.copyToPasteboard(content)
        host.toast(copiedMessage)
    }

    fun tryBridgeCopyToClipboard(content: String): Boolean {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return false
        val copied = runCatching { host.copyToPasteboard(trimmed) }.isSuccess
        if (copied) runCatching { host.toast(copiedMessage) }
        return copied
    }

    fun bridgeToast(content: String) {
        host.toast(content)
    }

    fun openUrl(url: String) {
        openUrlHandler?.invoke(url) ?: host.openUrl(url)
    }

    fun openExternalUrl(url: String) {
        host.openUrl(url)
    }

    /** A page of Raft's own web app in a browser, never back into the app (HostLinkCapability.openUrlInBrowser). */
    fun openUrlInBrowser(url: String) {
        host.openUrlInBrowser(url)
    }

    fun log(message: String) {
        logBridge(message)
    }

    /** Same channel `BridgeModule.log` used: bridge-free platform log under the bridge tag. */
    private fun logBridge(message: String) {
        raftLogInfo(HOST_BRIDGE_LOG_TAG, message)
    }

    override suspend fun startMobileOAuthAccountLink(providerId: String): DataResult<Unit> {
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "mobileOAuthLink")
                    put("providerId", providerId)
                }
            )
        val status = response?.optString("status").orEmpty()
        return when (status) {
            "started", "ok" -> DataResult.Content(Unit)
            "unsupported" -> DataResult.Empty(EmptyReason.NoSettingsAvailable)
            else -> {
                val code = response?.optString("code").orEmpty().ifBlank { "settings_mobile_oauth_link_failed" }
                if (code == SECOND_FACTOR_STEP_UP_REQUIRED_CODE) {
                    return DataResult.Error(mobileOAuthLinkStepUpError(response))
                }
                val traceId = response?.optString("traceId")?.takeIf { it.isNotBlank() }
                DataResult.Error(ScreenError(code, retryable = true, traceId = traceId))
            }
        }
    }

    suspend fun startWebLogin(): DataResult<Unit> {
        val prep = settingsCapability(buildJsonObject { put("action", "appLoginPrepare") })
        val generation = prep?.optString("generation").orEmpty()
        val outcome = RaftAppLogin.startWithOutcome(generation, prep?.optString("codeVerifier").orEmpty(),
            prep?.optString("codeChallenge").orEmpty(), prep?.optString("returnUri").orEmpty())
        val url = outcome.url
            ?: return DataResult.Error(ScreenError("web_login_prepare_failed", retryable = true, traceId = outcome.errorTraceId))
        val result = settingsCapability(buildJsonObject {
            put("action", "appLoginOpen")
            put("authorizationUrl", url)
        })
        if (result?.optString("status") == "started") return DataResult.Content(Unit)
        RaftAppLogin.cancel(generation)
        return DataResult.Error(ScreenError("web_login_browser_failed", retryable = true, traceId = null))
    }

    override suspend fun pickAccountAvatarFile(): DataResult<PlatformFile> {
        val response = threadAttachmentUpload(channelId = "settings-account-avatar", imageOnly = true)
        val code = response?.optInt("code", 0) ?: 0
        if (code == 204) return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (code !in 200..299) {
            val errorCode = response?.optString("errorCode").orEmpty().ifBlank { "settings_account_avatar_picker_failed" }
            return DataResult.Error(ScreenError(errorCode, retryable = true))
        }
        val file = parseSharedThreadPickedPlatformFiles(response).firstOrNull()
            ?: return DataResult.Error(ScreenError("settings_account_avatar_picker_empty", retryable = true))
        return DataResult.Content(file)
    }

    override suspend fun pickServerAvatarFile(): DataResult<PlatformFile> {
        val response = threadAttachmentUpload(channelId = "settings-server-avatar", imageOnly = true)
        val code = response?.optInt("code", 0) ?: 0
        if (code == 204) return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (code !in 200..299) {
            val errorCode = response?.optString("errorCode").orEmpty().ifBlank { "settings_server_avatar_picker_failed" }
            return DataResult.Error(ScreenError(errorCode, retryable = true))
        }
        val file = parseSharedThreadPickedPlatformFiles(response).firstOrNull()
            ?: return DataResult.Error(ScreenError("settings_server_avatar_picker_empty", retryable = true))
        return DataResult.Content(file)
    }

    override suspend fun pickConnectedAppLogoFile(clientRecordId: String): DataResult<PlatformFile> {
        val response = threadAttachmentUpload(channelId = "settings-connected-app-logo-$clientRecordId", imageOnly = true)
        val code = response?.optInt("code", 0) ?: 0
        if (code == 204) return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (code !in 200..299) {
            val errorCode = response?.optString("errorCode").orEmpty().ifBlank { "settings_connected_app_logo_picker_failed" }
            return DataResult.Error(ScreenError(errorCode, retryable = true))
        }
        val file = parseSharedThreadPickedPlatformFiles(response).firstOrNull()
            ?: return DataResult.Error(ScreenError("settings_connected_app_logo_picker_empty", retryable = true))
        return DataResult.Content(file)
    }

    override suspend fun loadStorage(): DataResult<SharedSettingsStorageSnapshot> {
        val response = settingsCapability(buildJsonObject { put("action", "loadStorage") })
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_storage_unavailable" }))
        }
        return DataResult.Content(response.toStorageSnapshot())
    }

    override suspend fun clearStorage(target: String): DataResult<SharedSettingsStorageSnapshot> {
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "clearStorage")
                    put("target", target)
                }
            )
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_storage_clear_failed" }))
        }
        return DataResult.Content(response.toStorageSnapshot())
    }

    override suspend fun loadAbout(): DataResult<SharedSettingsAboutSnapshot> {
        val response = settingsCapability(buildJsonObject { put("action", "loadAbout") })
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_about_unavailable" }))
        }
        return DataResult.Content(
            SharedSettingsAboutSnapshot(
                appName = response.optString("appName").ifBlank { "Raft" },
                versionLabel = response.optString("versionLabel"),
                versionCodeLabel = response.optString("versionCodeLabel"),
                buildLabel = response.optString("buildLabel"),
                sourceLabel = response.optString("sourceLabel"),
                packageName = response.optString("packageName"),
                signedInUserLabel = response.optString("signedInUserLabel"),
                selectedServerLabel = response.optString("selectedServerLabel"),
                sessionStatusLabel = response.optString("sessionStatusLabel"),
                socketStatusLabel = response.optString("socketStatusLabel"),
                notificationStatusLabel = response.optString("notificationStatusLabel"),
                deviceLabel = response.optString("deviceLabel"),
                platformLabel = response.optString("platformLabel"),
                sdkLabel = response.optString("sdkLabel"),
                installTimeLabel = response.optString("installTimeLabel"),
                screenLabel = response.optString("screenLabel"),
                densityLabel = response.optString("densityLabel"),
                fontScaleLabel = response.optString("fontScaleLabel"),
                modelLabel = response.optString("modelLabel"),
                buildTime = response.optString("buildTime"),
                gitCommit = response.optString("gitCommit")
            )
        )
    }

    override suspend fun loadOpenSourceLicenses(): DataResult<SharedSettingsOpenSourceLicensesSnapshot> {
        val response = settingsCapability(buildJsonObject { put("action", "loadOpenSourceLicenses") })
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_open_source_licenses_unavailable" }))
        }
        val payload =
            response.optString("payloadJson")
                .takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { parseRaftJsonObject(raw) }.getOrNull() }
                ?: response
        val itemsJson = payload.optJsonArray("items")
        val items =
            buildList {
                if (itemsJson != null) {
                    for (index in 0 until itemsJson.size) {
                        val item = itemsJson.optJsonObject(index) ?: continue
                        val name = item.optString("name")
                        val displayName = item.optString("displayName")
                        val licenseName = item.optString("licenseName")
                        add(
                            SharedSettingsOpenSourceLicenseItem(
                                id = item.optString("id").ifBlank { "${item.optString("group")}:$name:${item.optString("version")}" },
                                group = item.optString("group"),
                                name = name,
                                version = item.optString("version"),
                                displayName = displayName.ifBlank { name },
                                licenseName = licenseName.ifBlank { "Unknown" },
                                licenseUrl = item.optString("licenseUrl"),
                                sourceUrl = item.optString("sourceUrl")
                            )
                        )
                    }
                }
            }
        return DataResult.Content(
            SharedSettingsOpenSourceLicensesSnapshot(
                schemaVersion = payload.optInt("schemaVersion", response.optInt("schemaVersion", 1)),
                variant = payload.optString("variant").ifBlank { response.optString("variant") },
                sourceConfiguration = payload.optString("sourceConfiguration").ifBlank { response.optString("sourceConfiguration") },
                items = items
            )
        )
    }

    override suspend fun loadDeveloper(): DataResult<SharedSettingsDeveloperSnapshot> {
        val response = settingsCapability(buildJsonObject { put("action", "loadDeveloper") })
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_developer_unavailable" }))
        }
        return DataResult.Content(response.toDeveloperSnapshot())
    }

    override suspend fun checkHandsUpdate(): DataResult<SharedSettingsDeveloperSnapshot> {
        val response = settingsCapability(buildJsonObject { put("action", "handsUpdateCheck") })
        val handsSupported =
            response != null && response.optString("status") == "ok" && response.optBoolean("updateCheckSupported", false)
        if (!handsSupported) {
            // A store install: the person asked, so ask the store now and open it when it has a newer build.
            val store = openStoreUpdate(force = true)
            if (store != null) {
                RaftAppUpdates.coordinator.publishSnapshot(store)
                val developer = loadDeveloper()
                if (developer is DataResult.Content) {
                    return DataResult.Content(
                        developer.data.copy(
                            updateCheck = store.preservingChannelMetadataFrom(developer.data.updateCheck)
                        )
                    )
                }
            }
        }
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_hands_update_check_failed" }))
        }
        val snapshot = response.toDeveloperSnapshot()
        RaftAppUpdates.coordinator.publishSnapshot(snapshot.updateCheck)
        return DataResult.Content(snapshot)
    }

    override suspend fun setHandsUpdateChannel(channel: String): DataResult<SharedSettingsDeveloperSnapshot> {
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "setHandsUpdateChannel")
                    put("channel", channel)
                }
            )
        if (response?.optString("status") != "ok") {
            return DataResult.Error(
                ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_hands_update_channel_failed" })
            )
        }
        val snapshot = response.toDeveloperSnapshot()
        RaftAppUpdates.coordinator.publishSnapshot(snapshot.updateCheck)
        return DataResult.Content(snapshot)
    }

    override suspend fun checkHandsUpdateStatus(): DataResult<SharedSettingsUpdateCheckSnapshot> {
        val hands = handsUpdateAction("handsUpdateStatus")
        val result =
            if (hands.isHandsUpdateSupported()) {
                hands
            } else {
                storeUpdateSnapshot(force = false)?.let { DataResult.Content(it) } ?: hands
            }
        if (result is DataResult.Content) {
            RaftAppUpdates.coordinator.publishSnapshot(result.data)
        }
        return result
    }

    /**
     * The store's answer as an update snapshot, or null when this install has no store channel
     * (Hands builds, sideloaded and TestFlight builds, desktop).
     */
    private suspend fun storeUpdateSnapshot(force: Boolean): SharedSettingsUpdateCheckSnapshot? {
        val checker = storeUpdates() ?: return null
        val answer = runCatchingPreservingCancellation { checker.answer(force) }.getOrNull() ?: return null
        val identity = RaftAppIdentityRegistry.current()
        return raftStoreUpdateCheckSnapshot(
            answer = answer,
            currentBuild = parseRaftBuildNumber(identity?.buildNumber),
            currentVersionLabel = identity?.version.orEmpty(),
            minBuildGateBlocking = runCatching { minBuildGateBlocking() }.getOrDefault(false),
            copy = raftStoreUpdateLocalizedCopy(),
        )
    }

    /** Update on a store install: open the store page when it has a newer build. */
    private suspend fun openStoreUpdate(force: Boolean): SharedSettingsUpdateCheckSnapshot? {
        val snapshot = storeUpdateSnapshot(force) ?: return null
        if (snapshot.updateAvailable && snapshot.downloadUrl.isNotBlank()) {
            logBridge("store_update_open channel=${snapshot.storeChannel} latest=${snapshot.latestVersionCode}")
            openExternalUrl(snapshot.downloadUrl)
        }
        return snapshot
    }

    private fun DataResult<SharedSettingsUpdateCheckSnapshot>.isHandsUpdateSupported(): Boolean =
        this is DataResult.Content && data.supported

    override suspend fun readHandsDownloadProgress(token: String): SharedUpdateDownloadProgress? {
        val response = settingsCapability(buildJsonObject {
            put("action", "handsDownloadProgress")
            put("token", token)
        })
        return response?.toSharedUpdateDownloadProgress()
    }

    override suspend fun installHandsUpdate(): DataResult<SharedSettingsUpdateCheckSnapshot> =
        installHandsUpdateForToken("")

    override suspend fun installHandsUpdateForToken(token: String): DataResult<SharedSettingsUpdateCheckSnapshot> {
        val hands = handsUpdateAction("handsUpdateInstall", token)
        val result =
            if (hands.isHandsUpdateSupported()) {
                hands
            } else {
                openStoreUpdate(force = false)?.let { DataResult.Content(it) } ?: hands
            }
        if (result is DataResult.Content) {
            RaftAppUpdates.coordinator.publishSnapshot(result.data)
        }
        return result
    }

    override suspend fun prefetchReleaseNotes(url: String): DataResult<Unit> {
        if (url.isBlank()) return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "prefetchReleaseNotes")
                    put("url", url)
                }
            )
        return when (response?.optString("status")) {
            "ok", "started" -> DataResult.Content(Unit)
            "unsupported" -> DataResult.Empty(EmptyReason.NoSettingsAvailable)
            else -> DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_release_notes_prefetch_failed" }))
        }
    }

    override suspend fun setApiEnvironment(environmentKey: String): DataResult<SharedSettingsDeveloperSnapshot> {
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "setApiEnvironment")
                    put("environmentKey", environmentKey)
                }
            )
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_developer_environment_failed" }))
        }
        return DataResult.Content(response.toDeveloperSnapshot())
    }

    override suspend fun saveApiEnvironment(request: SharedSettingsApiEnvironmentRequest): DataResult<SharedSettingsDeveloperSnapshot> {
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "setApiEnvironment")
                    put("environmentKey", request.key)
                    put("environmentLabel", request.label)
                    put("apiBaseUrl", request.apiBaseUrl)
                    put("socketBaseUrl", request.socketBaseUrl)
                    put("webUrl", request.webUrl)
                }
            )
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_developer_environment_failed" }))
        }
        return DataResult.Content(response.toDeveloperSnapshot())
    }

    override suspend fun onApiEnvironmentChanged(
        before: SharedSettingsApiEnvironmentOption,
        after: SharedSettingsApiEnvironmentOption
    ): DataResult<Unit> {
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "apiEnvironmentChanged")
                    put("beforeEnvironmentKey", before.key)
                    put("afterEnvironmentKey", after.key)
                    put("apiBaseUrl", after.apiBaseUrl)
                    put("socketBaseUrl", after.socketBaseUrl)
                    put("webUrl", after.webUrl)
                }
            )
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_developer_environment_hook_failed" }))
        }
        return DataResult.Content(Unit)
    }

    override suspend fun loadDiagnosticsHost(): DataResult<SharedSettingsDiagnosticsHostSnapshot> {
        val response = diagnosticsSettingsCapability("loadDiagnostics")
        if (response?.optString("status") != "ok") {
            return DataResult.Error(ScreenError(response?.optString("code").orEmpty().ifBlank { "settings_diagnostics_unavailable" }))
        }
        val parsed = response.toDiagnosticsHostSnapshot()
        if (parsed.featureFlagOverrides.isEmpty() && RaftBuildFlags.isDebugBuild) {
            ProcessDiagnosticFeatureFlagOverrides.registry.configureEntitlement(true)
            return DataResult.Content(
                parsed.copy(
                    featureFlagOverrides =
                        ProcessDiagnosticFeatureFlagOverrides.registry.snapshots().map { it.toSettingsSnapshot() }
                )
            )
        }
        return DataResult.Content(parsed)
    }

    /**
     * Copy / share the environment summary (version, build, source, platform, device, server,
     * socket). Hosts never put app run logs here: logs leave the device only with an explicit
     * Feedback submit, as the diagnostics attachment (product ruling 2026-11-17).
     */
    suspend fun copyDiagnostics(): Boolean =
        diagnosticsSettingsCapability("copyDiagnostics")?.optString("status") == "ok"

    suspend fun shareDiagnostics(): Boolean =
        diagnosticsSettingsCapability("shareDiagnostics")?.optString("status") == "ok"

    suspend fun clearDiagnostics(): Boolean =
        diagnosticsSettingsCapability("clearDiagnostics")?.optString("status") == "ok"

    override suspend fun setDiagnosticFeatureFlagOverride(key: String, mode: String): DataResult<Unit> {
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "setDiagnosticFeatureFlagOverride")
                    put("key", key)
                    put("mode", mode)
                }
            )
        if (response?.optString("status") != "ok") {
            val code = response?.optString("code").orEmpty()
            if (code == "settings_capability_unknown" && RaftBuildFlags.isDebugBuild) {
                ProcessDiagnosticFeatureFlagOverrides.registry.configureEntitlement(true)
                val parsedMode =
                    when (mode.trim()) {
                        "force_off" -> DiagnosticFeatureFlagOverrideMode.ForceOff
                        "force_on" -> DiagnosticFeatureFlagOverrideMode.ForceOn
                        "server" -> DiagnosticFeatureFlagOverrideMode.Server
                        else ->
                            return DataResult.Error(
                                ScreenError("diagnostic_feature_flag_override_mode_unknown", retryable = false)
                            )
                    }
                return when (val result = ProcessDiagnosticFeatureFlagOverrides.registry.setMode(key.trim(), parsedMode)) {
                    is DiagnosticFeatureFlagOverrideMutationResult.Applied -> DataResult.Content(Unit)
                    is DiagnosticFeatureFlagOverrideMutationResult.Rejected ->
                        DataResult.Error(ScreenError(result.code, retryable = false))
                }
            }
            return DataResult.Error(
                ScreenError(
                    code.ifBlank { "diagnostic_feature_flag_override_failed" },
                    retryable = false,
                )
            )
        }
        return DataResult.Content(Unit)
    }

    suspend fun sendFeedback(): Boolean =
        diagnosticsSettingsCapability("sendFeedback")?.optString("status") == "ok"

    suspend fun prepareDiagnosticsFeedback(): SettingsDiagnosticsFeedbackDraft? =
        diagnosticsSettingsCapability("prepareDiagnosticsFeedback")
            ?.toDiagnosticsFeedbackDraft()

    /** [capture]: take a photo with the camera (an image) instead of picking from the library. */
    suspend fun pickFeedbackAttachment(imageOnly: Boolean, capture: Boolean = false): DataResult<List<PlatformFile>> {
        val response =
            host.threadAttachmentUpload(
                channelId = "settings-hands-feedback",
                imageOnly = imageOnly || capture,
                capture = capture
            )
        val code = response?.optInt("code", 0) ?: 0
        if (code == 204) return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (code !in 200..299) {
            val errorCode = response?.optString("errorCode").orEmpty().ifBlank { "settings_feedback_picker_failed" }
            return DataResult.Error(ScreenError(errorCode, retryable = true))
        }
        val files = parseSharedThreadPickedPlatformFiles(response)
        if (files.isEmpty()) {
            return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        }
        return DataResult.Content(files)
    }

    suspend fun promoteFeedbackDraftAttachments(
        accountId: String,
        groupId: String,
        files: List<PlatformFile>,
        maxBytes: Long
    ): DataResult<List<PlatformFile>> {
        if (groupId.isBlank() || files.isEmpty() || files.size > 9 || maxBytes <= 0L) {
            return DataResult.Error(
                ScreenError("settings_feedback_attachment_promotion_invalid", retryable = false)
            )
        }
        val command =
            buildJsonObject {
                put("action", "promoteFeedbackDraftAttachments")
                put("accountId", accountId)
                put("groupId", groupId)
                put("maxBytes", maxBytes)
                put("files", files.toFeedbackDraftPromotionFilesJson())
            }
        val response = settingsCapability(command)
        if (response?.optString("status") != "ok") {
            return DataResult.Error(
                ScreenError(
                    response?.optString("code").orEmpty()
                        .ifBlank { "settings_feedback_attachment_promotion_failed" },
                    retryable = true
                )
            )
        }
        val promoted = parseSharedThreadPickedPlatformFiles(response)
        val valid =
            promoted.size == files.size &&
                promoted.zip(files).all { (actual, requested) ->
                    actual.id == requested.id &&
                        actual.fileName.isNotBlank() &&
                        !actual.fileRef.isNullOrBlank() &&
                        actual.source == "settings_feedback_draft" &&
                        actual.sizeBytes?.let { it in 1L..maxBytes } == true
                }
        return if (valid) {
            DataResult.Content(promoted)
        } else {
            try {
                discardFeedbackDraftAttachmentRefs(
                    accountId = accountId,
                    fileRefs = promoted.mapNotNull { it.fileRef?.takeIf(String::isNotBlank) }
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
            }
            DataResult.Error(
                ScreenError("settings_feedback_attachment_promotion_incomplete", retryable = true)
            )
        }
    }

    suspend fun discardFeedbackDraftAttachments(
        accountId: String,
        files: List<PlatformFile>
    ): Boolean {
        val fileRefs =
            files
                .filter { it.source == "settings_feedback_draft" }
                .mapNotNull { it.fileRef?.takeIf(String::isNotBlank) }
                .distinct()
        return discardFeedbackDraftAttachmentRefs(accountId, fileRefs)
    }

    private suspend fun discardFeedbackDraftAttachmentRefs(
        accountId: String,
        fileRefs: List<String>
    ): Boolean {
        val distinctRefs = fileRefs.filter(String::isNotBlank).distinct()
        if (distinctRefs.isEmpty()) return true
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "discardFeedbackDraftAttachments")
                    put("accountId", accountId)
                    put(
                        "fileRefs",
                        JsonArray(distinctRefs.map(::JsonPrimitive))
                    )
                }
            )
        return response?.optString("status") == "ok"
    }

    /**
     * The diagnostics archive for Settings feedback filed through the Raft server
     * ([SettingsFeedbackProxySubmitter]): the platform logs are flushed first, then the host
     * writes, presigns and uploads the ZIP. A failed flush still uploads what is on disk.
     */
    fun feedbackDiagnosticsUploader(): SettingsFeedbackDiagnosticsUploader {
        val uploader = HostSettingsFeedbackDiagnosticsUploader(host, ::logBridge)
        return SettingsFeedbackDiagnosticsUploader { accountId ->
            flushRaftPlatformLogs()
            if (!diagnosticsFlush()) logBridge("settings_feedback_diagnostics_flush_failed")
            onBridgeCallContext { uploader.upload(accountId) }
        }
    }

    /**
     * [flushDiagnostics] false (the account deletion request) sends the message without first
     * flushing the platform logs, so a flush failure can't block it. The host still decides
     * whether it attaches its diagnostics export; no bridge parameter turns that off.
     */
    suspend fun submitHandsFeedback(
        message: String,
        attachments: List<PlatformFile>,
        flushDiagnostics: Boolean = true
    ): DataResult<SettingsHandsFeedbackSubmission> {
        logBridge(
            "settings_hands_feedback_submit_start messageLength=${message.length} " +
                "attachmentCount=${attachments.size}"
        )
        feedbackVisualSubmission?.let { submission ->
            logBridge(
                "settings_hands_feedback_visual_submit_success attachmentCount=${attachments.size} " +
                    "ticket=${submission.ticketId.take(8)}"
            )
            return DataResult.Content(submission)
        }
        logBridge("settings_hands_feedback_bridge_request_prepared flushDiagnostics=$flushDiagnostics")
        if (flushDiagnostics) {
            flushRaftPlatformLogs()
            if (!diagnosticsFlush()) {
                return DataResult.Error(ScreenError("settings_diagnostics_flush_failed", retryable = true, traceId = null))
            }
        }
        val response =
            settingsCapability(
                buildJsonObject {
                    put("action", "submitFeedback")
                    put("message", message)
                    put("files", attachments.toFeedbackFilesJson())
                }
            )
        logBridge(
            "settings_hands_feedback_submit_response status=${response?.optString("status").orEmpty()} " +
                "code=${response?.optString("code").orEmpty()} " +
                "ticket=${response?.optString("ticketId").orEmpty().take(8)}"
        )
        return when (response?.optString("status")) {
            "ok" ->
                DataResult.Content(
                    SettingsHandsFeedbackSubmission(
                        ticketId = response.optString("ticketId"),
                        shareText = response.optString("shareText")
                    )
                )
            "unsupported" -> DataResult.Empty(EmptyReason.NoSettingsAvailable)
            else -> {
                val code = response?.optString("code").orEmpty()
                    .ifBlank { response?.optString("message").orEmpty() }
                    .ifBlank { "settings_feedback_submit_failed" }
                DataResult.Error(ScreenError(code, retryable = true, traceId = null))
            }
        }
    }

    override suspend fun loadSystemNotificationPermission(): SettingsMobileActionSnapshot? {
        val response = settingsCapability(buildJsonObject { put("action", "getNotificationPermissionStatus") })
            ?: return null
        return systemNotificationPermissionSnapshot(
            code = response.optString("code"),
            message = response.optString("message")
        )
    }

    /** The host's raw `getNotificationPermissionStatus` code (`permission_*`), or null without one. */
    suspend fun loadSystemNotificationPermissionCode(): String? =
        settingsCapability(buildJsonObject { put("action", "getNotificationPermissionStatus") })
            ?.optString("code")
            ?.takeIf(String::isNotBlank)

    suspend fun requestNotificationPermission(): SystemNotificationActionResult =
        systemNotificationAction("requestNotificationPermission")

    suspend fun openNotificationSettings(): SystemNotificationActionResult =
        systemNotificationAction("openNotificationSettings")

    suspend fun sendTestNotification(): SystemNotificationActionResult =
        systemNotificationAction("sendTestNotification")

    suspend fun postUnreadNotification(request: SystemUnreadNotificationRequest): SystemNotificationActionResult {
        val command =
            buildJsonObject {
                put("action", "postUnreadNotification")
                put("serverId", request.serverId)
                put("messageId", request.messageId)
                put("threadId", request.threadId)
                put("channelId", request.channelId.orEmpty())
                put("parentChannelId", request.parentChannelId.orEmpty())
                put("parentMessageId", request.parentMessageId.orEmpty())
                put("category", request.category.wireValue)
                put("title", request.title)
                put("body", request.body)
                put("notificationKey", request.notificationKey)
                // Lets the Android poster apply the device's push preview choice without message text.
                put("senderName", request.senderName.orEmpty())
                put("mentioned", request.mentioned)
            }
        val response = settingsCapability(command)
            ?: return SystemNotificationActionResult(SystemNotificationActionStatus.Unsupported, code = "settings_capability_missing")
        return response.toSystemNotificationActionResult()
    }

    private suspend fun handsUpdateAction(action: String, token: String = ""): DataResult<SharedSettingsUpdateCheckSnapshot> {
        val response = settingsCapability(buildJsonObject {
            put("action", action)
            put("token", token)
        })
        if (response?.optString("status") != "ok") {
            return DataResult.Error(handsUpdateBridgeError(response?.toRaftJsonString()))
        }
        return DataResult.Content(response.toDeveloperSnapshot().updateCheck)
    }

    private suspend fun settingsCapability(command: JsonObject): JsonObject? =
        onBridgeCallContext {
            host.settingsCapability(command)
        }

    private suspend fun diagnosticsSettingsCapability(action: String): JsonObject? {
        val command = buildJsonObject { put("action", action) }
        flushRaftPlatformLogs()
        if (!flushRaftPlatformDiagnosticsDownstream()) return null
        return settingsCapability(command)
    }

    private suspend fun threadAttachmentUpload(channelId: String, imageOnly: Boolean): JsonObject? =
        onBridgeCallContext {
            host.threadAttachmentUpload(channelId = channelId, imageOnly = imageOnly)
        }

    private suspend fun <T> onBridgeCallContext(block: suspend () -> T): T =
        if (bridgeCallContext == EmptyCoroutineContext) {
            block()
        } else {
            withContext(bridgeCallContext) {
                block()
            }
        }

    @OptIn(ExperimentalEncodingApi::class)
    private fun List<PlatformFile>.toFeedbackFilesJson(): JsonArray =
        buildJsonArray {
            take(3).forEach { file ->
                add(
                    buildJsonObject {
                        put("id", file.id)
                        put("fileName", file.fileName)
                        put("mimeType", file.mimeType.orEmpty())
                        put("sizeBytes", file.sizeBytes ?: file.bytes.size.toLong())
                        put("previewUri", file.previewUri.orEmpty())
                        put("fileRef", file.fileRef.orEmpty())
                        put("source", file.source)
                        if (file.bytes.isNotEmpty()) {
                            put("bodyBase64", Base64.encode(file.bytes))
                        }
                    }
                )
            }
        }

    private fun List<PlatformFile>.toFeedbackDraftPromotionFilesJson(): JsonArray =
        buildJsonArray {
            forEach { file ->
                add(
                    buildJsonObject {
                        put("id", file.id)
                        put("fileName", file.fileName)
                        put("mimeType", file.mimeType.orEmpty())
                        put("fileRef", file.fileRef.orEmpty())
                        put("previewUri", file.previewUri.orEmpty())
                    }
                )
            }
        }

    @OptIn(ExperimentalEncodingApi::class)
    private fun JsonObject.toDiagnosticsFeedbackDraft(): SettingsDiagnosticsFeedbackDraft? {
        if (optString("status") != "ok") return null
        val fileName = optString("fileName").ifBlank { "slock-feedback.txt" }
        val mimeType = optString("mimeType").ifBlank { "text/plain" }
        val bodyBase64 = optString("bodyBase64").takeIf { it.isNotBlank() } ?: return null
        val bytes = runCatching { Base64.decode(bodyBase64) }.getOrNull() ?: return null
        return SettingsDiagnosticsFeedbackDraft(
            message = optString("message").ifBlank { "## Raft feedback\n\n<!-- Describe what happened here. -->" },
            fileName = fileName,
            mimeType = mimeType,
            sizeBytes = optLong("sizeBytes", bytes.size.toLong()).takeIf { it > 0L } ?: bytes.size.toLong(),
            bytes = bytes
        )
    }

    private suspend fun systemNotificationAction(action: String): SystemNotificationActionResult {
        val response = settingsCapability(buildJsonObject { put("action", action) })
            ?: return SystemNotificationActionResult(SystemNotificationActionStatus.Unsupported, code = "settings_capability_missing")
        return response.toSystemNotificationActionResult()
    }

    private fun JsonObject.toSystemNotificationActionResult(): SystemNotificationActionResult {
        val status = optString("status")
        val code = optString("code").ifBlank { status.ifBlank { "unknown" } }
        return SystemNotificationActionResult(
            status =
                when {
                    status == "ok" -> SystemNotificationActionStatus.Ok
                    code == "permission_requested" -> SystemNotificationActionStatus.Requested
                    code == "permission_denied" -> SystemNotificationActionStatus.PermissionDenied
                    code == "notifications_disabled" -> SystemNotificationActionStatus.NotificationsDisabled
                    code == "channel_blocked" -> SystemNotificationActionStatus.ChannelBlocked
                    code == "unsupported" || code == "notification_unsupported" -> SystemNotificationActionStatus.Unsupported
                    else -> SystemNotificationActionStatus.Error
                },
            code = code,
            message = optString("message")
        )
    }
}

@RaftCoreInternalApi fun handsUpdateBridgeError(bodyText: String?): ScreenError {
    val body =
        bodyText
            ?.takeIf { it.isNotBlank() }
            ?.let { payload ->
                runCatching {
                    bridgeAuthJson.decodeFromString(HandsUpdateBridgeErrorBody.serializer(), payload)
                }.getOrNull()
            }
    return ScreenError(
        code = body?.code?.trim()?.takeIf { it.isNotBlank() } ?: "settings_hands_update_failed",
        serverMessage =
            body
                ?.takeIf { it.status == "error" }
                ?.message
                ?.trim()
                ?.takeIf { it.isNotBlank() }
    )
}

@RaftCoreInternalApi fun systemNotificationPermissionSnapshot(
    code: String,
    message: String
): SettingsMobileActionSnapshot? {
    val statusLabel =
        when (code) {
            "permission_authorized" -> "Allowed"
            "permission_provisional" -> "Provisional"
            "permission_ephemeral" -> "Allowed"
            "permission_denied" -> "Denied"
            "permission_not_determined" -> "Not requested"
            else -> return null
        }
    return SettingsMobileActionSnapshot(
        available = code != "permission_denied",
        statusLabel = statusLabel,
        detail = message.ifBlank { statusLabel }
    )
}

@RaftCoreInternalApi fun JsonObject.toStorageSnapshot(): SharedSettingsStorageSnapshot {
    // Android sends "rowsJson" (string bridge, #476); iOS still sends
    // structured "rows". Same dual-accept shape as entriesJson (#484).
    val rowsJson =
        optJsonArray("rows")
            ?: optString("rowsJson")
                .takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { parseRaftJsonArray(raw) }.getOrNull() }
    val rows =
        buildList {
            if (rowsJson != null) {
                for (index in 0 until rowsJson.size) {
                    val row = rowsJson.optJsonObject(index) ?: continue
                    add(
                        SharedSettingsStorageRow(
                            target = row.optString("target"),
                            title = row.optString("title"),
                            detail = row.optString("detail"),
                            sizeLabel = row.optString("sizeLabel").ifBlank { row.optString("size") },
                            clearEnabled = row.optBoolean("clearEnabled", false),
                            clearInProgress = row.optBoolean("clearInProgress", false),
                            sizeBytes = row.optLong("sizeBytes", -1L).takeIf { it >= 0L }
                        )
                    )
                }
            }
        }
    return SharedSettingsStorageSnapshot(
        totalSizeLabel = optString("totalSizeLabel").ifBlank { optString("totalSize") },
        rows = rows,
        feedback = optString("feedback").takeIf { it.isNotBlank() },
        totalSizeBytes = optLong("totalSizeBytes", -1L).takeIf { it >= 0L }
    )
}

@RaftCoreInternalApi fun JsonObject.toDeveloperSnapshot(): SharedSettingsDeveloperSnapshot {
    // Android sends "optionsJson" (string bridge, #476); iOS still
    // sends structured "options". Same dual-accept shape as entriesJson.
    val optionsJson =
        optJsonArray("options")
            ?: optString("optionsJson")
                .takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { parseRaftJsonArray(raw) }.getOrNull() }
    val options =
        buildList {
            if (optionsJson != null) {
                for (index in 0 until optionsJson.size) {
                    val option = optionsJson.optJsonObject(index) ?: continue
                    val key = option.optString("key")
                    if (key.isBlank()) continue
                    add(
                        SharedSettingsApiEnvironmentOption(
                            key = key,
                            label = option.optString("label").ifBlank { key },
                            apiBaseUrl = option.optString("apiBaseUrl"),
                            socketBaseUrl = option.optString("socketBaseUrl"),
                            webUrl = option.optString("webUrl")
                        )
                    )
                }
            }
        }
    val updateCheckSupported = optBoolean("updateCheckSupported", false)
    val platformEarlyAccessGuide = raftPlatformEarlyAccessGuide()
    return SharedSettingsDeveloperSnapshot(
        environmentKey = optString("environmentKey"),
        environmentLabel = optString("environmentLabel"),
        apiBaseUrl = optString("apiBaseUrl").ifBlank { RAFT_API_BASE_URL },
        socketBaseUrl = optString("socketBaseUrl").ifBlank { RAFT_SOCKET_BASE_URL },
        webUrl = optString("webUrl"),
        updateCheck =
            SharedSettingsUpdateCheckSnapshot(
                supported = updateCheckSupported,
                transactionState =
                    SharedSettingsUpdateTransactionState.fromWire(
                        optString("updateTransactionState")
                    ),
                transactionTargetVersionCode = optLong("updateTransactionTargetVersionCode", 0L),
                transactionTargetVersionLabel = optString("updateTransactionTargetVersionLabel"),
                transactionTargetChangelog = optString("updateTransactionTargetChangelog"),
                transactionRetryable = optBoolean("updateTransactionRetryable", false),
                statusLabel =
                    optString("updateCheckStatusLabel").ifBlank {
                        if (updateCheckSupported) "Check" else "Disabled"
                    },
                detail =
                    optString("updateCheckDetail").ifBlank {
                        if (updateCheckSupported) {
                            "Checks for a newer Android build and opens the installer when available."
                        } else {
                            "This build does not expose in-app update checks."
                        }
                    },
                actionLabel = optString("updateCheckActionLabel"),
                updateAvailable = optBoolean("updateAvailable", false),
                currentVersionLabel = optString("currentVersionLabel"),
                currentVersionCode = optLong("currentVersionCode", 0L),
                latestVersionLabel = optString("latestVersionLabel"),
                latestVersionCode = optLong("latestVersionCode", 0L),
                latestChangelog = optString("latestChangelog"),
                downloadUrl = optString("updateDownloadUrl"),
                downloadProgressToken = optString("updateDownloadProgressToken"),
                downloadSizesResolved = optBoolean("updateDownloadSizesResolved", false),
                fullDownloadSizeBytes = optLong("updateFullDownloadSizeBytes", 0L).coerceAtLeast(0L),
                patchDownloadSizeBytes = optLong("updatePatchDownloadSizeBytes", 0L).coerceAtLeast(0L),
                checkedAtLabel = optString("updateCheckedAtLabel"),
                errorCode = optString("updateCheckErrorCode"),
                forceUpdate = optBoolean("updateForceUpdate", false),
                updatePriority = optInt("updatePriority", 0),
                stalenessDays = optLong("updateStalenessDays", -1L).takeIf { it >= 0L }?.toInt(),
                updateChannel = optString("updateChannel"),
                updateChannelSwitchSupported = optBoolean("updateChannelSwitchSupported", false),
                earlyAccessGuideKind = optString("earlyAccessGuideKind").ifBlank { platformEarlyAccessGuide?.kind.orEmpty() },
                earlyAccessGuideUrl = optString("earlyAccessGuideUrl").ifBlank { platformEarlyAccessGuide?.url.orEmpty() }
            ),
        options = options.ifEmpty { sharedSettingsDefaultApiEnvironmentOptions() },
        feedback = optString("feedback").takeIf { it.isNotBlank() }
    )
}

@RaftCoreInternalApi fun JsonObject.toDiagnosticsHostSnapshot(): SharedSettingsDiagnosticsHostSnapshot {
    val entriesJson =
        optJsonArray("entries")
            ?: optString("entriesJson")
                .takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { parseRaftJsonArray(raw) }.getOrNull() }
    val entries =
        buildList {
            if (entriesJson != null) {
                for (index in 0 until entriesJson.size) {
                    val entry = entriesJson.optJsonObject(index) ?: continue
                    add(
                        SharedSettingsDiagnosticsEntry(
                            timestampLabel = entry.optString("timestampLabel"),
                            tag = entry.optString("tag"),
                            message = entry.optString("message")
                        )
                    )
                }
            }
        }
    val readStateJson =
        optString("readStateV1DiagnosticJson")
            .takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { parseRaftJsonObject(raw) }.getOrNull() }
    val featureFlagOverridesJson =
        optString("diagnosticFeatureFlagOverridesJson")
            .takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { parseRaftJsonArray(raw) }.getOrNull() }
    val featureFlagOverrides =
        buildList {
            if (featureFlagOverridesJson != null) {
                for (index in 0 until featureFlagOverridesJson.size) {
                    val json = featureFlagOverridesJson.optJsonObject(index) ?: continue
                    val key = json.optString("key").trim()
                    if (key.isBlank()) continue
                    add(
                        SharedSettingsDiagnosticFeatureFlagSnapshot(
                            key = key,
                            supported = json.optBoolean("supported", false),
                            scopeKind = json.optString("scopeKind").ifBlank { "unsupported" },
                            entitled = json.optBoolean("entitled", false),
                            clientOverride = json.optString("clientOverride").ifBlank { "Server" },
                            observedScope = json.optString("observedScope"),
                            boundScope = json.optString("boundScope"),
                            expiresAtMillis = json.optLong("expiresAtMillis", 0L).takeIf { it > 0L },
                            serverEffective = json.optNullableBoolean("serverEffective"),
                            finalEffective = json.optNullableBoolean("finalEffective"),
                            precedence = json.optString("precedence").ifBlank { "not_observed" },
                            exactScopeMatched = json.optBoolean("exactScopeMatched", false),
                            clearReason = json.optString("clearReason"),
                            evidence = json.optString("evidence"),
                        )
                    )
                }
            }
        }
    return SharedSettingsDiagnosticsHostSnapshot(
        entries = entries,
        readStateV1 =
            readStateJson?.let { json ->
                SharedSettingsReadStateV1DiagnosticSnapshot(
                    entitled = json.optBoolean("entitled", false),
                    clientOverride = json.optString("clientOverride").ifBlank { "Server" },
                    observedScope = json.optString("observedScope"),
                    boundScope = json.optString("boundScope"),
                    expiresAtMillis = json.optLong("expiresAtMillis", 0L).takeIf { it > 0L },
                    serverEffective = json.optNullableBoolean("serverEffective"),
                    finalEffective = json.optNullableBoolean("finalEffective"),
                    precedence = json.optString("precedence").ifBlank { "not_observed" },
                    exactScopeMatched = json.optBoolean("exactScopeMatched", false),
                    clearReason = json.optString("clearReason"),
                    selectedScope = json.optString("selectedScope"),
                    witnessGeneration = json.optLong("witnessGeneration", 0L).takeIf { it > 0L },
                    durableReadStateVersion = json.optLong("durableReadStateVersion", 0L).takeIf { it > 0L },
                    durableMaxReadSeq = json.optLong("durableMaxReadSeq", -1L).takeIf { it >= 0L },
                    latestAdjudication = json.optString("latestAdjudication"),
                    destinationPublication = json.optString("destinationPublication"),
                    barrierState = json.optString("barrierState"),
                    stalePublicationRejectedCount = json.optLong("stalePublicationRejectedCount", 0L),
                )
            } ?: SharedSettingsReadStateV1DiagnosticSnapshot(),
        featureFlagOverrides = featureFlagOverrides,
    )
}

private fun JsonObject.optNullableBoolean(key: String): Boolean? =
    when (optString(key).trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

@RaftCoreInternalApi fun CoroutineScope.kuiklyBridgeCallContext(): CoroutineContext =
    coroutineContext[ContinuationInterceptor] ?: EmptyCoroutineContext

@RaftCoreInternalApi interface SharedThreadNetworkApi {
    suspend fun channelMessages(
        threadId: String,
        limit: Int = 50,
        beforeSeq: Long? = null,
        afterSeq: Long? = null
    ): HomeNetworkResponse
    suspend fun messageSync(channelId: String, sinceSeq: Long, limit: Int = 50): HomeNetworkResponse

    /** Task #168 step 1: the gap catch-up's latest page (an uncursored `messages/channel/{id}`). */
    suspend fun gapCatchUpChannelMessages(threadId: String, limit: Int): HomeNetworkResponse =
        channelMessages(threadId = threadId, limit = limit)
    suspend fun messageContext(messageId: String, channelId: String? = null): HomeNetworkResponse
    suspend fun sendSticker(
        channelId: String,
        body: String,
        id: String,
        randomId: String,
        sticker: StickerRef? = null,
    ): HomeNetworkResponse =
        sendMessage(channelId, body, false, listOf(id), randomId)

    suspend fun sendMessage(
        channelId: String,
        body: String,
        asTask: Boolean = false,
        attachmentIds: List<String> = emptyList(),
        randomId: String? = null
    ): HomeNetworkResponse

    /** `POST v2/messages` with structured `mentions` ([ThreadSendMessageMention]); fakes may keep the plain send. */
    suspend fun sendMessageWithMentions(
        channelId: String,
        body: String,
        asTask: Boolean,
        attachmentIds: List<String>,
        randomId: String?,
        mentions: List<ThreadSendMessageMention>,
    ): HomeNetworkResponse =
        sendMessage(channelId = channelId, body = body, asTask = asTask, attachmentIds = attachmentIds, randomId = randomId)
    suspend fun executePendingMentionActions(action: String, resolutionIds: List<String>): HomeNetworkResponse
    suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String? = null
    ): HomeNetworkResponse
    /**
     * `GET /api/attachments/:id/url` with an optional `variant` (`"playback"` for video playback
     * renditions, #raft-architecture:#85 §4.5). Fakes that only implement the 3-arg overload
     * inherit it seamlessly.
     */
    suspend fun attachmentUrl(
        priority: DataRequestPriority,
        attachmentId: String,
        disposition: String?,
        variant: String?,
    ): HomeNetworkResponse = attachmentUrl(priority, attachmentId, disposition)
    /**
     * `POST /api/attachments/urls` batch inline URL resolution (#proj-mobile:#293, web
     * `inlineAttachmentUrlCache.ts`). Fakes that only implement [attachmentUrl] inherit 404,
     * which [RaftThreadApiClient] falls back from cleanly.
     */
    suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 404, bodyText = null)
    /** `POST /api/attachments/urls` with an optional `variant` (`"playback"`, #raft-architecture:#85 §4.5). */
    suspend fun attachmentUrls(
        priority: DataRequestPriority,
        attachmentIds: List<String>,
        variant: String?,
    ): HomeNetworkResponse = attachmentUrls(priority, attachmentIds)
    suspend fun attachmentHtmlPreviewUrl(attachmentId: String): HomeNetworkResponse
    suspend fun attachmentComments(attachmentId: String): HomeNetworkResponse
    suspend fun sendAttachmentComment(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor? = null
    ): HomeNetworkResponse

    /** `POST /attachments/:id/comments` with `attachmentIds` (slock#19510); fakes send the words alone when there are none. */
    suspend fun sendAttachmentCommentWithImages(
        attachmentId: String,
        body: String,
        anchor: ThreadAttachmentCommentAnchor?,
        attachmentIds: List<String>,
    ): HomeNetworkResponse =
        if (attachmentIds.isEmpty()) sendAttachmentComment(attachmentId, body, anchor) else HomeNetworkResponse(code = 404, bodyText = null)

    // Drafts of comments on an attachment (slock#19516). Fakes answer 404: a server without drafts.
    suspend fun attachmentCommentDrafts(attachmentId: String): HomeNetworkResponse = HomeNetworkResponse(code = 404, bodyText = null)
    suspend fun saveAttachmentCommentDraft(attachmentId: String, draftId: String?, bodyText: String): HomeNetworkResponse =
        HomeNetworkResponse(code = 404, bodyText = null)
    suspend fun deleteAttachmentCommentDraft(attachmentId: String, draftId: String): HomeNetworkResponse =
        HomeNetworkResponse(code = 404, bodyText = null)
    suspend fun sendAttachmentCommentDrafts(attachmentId: String, bodyText: String): HomeNetworkResponse =
        HomeNetworkResponse(code = 404, bodyText = null)
    suspend fun markChannelReadToSeq(channelId: String, seq: Long): HomeNetworkResponse
    suspend fun markChannelReadAll(channelId: String): HomeNetworkResponse
    suspend fun saveMessage(messageId: String): HomeNetworkResponse
    suspend fun unsaveMessage(messageId: String): HomeNetworkResponse
    suspend fun addReaction(messageId: String, emoji: String): HomeNetworkResponse
    suspend fun removeReaction(messageId: String, emoji: String): HomeNetworkResponse
    suspend fun createOrOpenThread(channelId: String, parentMessageId: String): HomeNetworkResponse
}

private fun DiagnosticFeatureFlagOverrideSnapshot.toSettingsSnapshot(): SharedSettingsDiagnosticFeatureFlagSnapshot =
    SharedSettingsDiagnosticFeatureFlagSnapshot(
        key = key,
        supported = supported,
        scopeKind = scopeKind?.name ?: "unsupported",
        entitled = entitled,
        clientOverride = mode.name,
        observedScope = observedScope?.let { "${it.environmentId}|${it.serverId}" }.orEmpty(),
        boundScope = boundScope?.let { "${it.environmentId}|${it.serverId}" }.orEmpty(),
        expiresAtMillis = expiresAtMillis,
        serverEffective = lastDecision?.serverEffective,
        finalEffective = lastDecision?.finalEffective,
        precedence = lastDecision?.precedence ?: "not_observed",
        exactScopeMatched = lastDecision?.exactScopeMatched == true,
        clearReason = clearReason.orEmpty(),
        evidence =
            listOfNotNull(
                evidence.latestAdjudication?.takeIf { it.isNotBlank() }?.let { "adjudication=$it" },
                evidence.destinationPublication?.takeIf { it.isNotBlank() }?.let { "pub=$it" },
            ).joinToString(" · "),
    )

private fun mobileOAuthLinkStepUpError(response: JsonObject?): ScreenError {
    val challenge =
        parseSharedMobileOAuthLinkStepUpChallenge(
            methods = response?.optString("methods"),
            message = response?.optString("message"),
        )
    return ScreenError(
        code = SECOND_FACTOR_STEP_UP_REQUIRED_CODE,
        retryable = false,
        serverMessage = challenge.serverMessage,
        serverCode = SECOND_FACTOR_STEP_UP_REQUIRED_CODE,
        secondFactorStepUp = challenge,
        traceId = response?.optString("traceId")?.takeIf { it.isNotBlank() },
    )
}
