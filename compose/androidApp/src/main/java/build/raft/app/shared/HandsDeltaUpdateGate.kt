package build.raft.app.shared

import android.content.Context
import build.hands.update.HandsUpdateOffer
import build.hands.update.HandsUpdateState
import build.hands.update.HandsUpdateStatus
import build.hands.update.INSTALL_PERMISSION_REQUIRED
import build.hands.update.models.UpdateCheckResponse
import build.raft.app.BuildConfig
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
import build.raft.app.data.RaftAppUpdatePermissionResumeRepository
import build.raft.app.data.RaftEarlyAccessFlagPolicy
import build.raft.app.data.RaftEarlyAccessPolicyHost
import build.raft.app.data.RaftEarlyAccessPolicyHostListener
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.data.normalizeMobileEarlyAccessChannelVariant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

internal const val HANDS_DELTA_ALPHA_APPLICATION_ID = "build.raft.app.alpha"
internal const val HANDS_DELTA_ALPHA_APP_SLUG = "raft-android-alpha-delta"
internal const val HANDS_DELTA_ALPHA_CHANNEL = "alpha-delta"
internal const val HANDS_DELTA_PRODUCTION_APPLICATION_ID = "build.raft.app"
internal const val HANDS_DELTA_PRODUCTION_APP_SLUG = "raft-android"
internal const val HANDS_DELTA_PREVIEW_APPLICATION_ID = HANDS_DELTA_PRODUCTION_APPLICATION_ID
internal const val HANDS_DELTA_PREVIEW_APP_SLUG = HANDS_DELTA_PRODUCTION_APP_SLUG
internal const val HANDS_DELTA_RELEASE_ALPHA_CHANNEL = "alpha"
internal const val HANDS_DELTA_BETA_CHANNEL = "beta"
internal const val HANDS_DELTA_PREVIEW_CHANNEL = "preview"
internal const val HANDS_DELTA_MAIN_CHANNEL = "main"
internal const val HANDS_OVERRIDE_EARLY_ACCESS = "early_access"
internal const val HANDS_UPDATE_MODE_ALPHA_DELTA = "alpha_delta"
internal const val HANDS_UPDATE_MODE_RELEASE_ALPHA_DELTA = "alpha_channel_delta"
internal const val HANDS_UPDATE_MODE_BETA_DELTA = "beta_channel_delta"
internal const val HANDS_UPDATE_MODE_PREVIEW_DELTA = "preview_delta"
internal const val HANDS_UPDATE_MODE_MAIN_DELTA = "main_delta"
internal const val HANDS_UPDATE_MODE_FULL_APK = "full_apk"
internal const val HANDS_DELTA_PROGRESS_TOKEN_PREFIX = "hands_sdk:"

private val HANDS_RELEASE_CHANNEL_SLUG_REGEX = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
private val HANDS_NON_RELEASE_CHANNELS = setOf("debug", "nightly", HANDS_DELTA_ALPHA_CHANNEL)

internal fun isValidHandsReleaseChannelSlug(channel: String): Boolean =
    channel.isNotEmpty() &&
        channel !in HANDS_NON_RELEASE_CHANNELS &&
        HANDS_RELEASE_CHANNEL_SLUG_REGEX.matches(channel)

/** The bridge's Hands update actions a person starts: Settings' Check for update, and Install. */
internal val HandsUpdateUserActions = setOf("handsUpdateCheck", "handsUpdateInstall")

/**
 * Whether a Hands update [action] may ask Hands now. A person's own Check for update / Install
 * always may; the automatic status check (`handsUpdateStatus`) only when every signed-in server
 * answers privacy mode off ([automaticAllowed], `RaftServicesPrivacyGate.allowsAutomatic`).
 */
internal fun handsUpdateRequestAllowed(action: String, automaticAllowed: Boolean): Boolean =
    action in HandsUpdateUserActions || automaticAllowed

internal fun handsApkUpdateDisabledResponse(): Map<String, Any> =
    mapOf(
        // The shared bridge parser treats every non-"ok" response as an
        // error.  This is a successful capability response whose payload
        // advertises that in-app APK updates are unavailable for Play.
        "status" to "ok",
        "code" to "hands_apk_update_disabled",
        "updateCheckSupported" to false,
        "updateAvailable" to false,
    )

internal data class HandsUpdateRoute(
    val mode: String,
    val appSlug: String,
    val channel: String,
    val deltaEnabled: Boolean
)

internal data class HandsUpdateDisplaySizes(
    val patchSizeBytes: Long? = null,
    val fullSizeBytes: Long? = null,
    val downloadSizeBytes: Long? = patchSizeBytes ?: fullSizeBytes,
)

internal fun HandsUpdateOffer.handsUpdateDisplaySizes(): HandsUpdateDisplaySizes {
    val patch = patchSizeBytes?.takeIf { it > 0L }
    val full = fullSizeBytes.takeIf { it > 0L }
    val download = downloadSizeBytes.takeIf { it > 0L } ?: patch ?: full
    return HandsUpdateDisplaySizes(
        patchSizeBytes = patch,
        fullSizeBytes = full,
        downloadSizeBytes = download,
    )
}

internal fun UpdateCheckResponse.handsUpdateDisplaySizes(deltaEnabled: Boolean): HandsUpdateDisplaySizes {
    if (requireUpdate() == null) return HandsUpdateDisplaySizes()
    val offeredPatch = patch
    val applicablePatchSize =
        offeredPatch?.size_bytes?.takeIf { size ->
            deltaEnabled &&
                current_version_code > 0L &&
                offeredPatch.from_version_code == current_version_code &&
                (offeredPatch.algorithm.startsWith("archive-patcher-v1") ||
                    offeredPatch.algorithm == "archive-patcher-zucchini-v1+xz") &&
                !offeredPatch.target_sha256.isNullOrBlank() &&
                size > 0L
        }
    val fullSize = asset?.size_bytes?.takeIf { it > 0L }
    return HandsUpdateDisplaySizes(
        patchSizeBytes = applicablePatchSize,
        fullSizeBytes = fullSize,
        downloadSizeBytes = applicablePatchSize ?: fullSize,
    )
}

/**
 * Retires the legacy `preview` channel (#proj-mobile:#370): any build configured for `preview`
 * normalizes to `main` at runtime so existing `preview` installs that upgrade to the final 1.31.0
 * transition release automatically follow `main` going forward.
 */
internal fun normalizeHandsReleaseChannel(channel: String): String {
    val trimmed = channel.trim().lowercase()
    return if (trimmed == HANDS_DELTA_PREVIEW_CHANNEL) HANDS_DELTA_MAIN_CHANNEL else trimmed
}

/**
 * Normalizes a persisted or user-requested runtime Early access override intent (#proj-mobile:#430).
 *
 * Persisted state captures user intent (`"main"` = opted out, `"early_access"` = opted in) rather
 * than hardcoding a single target channel so server feature-flag `variant` updates move opted-in
 * installs without a client release. Legacy 1.31.0 installs that stored `"alpha"` (or any valid
 * early-access channel slug such as `"beta"` or `"canary"`) normalize cleanly to `"early_access"`.
 */
internal fun normalizeHandsRuntimeOverrideChannel(overrideChannel: String?): String? {
    val normalized = overrideChannel?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        normalized == HANDS_DELTA_MAIN_CHANNEL -> HANDS_DELTA_MAIN_CHANNEL
        normalized == HANDS_OVERRIDE_EARLY_ACCESS -> HANDS_OVERRIDE_EARLY_ACCESS
        normalizeMobileEarlyAccessChannelVariant(normalized) != null -> HANDS_OVERRIDE_EARLY_ACCESS
        else -> null
    }
}

/**
 * Whether this build supports switching between Hands `main` and the server-configured Early
 * access channel at runtime without reinstalling: production direct-install release APKs
 * (`build.raft.app` / `raft-android`) only. Play builds, standalone `build.raft.app.alpha`,
 * debug, nightly, and connectedTest stay locked.
 */
internal fun handsRuntimeChannelSwitchSupported(
    apkUpdateEnabled: Boolean,
    buildApplicationId: String,
    runtimePackageName: String,
    defaultAppSlug: String,
    defaultChannel: String,
): Boolean =
    apkUpdateEnabled &&
        buildApplicationId == HANDS_DELTA_PRODUCTION_APPLICATION_ID &&
        runtimePackageName == HANDS_DELTA_PRODUCTION_APPLICATION_ID &&
        defaultAppSlug == HANDS_DELTA_PRODUCTION_APP_SLUG &&
        isValidHandsReleaseChannelSlug(defaultChannel.trim().lowercase())

internal fun resolveHandsEffectiveChannel(
    configuredChannel: String,
    overrideChannel: String?,
    switchSupported: Boolean,
    earlyAccessVisible: Boolean = false,
    earlyAccessDefaultOn: Boolean = false,
    earlyAccessChannel: String = DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL,
): String {
    val normalizedDefault = normalizeHandsReleaseChannel(configuredChannel)
    if (!switchSupported) return normalizedDefault
    if (!earlyAccessVisible) return normalizedDefault
    val targetChannel =
        normalizeMobileEarlyAccessChannelVariant(earlyAccessChannel) ?: DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
    return when (normalizeHandsRuntimeOverrideChannel(overrideChannel)) {
        HANDS_DELTA_MAIN_CHANNEL -> HANDS_DELTA_MAIN_CHANNEL
        HANDS_OVERRIDE_EARLY_ACCESS -> targetChannel
        else -> if (earlyAccessDefaultOn) targetChannel else normalizedDefault
    }
}

internal class RaftHandsUpdateChannelStore(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun readOverrideChannel(): String? =
        normalizeHandsRuntimeOverrideChannel(preferences.getString(KEY_OVERRIDE_CHANNEL, null))

    fun writeOverrideChannel(channel: String): String? {
        val normalized = normalizeHandsRuntimeOverrideChannel(channel) ?: return null
        preferences.edit().putString(KEY_OVERRIDE_CHANNEL, normalized).apply()
        return normalized
    }

    fun readServerPolicy(): RaftEarlyAccessFlagPolicy {
        val visible = preferences.getBoolean(KEY_SERVER_POLICY_VISIBLE, false)
        val defaultOn = visible && preferences.getBoolean(KEY_SERVER_POLICY_DEFAULT_ON, false)
        val channel =
            if (visible) {
                normalizeMobileEarlyAccessChannelVariant(
                    preferences.getString(KEY_SERVER_POLICY_CHANNEL, null)
                ) ?: DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
            } else {
                DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
            }
        return RaftEarlyAccessFlagPolicy(visible = visible, defaultOn = defaultOn, channel = channel)
    }

    fun writeServerPolicy(policy: RaftEarlyAccessFlagPolicy) {
        val visible = policy.visible
        val defaultOn = visible && policy.defaultOn
        val channel =
            normalizeMobileEarlyAccessChannelVariant(policy.channel) ?: DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
        preferences.edit()
            .putBoolean(KEY_SERVER_POLICY_VISIBLE, visible)
            .putBoolean(KEY_SERVER_POLICY_DEFAULT_ON, defaultOn)
            .putString(KEY_SERVER_POLICY_CHANNEL, channel)
            .apply()
    }

    fun clearAll() {
        preferences.edit()
            .remove(KEY_OVERRIDE_CHANNEL)
            .remove(KEY_SERVER_POLICY_VISIBLE)
            .remove(KEY_SERVER_POLICY_DEFAULT_ON)
            .remove(KEY_SERVER_POLICY_CHANNEL)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "raft_hands_update_channel"
        const val KEY_OVERRIDE_CHANNEL = "override_channel"
        const val KEY_SERVER_POLICY_VISIBLE = "server_policy_visible"
        const val KEY_SERVER_POLICY_DEFAULT_ON = "server_policy_default_on"
        const val KEY_SERVER_POLICY_CHANNEL = "server_policy_channel"
    }
}

internal fun installAndroidEarlyAccessPolicyHost(context: Context) {
    val appContext = context.applicationContext
    RaftEarlyAccessPolicyHost.listener =
        object : RaftEarlyAccessPolicyHostListener {
            override fun onPolicyChanged(policy: RaftEarlyAccessFlagPolicy) {
                val store = RaftHandsUpdateChannelStore(appContext)
                val previous = handsEffectiveReleaseChannelForRuntime(appContext)
                store.writeServerPolicy(policy)
                val next = handsEffectiveReleaseChannelForRuntime(appContext)
                if (previous != next) {
                    RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "early_access_policy_channel_changed previous=$previous next=$next " +
                            "visible=${policy.visible} defaultOn=${policy.defaultOn} channel=${policy.channel}"
                    )
                }
            }

            override fun onSignedOut() {
                val previous = handsEffectiveReleaseChannelForRuntime(appContext)
                RaftHandsUpdateChannelStore(appContext).clearAll()
                val next = handsEffectiveReleaseChannelForRuntime(appContext)
                if (previous != next) {
                    RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "early_access_policy_signed_out previous=$previous next=$next"
                    )
                }
            }
        }
}

internal fun handsRuntimeChannelSwitchSupportedForRuntime(context: Context): Boolean =
    handsRuntimeChannelSwitchSupported(
        apkUpdateEnabled = BuildConfig.HANDS_APK_UPDATE_ENABLED,
        buildApplicationId = BuildConfig.APPLICATION_ID,
        runtimePackageName = context.packageName,
        defaultAppSlug = BuildConfig.HANDS_APP_SLUG,
        defaultChannel = BuildConfig.HANDS_CHANNEL,
    )

internal fun handsEffectiveReleaseChannelForRuntime(context: Context): String {
    val switchSupported = handsRuntimeChannelSwitchSupportedForRuntime(context)
    val store = if (switchSupported) runCatching { RaftHandsUpdateChannelStore(context) }.getOrNull() else null
    val overrideChannel = store?.let { runCatching { it.readOverrideChannel() }.getOrNull() }
    val policy = store?.let { runCatching { it.readServerPolicy() }.getOrNull() } ?: RaftEarlyAccessFlagPolicy()
    return resolveHandsEffectiveChannel(
        configuredChannel = BuildConfig.HANDS_CHANNEL,
        overrideChannel = overrideChannel,
        switchSupported = switchSupported,
        earlyAccessVisible = policy.visible,
        earlyAccessDefaultOn = policy.defaultOn,
        earlyAccessChannel = policy.channel,
    )
}

internal fun handsUpdateRouteForRuntime(context: Context): HandsUpdateRoute {
    val switchSupported = handsRuntimeChannelSwitchSupportedForRuntime(context)
    val store = if (switchSupported) runCatching { RaftHandsUpdateChannelStore(context) }.getOrNull() else null
    val overrideChannel = store?.let { runCatching { it.readOverrideChannel() }.getOrNull() }
    val policy = store?.let { runCatching { it.readServerPolicy() }.getOrNull() } ?: RaftEarlyAccessFlagPolicy()
    val effectiveDeltaChannel =
        if (BuildConfig.HANDS_DELTA_APP_SLUG == HANDS_DELTA_PRODUCTION_APP_SLUG) {
            resolveHandsEffectiveChannel(
                configuredChannel = BuildConfig.HANDS_DELTA_CHANNEL,
                overrideChannel = overrideChannel,
                switchSupported = switchSupported,
                earlyAccessVisible = policy.visible,
                earlyAccessDefaultOn = policy.defaultOn,
                earlyAccessChannel = policy.channel,
            )
        } else {
            BuildConfig.HANDS_DELTA_CHANNEL
        }
    val allowed =
        handsDeltaUpdateAllowed(
            configuredEnabled = BuildConfig.HANDS_DELTA_UPDATE_ENABLED,
            apkUpdateEnabled = BuildConfig.HANDS_APK_UPDATE_ENABLED,
            buildApplicationId = BuildConfig.APPLICATION_ID,
            runtimePackageName = context.packageName,
            appSlug = BuildConfig.HANDS_DELTA_APP_SLUG,
            channel = effectiveDeltaChannel,
        )
    if (BuildConfig.HANDS_DELTA_UPDATE_ENABLED && !allowed) {
        RaftAppLog.infoAlways(
            "SlockHandsUpdate",
            "hands_delta_gate_denied buildApplicationId=${BuildConfig.APPLICATION_ID} " +
                "runtimePackageName=${context.packageName} " +
                "apkUpdateEnabled=${BuildConfig.HANDS_APK_UPDATE_ENABLED} " +
                "appSlug=${BuildConfig.HANDS_DELTA_APP_SLUG} " +
                "channel=$effectiveDeltaChannel"
        )
    }
    return resolveHandsUpdateRoute(
        deltaEnabled = allowed,
        defaultAppSlug = BuildConfig.HANDS_APP_SLUG,
        defaultChannel = BuildConfig.HANDS_CHANNEL,
        deltaAppSlug = BuildConfig.HANDS_DELTA_APP_SLUG,
        deltaChannel = BuildConfig.HANDS_DELTA_CHANNEL,
        overrideChannel = overrideChannel,
        channelSwitchSupported = switchSupported,
        earlyAccessVisible = policy.visible,
        earlyAccessDefaultOn = policy.defaultOn,
        earlyAccessChannel = policy.channel,
    )
}

internal fun handsDeltaUpdateMode(
    appSlug: String,
    channel: String
): String? =
    when {
        appSlug == HANDS_DELTA_ALPHA_APP_SLUG && channel == HANDS_DELTA_ALPHA_CHANNEL ->
            HANDS_UPDATE_MODE_ALPHA_DELTA
        appSlug == HANDS_DELTA_PRODUCTION_APP_SLUG && channel == HANDS_DELTA_RELEASE_ALPHA_CHANNEL ->
            HANDS_UPDATE_MODE_RELEASE_ALPHA_DELTA
        appSlug == HANDS_DELTA_PRODUCTION_APP_SLUG && channel == HANDS_DELTA_BETA_CHANNEL ->
            HANDS_UPDATE_MODE_BETA_DELTA
        appSlug == HANDS_DELTA_PRODUCTION_APP_SLUG && channel == HANDS_DELTA_PREVIEW_CHANNEL ->
            HANDS_UPDATE_MODE_MAIN_DELTA
        appSlug == HANDS_DELTA_PRODUCTION_APP_SLUG && channel == HANDS_DELTA_MAIN_CHANNEL ->
            HANDS_UPDATE_MODE_MAIN_DELTA
        appSlug == HANDS_DELTA_PRODUCTION_APP_SLUG && isValidHandsReleaseChannelSlug(channel) ->
            "${channel}_channel_delta"
        else -> null
    }

internal fun resolveHandsUpdateRoute(
    deltaEnabled: Boolean,
    defaultAppSlug: String,
    defaultChannel: String,
    deltaAppSlug: String,
    deltaChannel: String,
    overrideChannel: String? = null,
    channelSwitchSupported: Boolean = false,
    earlyAccessVisible: Boolean = false,
    earlyAccessDefaultOn: Boolean = false,
    earlyAccessChannel: String = DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL,
): HandsUpdateRoute {
    val effectiveDefaultChannel =
        resolveHandsEffectiveChannel(
            configuredChannel = defaultChannel,
            overrideChannel = overrideChannel,
            switchSupported = channelSwitchSupported,
            earlyAccessVisible = earlyAccessVisible,
            earlyAccessDefaultOn = earlyAccessDefaultOn,
            earlyAccessChannel = earlyAccessChannel,
        )
    val effectiveDeltaChannel =
        if (deltaAppSlug == HANDS_DELTA_PRODUCTION_APP_SLUG) {
            resolveHandsEffectiveChannel(
                configuredChannel = deltaChannel,
                overrideChannel = overrideChannel,
                switchSupported = channelSwitchSupported,
                earlyAccessVisible = earlyAccessVisible,
                earlyAccessDefaultOn = earlyAccessDefaultOn,
                earlyAccessChannel = earlyAccessChannel,
            )
        } else {
            deltaChannel
        }
    val deltaMode = if (deltaEnabled) handsDeltaUpdateMode(deltaAppSlug, effectiveDeltaChannel) else null
    return if (deltaMode != null) {
        HandsUpdateRoute(
            mode = deltaMode,
            appSlug = deltaAppSlug,
            channel = effectiveDeltaChannel,
            deltaEnabled = true
        )
    } else {
        HandsUpdateRoute(
            mode = HANDS_UPDATE_MODE_FULL_APK,
            appSlug = defaultAppSlug,
            channel = effectiveDefaultChannel,
            deltaEnabled = false
        )
    }
}

internal class HandsDeltaUpdateCallOwner {
    private val running = AtomicBoolean(false)

    fun isRunning(): Boolean = running.get()

    suspend fun <T : Any> runIfEligible(
        eligible: Boolean,
        block: suspend () -> T
    ): T? {
        if (!eligible || !running.compareAndSet(false, true)) return null
        return try {
            block()
        } finally {
            running.set(false)
        }
    }
}

private sealed interface DetachedHandsDeltaInstallOutcome<out T> {
    data class Success<T>(val value: T) : DetachedHandsDeltaInstallOutcome<T>

    data object Busy : DetachedHandsDeltaInstallOutcome<Nothing>

    data class Failed(val error: Throwable) : DetachedHandsDeltaInstallOutcome<Nothing>
}

/**
 * Runs a Hands delta install on an application-lifetime scope ([installScope]) so navigating away
 * from the Update page while downloading or patching does not cancel [UpdateChecker.install] and
 * emit a spurious `update_start_failed` / `JobCancellationException` right after `installer_opened`
 * (`#proj-mobile:#509`).
 *
 * The caller's coroutine can still cancel while awaiting the result; the detached install finishes
 * uninterrupted and reports any real non-cancellation failure once via [onDetachedError].
 */
internal suspend fun <T : Any> runDetachedHandsDeltaInstall(
    installScope: CoroutineScope,
    owner: HandsDeltaUpdateCallOwner,
    install: suspend () -> T,
    onBusy: suspend () -> T,
    onDetachedError: (Throwable) -> Unit = {},
): T {
    val callerDetached = AtomicBoolean(false)
    val failureRef = AtomicReference<Throwable?>(null)
    val errorReported = AtomicBoolean(false)
    fun reportDetachedOnce(error: Throwable) {
        if (error !is CancellationException && errorReported.compareAndSet(false, true)) {
            onDetachedError(error)
        }
    }
    val deferred =
        installScope.async {
            try {
                owner.runIfEligible(eligible = true) { install() }
                    ?.let { DetachedHandsDeltaInstallOutcome.Success(it) }
                    ?: DetachedHandsDeltaInstallOutcome.Busy
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                failureRef.set(error)
                if (callerDetached.get()) {
                    reportDetachedOnce(error)
                }
                DetachedHandsDeltaInstallOutcome.Failed(error)
            }
        }
    return try {
        when (val outcome = deferred.await()) {
            is DetachedHandsDeltaInstallOutcome.Success -> outcome.value
            DetachedHandsDeltaInstallOutcome.Busy -> onBusy()
            is DetachedHandsDeltaInstallOutcome.Failed -> throw outcome.error
        }
    } catch (cancelled: CancellationException) {
        callerDetached.set(true)
        failureRef.get()?.let(::reportDetachedOnce)
        throw cancelled
    }
}

internal fun handsDeltaUpdateAllowed(
    configuredEnabled: Boolean,
    apkUpdateEnabled: Boolean,
    buildApplicationId: String,
    runtimePackageName: String,
    appSlug: String,
    channel: String
): Boolean {
    if (!configuredEnabled || !apkUpdateEnabled) return false
    val isExactAlpha =
        buildApplicationId == HANDS_DELTA_ALPHA_APPLICATION_ID &&
            runtimePackageName == HANDS_DELTA_ALPHA_APPLICATION_ID &&
            appSlug == HANDS_DELTA_ALPHA_APP_SLUG &&
            channel == HANDS_DELTA_ALPHA_CHANNEL
    val isExactRelease =
        buildApplicationId == HANDS_DELTA_PRODUCTION_APPLICATION_ID &&
            runtimePackageName == HANDS_DELTA_PRODUCTION_APPLICATION_ID &&
            appSlug == HANDS_DELTA_PRODUCTION_APP_SLUG &&
            isValidHandsReleaseChannelSlug(channel)
    return isExactAlpha || isExactRelease
}

internal fun handsDeltaStatusSkipsNetworkCheck(state: HandsUpdateState): Boolean =
    state == HandsUpdateState.PATCHING || state == HandsUpdateState.DOWNLOADING

internal fun handsDeltaDownloadProgressToken(
    updateRoute: HandsUpdateRoute,
    state: SharedSettingsUpdateTransactionState,
    targetVersionCode: Long?
): String {
    val activeTransfer =
        state == SharedSettingsUpdateTransactionState.Downloading ||
            state == SharedSettingsUpdateTransactionState.Patching
    if (!updateRoute.deltaEnabled || !activeTransfer) {
        return ""
    }
    return buildString {
        append(HANDS_DELTA_PROGRESS_TOKEN_PREFIX)
        append(updateRoute.appSlug)
        append(':')
        append(updateRoute.channel)
        append(':')
        append(targetVersionCode ?: 0L)
    }
}

internal fun handsDeltaDownloadProgressTokenTargetVersionCode(token: String): Long? {
    if (!token.startsWith(HANDS_DELTA_PROGRESS_TOKEN_PREFIX)) return null
    return token.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0L }
}

internal fun handsDeltaProgressPayload(
    token: String,
    status: HandsUpdateStatus
): Map<String, Any>? {
    if (!token.startsWith(HANDS_DELTA_PROGRESS_TOKEN_PREFIX)) return null
    val expectedTarget = handsDeltaDownloadProgressTokenTargetVersionCode(token)
    if (expectedTarget != null && status.targetVersionCode != null && status.targetVersionCode != expectedTarget) {
        return null
    }
    val progress = status.progress
    val downloadedBytes = progress?.downloadedBytes?.coerceAtLeast(0L) ?: 0L
    val totalBytes = progress?.totalBytes?.takeIf { it > 0L } ?: -1L
    return when (SharedSettingsUpdateTransactionState.fromWire(status.state.wireValue)) {
        SharedSettingsUpdateTransactionState.Downloading,
        SharedSettingsUpdateTransactionState.Patching ->
            mapOf(
                "status" to "ok",
                "token" to token,
                "phase" to if (progress?.paused == true) "paused" else "downloading",
                "downloadedBytes" to downloadedBytes,
                "totalBytes" to totalBytes
            )
        SharedSettingsUpdateTransactionState.ReadyToInstall,
        SharedSettingsUpdateTransactionState.InstallerOpened,
        SharedSettingsUpdateTransactionState.ReadyToRestart,
        SharedSettingsUpdateTransactionState.Installed ->
            mapOf(
                "status" to "ok",
                "token" to token,
                "phase" to "ready",
                "downloadedBytes" to downloadedBytes,
                "totalBytes" to totalBytes
            )
        SharedSettingsUpdateTransactionState.Failed,
        SharedSettingsUpdateTransactionState.Stale ->
            mapOf(
                "status" to "ok",
                "token" to token,
                "phase" to "failed"
            )
        SharedSettingsUpdateTransactionState.Idle,
        SharedSettingsUpdateTransactionState.Checking,
        SharedSettingsUpdateTransactionState.Unknown -> null
    }
}

internal fun handsUpdateLanguageTag(
    appLanguageTag: String?,
    systemLanguageTag: String?
): String =
    appLanguageTag.normalizedHandsLanguageTag()
        ?: systemLanguageTag.normalizedHandsLanguageTag()
        ?: "en"

private fun String?.normalizedHandsLanguageTag(): String? =
    this
        ?.trim()
        ?.replace('_', '-')
        ?.takeIf {
            it.isNotBlank() &&
                !it.equals("system", ignoreCase = true) &&
                !it.equals("C", ignoreCase = true) &&
                !it.equals("POSIX", ignoreCase = true)
        }

internal data class HandsUpdateBridgeDecision(
    val state: SharedSettingsUpdateTransactionState,
    val targetVersionCode: Long?,
    val installedVersionCode: Long?,
    val updateAvailable: Boolean,
    val retryable: Boolean,
    val targetDrifted: Boolean,
    val supersededPriorInstall: Boolean = false
)

internal data class HandsUpdateTargetIdentity(
    val versionCode: Long?,
    val buildId: String?,
    val assetSha256: String?
) {
    fun differsFrom(other: HandsUpdateTargetIdentity): Boolean {
        if (versionCode == null || other.versionCode == null) return false
        return versionCode != other.versionCode ||
            normalizedBuildId(buildId).differsWhenComparable(normalizedBuildId(other.buildId)) ||
            normalizedAssetSha256(assetSha256).differsWhenComparable(normalizedAssetSha256(other.assetSha256))
    }
}

internal fun handsUpdateBridgeDecision(
    sdkStateWire: String,
    sdkTarget: HandsUpdateTargetIdentity,
    sdkInstalledVersionCode: Long?,
    sdkRetryable: Boolean,
    offerChecked: Boolean,
    offerAvailable: Boolean,
    offerTarget: HandsUpdateTargetIdentity
): HandsUpdateBridgeDecision {
    val sdkState = SharedSettingsUpdateTransactionState.fromWire(sdkStateWire)
    val installedTarget =
        sdkTarget.versionCode != null &&
            sdkInstalledVersionCode != null &&
            sdkInstalledVersionCode >= sdkTarget.versionCode
    val completedInstall =
        installedTarget || sdkState == SharedSettingsUpdateTransactionState.Installed
    val newerOfferAfterInstall =
        completedInstall &&
            offerChecked &&
            offerAvailable &&
            offerTarget.versionCode != null &&
            (sdkInstalledVersionCode == null || offerTarget.versionCode > sdkInstalledVersionCode) &&
            (sdkInstalledVersionCode != null ||
                sdkTarget.versionCode == null ||
                offerTarget.versionCode > sdkTarget.versionCode)
    if (newerOfferAfterInstall) {
        return HandsUpdateBridgeDecision(
            state = SharedSettingsUpdateTransactionState.Idle,
            targetVersionCode = offerTarget.versionCode,
            installedVersionCode = sdkInstalledVersionCode,
            updateAvailable = true,
            retryable = false,
            targetDrifted = false,
            supersededPriorInstall = true
        )
    }
    val targetDrifted =
        !installedTarget &&
            sdkState.hasInFlightTarget() &&
            sdkTarget.versionCode != null &&
            offerChecked &&
            (!offerAvailable || sdkTarget.differsFrom(offerTarget))
    val state =
        when {
            completedInstall ->
                SharedSettingsUpdateTransactionState.Installed
            targetDrifted -> SharedSettingsUpdateTransactionState.Stale
            else -> sdkState
        }
    val updateAvailable =
        when {
            state == SharedSettingsUpdateTransactionState.Installed -> false
            targetDrifted ->
                offerAvailable &&
                    offerTarget.versionCode != null &&
                    (sdkInstalledVersionCode == null || offerTarget.versionCode > sdkInstalledVersionCode)
            sdkState.hasInFlightTarget() ->
                (sdkTarget.versionCode ?: offerTarget.versionCode)?.let { target ->
                    (!offerChecked || offerAvailable) &&
                        (sdkInstalledVersionCode == null || target > sdkInstalledVersionCode)
                } == true
            offerChecked -> offerAvailable
            else -> false
        }
    return HandsUpdateBridgeDecision(
        state = state,
        targetVersionCode =
            if (targetDrifted && offerAvailable) {
                offerTarget.versionCode
            } else {
                sdkTarget.versionCode ?: offerTarget.versionCode
            },
        installedVersionCode = sdkInstalledVersionCode,
        updateAvailable = updateAvailable,
        retryable =
            when {
                state == SharedSettingsUpdateTransactionState.Installed -> false
                targetDrifted -> updateAvailable
                else -> sdkRetryable
            },
        targetDrifted = targetDrifted
    )
}

/**
 * The build the Hands delta bridge reports as the update's target, with its name and notes.
 *
 * The Hands SDK records the whole target in its durable update transaction when an update starts
 * from an offer (`targetVersionCode`, `targetVersionName`, `releaseNotes`), and every status it
 * gives back carries them: while the delta patch downloads or prepares (the check skips the network
 * offer then), once the APK waits, and after the process restarts. So the name of the build being
 * installed comes from the transaction, not from the offer (absent) or the build number (artin
 * 2026-12-09: "1.37.1 → -"). [decision] may move the target to the offer (a newer offer replaced
 * the transaction): that build's name is the offer's.
 */
internal data class HandsUpdateTargetRecord(
    val versionCode: Long = 0L,
    val versionName: String = "",
    val releaseNotes: String = "",
)

internal fun handsUpdateTransactionTarget(
    decision: HandsUpdateBridgeDecision,
    status: HandsUpdateStatus,
    offer: HandsUpdateOffer?,
): HandsUpdateTargetRecord {
    val versionCode = decision.targetVersionCode?.takeIf { it > 0L } ?: return HandsUpdateTargetRecord()
    return when (versionCode) {
        status.targetVersionCode ->
            HandsUpdateTargetRecord(
                versionCode = versionCode,
                versionName = status.targetVersionName?.trim().orEmpty(),
                releaseNotes = status.releaseNotes.orEmpty(),
            )
        offer?.versionCode ->
            HandsUpdateTargetRecord(
                versionCode = versionCode,
                versionName = offer?.versionName?.trim().orEmpty(),
                releaseNotes = offer?.releaseNotes.orEmpty(),
            )
        else -> HandsUpdateTargetRecord(versionCode = versionCode)
    }
}

/**
 * The target fields of the Hands delta status payload: the transaction's recorded target, and the
 * "latest" build (the offer when the check reached Hands, else the transaction's target) with the
 * name and notes of that same build.
 */
internal fun handsDeltaUpdateTargetPayload(
    target: HandsUpdateTargetRecord,
    offer: HandsUpdateOffer?,
): Map<String, Any> {
    val transactionTarget =
        mapOf(
            "updateTransactionTargetVersionCode" to target.versionCode,
            "updateTransactionTargetVersionLabel" to target.versionName,
            "updateTransactionTargetChangelog" to target.releaseNotes,
        )
    val latest =
        if (offer != null) {
            mapOf(
                "latestVersionLabel" to offer.versionName,
                "latestVersionCode" to offer.versionCode,
                "latestChangelog" to offer.releaseNotes.orEmpty(),
            )
        } else {
            mapOf(
                "latestVersionLabel" to target.versionName,
                "latestVersionCode" to target.versionCode,
                "latestChangelog" to target.releaseNotes,
            )
        }
    return transactionTarget + latest
}

internal fun handsUpdateBridgeErrorCode(
    decision: HandsUpdateBridgeDecision,
    offerAvailable: Boolean,
    sdkErrorCode: String?
): String? =
    when {
        decision.targetDrifted && offerAvailable -> "target_changed"
        decision.targetDrifted -> "offer_withdrawn"
        decision.supersededPriorInstall ||
            decision.state == SharedSettingsUpdateTransactionState.Installed -> null
        else -> sdkErrorCode
    }

/** Reported for a waiting update when the build does not declare REQUEST_INSTALL_PACKAGES. */
internal const val HANDS_DELTA_INSTALL_UNSUPPORTED = "install_unsupported"

/** How the Hands delta route (Alpha, Beta, Preview, and Main) shows its transaction. */
internal enum class HandsDeltaInstallPresentation {
    /** The state's own status and detail. */
    AsReported,

    /** "Permission required", with the copy that leads to Raft's "Install unknown apps" switch. */
    PermissionRequired,

    /** No REQUEST_INSTALL_PACKAGES in the manifest: no switch for Raft, the installer cannot open. */
    InstallUnsupported
}

internal data class HandsDeltaInstallPermissionDecision(
    /** Install leads to the switch (explained first) instead of calling `UpdateChecker.install()`. */
    val openPermissionSettings: Boolean,
    val presentation: HandsDeltaInstallPresentation,
    /** The error code the bridge reports for the transaction. */
    val errorCode: String?
)

/**
 * The Hands delta route (Alpha, Beta, Preview, and Main) while Android may block installs from Raft.
 * Since hands-android-sdk 0.14
 * an update downloaded or patched without that permission stops at READY_TO_INSTALL with
 * [INSTALL_PERMISSION_REQUIRED] and the SDK opens nothing; another `install()` only checks Hands
 * again. The code stays until the installer opens, so it is read against [canInstall]
 * (`UpdateChecker.canInstallUpdates()`) at the time of the call:
 *
 * - An APK waits (ready, or opened before) and Raft may not install: Install leads to the switch,
 *   and the update shows "Permission required". Without the permission in the manifest
 *   ([permissionDeclared] false) there is no switch to lead to: nothing opens.
 * - The permission code once Raft may install, or on a transaction that no longer waits: dropped,
 *   so a granted permission shows a plain Install.
 * - Anything else as the SDK reports it. A download is not held back: the permission is asked for
 *   once the APK is ready.
 */
internal fun handsDeltaInstallPermissionDecision(
    state: SharedSettingsUpdateTransactionState,
    errorCode: String?,
    canInstall: Boolean,
    permissionDeclared: Boolean
): HandsDeltaInstallPermissionDecision {
    val waiting =
        state == SharedSettingsUpdateTransactionState.ReadyToInstall ||
            state == SharedSettingsUpdateTransactionState.InstallerOpened
    return when {
        waiting && !canInstall && permissionDeclared ->
            HandsDeltaInstallPermissionDecision(
                openPermissionSettings = true,
                presentation = HandsDeltaInstallPresentation.PermissionRequired,
                errorCode = INSTALL_PERMISSION_REQUIRED
            )
        waiting && !canInstall ->
            HandsDeltaInstallPermissionDecision(
                openPermissionSettings = false,
                presentation = HandsDeltaInstallPresentation.InstallUnsupported,
                errorCode = HANDS_DELTA_INSTALL_UNSUPPORTED
            )
        else ->
            HandsDeltaInstallPermissionDecision(
                openPermissionSettings = false,
                presentation = HandsDeltaInstallPresentation.AsReported,
                errorCode = errorCode.takeUnless { it == INSTALL_PERMISSION_REQUIRED }
            )
    }
}

/** What one resume did about an update that waited for the install permission. */
internal enum class HandsDeltaPermissionResume(val diagnosticName: String) {
    /** Nothing waited (every ordinary resume). */
    NotWaiting("not_waiting"),

    /** Raft may install now: the waiting installer was reopened. */
    Reopened("reopened"),

    /** Still not allowed: nothing opens; Install leads to the switch again only when tapped. */
    StillDenied("still_denied")
}

/**
 * One resume after Raft led to its "Install unknown apps" switch ([marker]). Reopens the waiting
 * installer ([reopen], `UpdateChecker.reopenPendingInstaller()`: no new check, no new download) when
 * [canInstall] now. The marker is taken either way, so a denial never leads back into Settings.
 */
internal suspend fun handsDeltaPermissionResume(
    marker: RaftAppUpdatePermissionResumeRepository,
    canInstall: () -> Boolean,
    reopen: suspend () -> Unit
): HandsDeltaPermissionResume {
    if (!marker.take()) return HandsDeltaPermissionResume.NotWaiting
    if (!canInstall()) return HandsDeltaPermissionResume.StillDenied
    reopen()
    return HandsDeltaPermissionResume.Reopened
}

private fun normalizedBuildId(value: String?): String? =
    value?.trim()?.takeIf(String::isNotBlank)

private fun normalizedAssetSha256(value: String?): String? =
    value?.trim()?.lowercase()?.takeIf(String::isNotBlank)

private fun String?.differsWhenComparable(other: String?): Boolean =
    this != null && other != null && this != other

private fun SharedSettingsUpdateTransactionState.hasInFlightTarget(): Boolean =
    when (this) {
        SharedSettingsUpdateTransactionState.Checking,
        SharedSettingsUpdateTransactionState.Patching,
        SharedSettingsUpdateTransactionState.Downloading,
        SharedSettingsUpdateTransactionState.ReadyToInstall,
        SharedSettingsUpdateTransactionState.InstallerOpened,
        SharedSettingsUpdateTransactionState.ReadyToRestart -> true
        SharedSettingsUpdateTransactionState.Unknown,
        SharedSettingsUpdateTransactionState.Idle,
        SharedSettingsUpdateTransactionState.Failed,
        SharedSettingsUpdateTransactionState.Stale,
        SharedSettingsUpdateTransactionState.Installed -> false
    }

internal fun handsUpdateEventLogLine(
    name: String,
    stateWire: String,
    targetVersionCode: Long?,
    errorCode: String?,
    requestedLanguageTag: String?,
    resolvedLanguageTag: String?
): String =
    "update_event " +
        "name=${name.handsLogToken()} " +
        "state=${stateWire.handsLogToken()} " +
        "target=${targetVersionCode ?: 0L} " +
        "error=${errorCode.handsLogToken()} " +
        "requested_lang=${requestedLanguageTag.handsLogToken()} " +
        "resolved_lang=${resolvedLanguageTag.handsLogToken()}"

internal fun handsUpdateEventShouldRefresh(name: String): Boolean =
    name == "state_changed" || name == "patch_started" || name == "patch_fallback"

/** Coalescing window for passive `handsUpdateStatus` checks (#wg-mobile-feedback:#401). */
internal const val HANDS_UPDATE_STATUS_CACHE_TTL_MS: Long = 15_000L

internal data class HandsUpdateStatusCacheKey(
    val appSlug: String,
    val channel: String,
    val arch: String?,
    val languageTag: String,
    val deltaEnabled: Boolean,
)

/**
 * Whether a passive `handsUpdateStatus` response is safe to reuse for [HANDS_UPDATE_STATUS_CACHE_TTL_MS].
 * Errors and active download/install transactions always read live state on the next request.
 */
internal fun handsUpdateStatusPayloadIsCacheable(payload: Map<String, Any>): Boolean {
    if (payload["status"] != "ok") return false
    val errorCode = (payload["updateCheckErrorCode"] as? String).orEmpty()
    if (errorCode.isNotBlank()) return false
    val state =
        SharedSettingsUpdateTransactionState.fromWire(
            (payload["updateTransactionState"] as? String).orEmpty()
        )
    if (state == SharedSettingsUpdateTransactionState.Failed) return false
    return !handsUpdateStateIsActiveTransaction(state)
}

/**
 * Single-flight in-flight coalescing + short TTL cache for passive `handsUpdateStatus` checks
 * (#wg-mobile-feedback:#401). Runs actual fetches on [fetchScope] (IO) so cancelling one UI
 * caller's coroutine never aborts a shared in-flight check for other callers, and [invalidate]
 * bumps a generation fence so explicit checks/installs/channel switches/SDK state events never
 * observe or cache stale status.
 */
internal class HandsUpdateStatusCoalescer(
    private val fetchScope: CoroutineScope,
    private val ttlMs: Long = HANDS_UPDATE_STATUS_CACHE_TTL_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class CachedEntry(
        val key: HandsUpdateStatusCacheKey,
        val payload: Map<String, Any>,
        val cachedAtMs: Long,
        val generation: Long,
    )

    private data class InFlightEntry(
        val key: HandsUpdateStatusCacheKey,
        val generation: Long,
        val deferred: Deferred<Map<String, Any>>,
    )

    private val lock = Any()
    private var generation: Long = 0L
    private var cached: CachedEntry? = null
    private val inFlight = mutableMapOf<HandsUpdateStatusCacheKey, InFlightEntry>()

    fun invalidate() {
        synchronized(lock) {
            generation += 1L
            cached = null
            inFlight.clear()
        }
    }

    suspend fun getOrFetch(
        key: HandsUpdateStatusCacheKey,
        fetch: suspend () -> Map<String, Any>,
    ): Map<String, Any> {
        val deferred: Deferred<Map<String, Any>> =
            synchronized(lock) {
                val now = nowMs()
                val existingCache = cached
                if (
                    existingCache != null &&
                    existingCache.generation == generation &&
                    existingCache.key == key &&
                    (now - existingCache.cachedAtMs) < ttlMs
                ) {
                    return existingCache.payload
                }
                val running = inFlight[key]
                if (running != null && running.generation == generation && running.deferred.isActive) {
                    running.deferred
                } else {
                    val fetchGeneration = generation
                    var createdEntry: InFlightEntry? = null
                    val created =
                        fetchScope.async {
                            try {
                                val result = fetch()
                                synchronized(lock) {
                                    if (generation == fetchGeneration && handsUpdateStatusPayloadIsCacheable(result)) {
                                        cached =
                                            CachedEntry(
                                                key = key,
                                                payload = result,
                                                cachedAtMs = nowMs(),
                                                generation = fetchGeneration,
                                            )
                                    }
                                }
                                result
                            } finally {
                                synchronized(lock) {
                                    if (inFlight[key] === createdEntry) {
                                        inFlight.remove(key)
                                    }
                                }
                            }
                        }
                    val entry = InFlightEntry(key = key, generation = fetchGeneration, deferred = created)
                    createdEntry = entry
                    inFlight[key] = entry
                    created
                }
            }
        return deferred.await()
    }
}

private fun String?.handsLogToken(): String =
    this
        ?.takeIf { it.isNotBlank() }
        ?.map { character ->
            if (character.isLetterOrDigit() || character in "._-") character else '_'
        }
        ?.joinToString("")
        ?.take(80)
        ?: "-"
