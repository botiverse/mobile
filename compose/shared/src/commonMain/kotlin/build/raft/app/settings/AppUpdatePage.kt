package build.raft.app.settings

import build.raft.designsystem.components.RaftTextLink
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.thread.icon
import build.raft.app.format.RaftFormat
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.members.iconName
import build.raft.app.raftArgbHex
import build.raft.app.transfer.RaftTransferMeter
import build.raft.app.transfer.RaftTransferProgress
import build.raft.app.userFacingMessage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import build.raft.app.base.Utils
import build.raft.app.data.DataResult
import build.raft.app.data.RaftAppUpdateEvents
import build.raft.app.data.RaftAppUpdatePromptStore
import build.raft.app.data.RaftAppUpdates
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedSettingsUpdateCheckSnapshot
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.updateTarget
import build.raft.app.data.raftSharedPreferenceStore
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.ErrorPresentationStrings
import build.raft.app.shell.RAFT_SHELL_INSTANCE_ID
import build.raft.app.shell.RAFT_SHELL_SERVER_ID
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTopPageHeader
import build.raft.app.RaftType
import build.raft.app.RememberKmmResourceLocaleSeedFromLocalActivity
import build.raft.app.compat.pager.Page
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.Pager
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import build.raft.app.data.SharedUpdateDownloadProgress
import build.raft.designsystem.components.RaftProgressBar
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.components.RaftSlotIcon
import androidx.compose.foundation.layout.widthIn

const val APP_UPDATE_PAGE = "compose_app_update"

@Page(APP_UPDATE_PAGE, supportInLocal = true)
internal class ComposeAppUpdatePage : build.raft.app.base.BasePager() {
    override fun willInit() {
        super.willInit()
        setContent { AppUpdateScreen(raftPageVisibleResumeTick, raftPageVisible) }
    }
}

internal fun Pager.openAppUpdatePage(storeScope: RaftShellStoreScope) {
    acquireModule<RouterModule>(RouterModule.MODULE_NAME).openPage(
        APP_UPDATE_PAGE,
        JSONObject().apply {
            put("pageName", APP_UPDATE_PAGE)
            put(RAFT_SHELL_INSTANCE_ID, storeScope.shellInstanceId)
            storeScope.initialServerId?.let { put(RAFT_SHELL_SERVER_ID, it) }
        }
    )
}

@Composable
private fun AppUpdateScreen(pageVisibleResumeTick: Int, pageVisible: Boolean) {
    RememberKmmResourceLocaleSeedFromLocalActivity()
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = remember(pager.pagerId) { Utils.bridgeModule(pager.pagerId) }
    val environment = rememberStandaloneSettingsEnvironment(pager, bridge)
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val appUpdateEvents = remember(sharedStores.eventBus) { RaftAppUpdateEvents(sharedStores.eventBus) }
    val scope = rememberCoroutineScope()
    val refreshGate = remember { AppUpdateRefreshGate() }
    val unavailableMessage = stringResource(Res.string.app_update_unavailable)
    val errorStrings = localizedErrorPresentationStrings()
    val initialSnapshot = remember { RaftAppUpdates.coordinator.state.value.snapshot }
    var snapshot by remember { mutableStateOf(initialSnapshot) }
    var loading by remember { mutableStateOf(initialSnapshot == null) }
    var actionRunning by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<SharedUpdateDownloadProgress?>(null) }
    var transfer by remember { mutableStateOf<RaftTransferProgress?>(null) }
    val downloadFailedMessage = stringResource(Res.string.app_update_download_failed)

    fun refresh() {
        scope.launch {
            if (!refreshGate.tryStart()) return@launch
            try {
                if (snapshot == null) loading = true
                do {
                    val result = environment.settingsCapabilities.checkHandsUpdateStatus()
                    val projection = result.toAppUpdateResultProjection(snapshot, unavailableMessage, errorStrings)
                    val resolvedSnapshot = projection.snapshot?.withLocalDownloadTerminal(progress)
                    snapshot = resolvedSnapshot
                    resolvedSnapshot?.let { RaftAppUpdates.coordinator.publishSnapshot(it) }
                    errorMessage = if (snapshot?.errorCode == "settings_hands_update_download_failed") downloadFailedMessage else projection.errorMessage
                } while (refreshGate.completeAndShouldContinue())
            } finally {
                loading = false
                refreshGate.reset()
            }
        }
    }

    val progressToken = snapshot?.downloadProgressToken.orEmpty()
    LaunchedEffect(progressToken, pageVisible) {
        progress = null
        transfer = null
        if (!pageVisible || progressToken.isBlank()) return@LaunchedEffect
        // The page owns this download's meter: one per attempt token.
        val meter = RaftTransferMeter()
        while (true) {
            val observed = environment.settingsCapabilities.readHandsDownloadProgress(progressToken)
            if (observed == null || observed.token != progressToken) {
                // A transient local query failure must not freeze the old percentage.
                progress = null
                delay(1_000)
                continue
            }
            progress = observed
            transfer = meter.observe(observed)
            if (!observed.active) {
                val terminalSnapshot = snapshot?.withLocalDownloadTerminal(observed)
                snapshot = terminalSnapshot
                terminalSnapshot?.let { RaftAppUpdates.coordinator.publishSnapshot(it) }
                errorMessage = if (observed.phase == "failed") downloadFailedMessage else null
                refresh()
                break
            }
            delay(500)
        }
    }

    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(pageVisibleResumeTick) {
        if (appUpdatePageShouldRefreshOnResume(pageVisibleResumeTick)) {
            refresh()
        }
    }
    DisposableEffect(appUpdateEvents) {
        val listener = appUpdateEvents.addStatusListener { refresh() }
        onDispose { appUpdateEvents.removeStatusListener(listener) }
    }

    Column(modifier = Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
        RaftTopPageHeader(
            title = stringResource(Res.string.home_notification_app_update_title),
            iconName = RaftLucideIconName.CircleArrowUp,
            backgroundColor = RaftColor.BrandYellow,
            onBack = { pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage() }
        )
        AppUpdateSummary(
            snapshot = snapshot,
            progress = progress?.takeIf { it.token == progressToken },
            transfer = transfer.takeIf { progress?.token == progressToken },
            loading = loading && progress?.takeIf { it.token == progressToken }?.active != false,
            actionRunning = actionRunning,
            errorMessage = errorMessage,
            onRetry = ::refresh,
            onSkipVersion = {
                snapshot?.let { current ->
                    RaftAppUpdates.coordinator.publishSnapshot(current)
                    RaftAppUpdates.coordinator.snoozeCurrentUpdate()
                }
                appUpdateEvents.notifyStatusChanged()
                pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
            },
            onAction = {
                scope.launch {
                    actionRunning = true
                    errorMessage = null
                    try {
                        val result = environment.settingsCapabilities.installHandsUpdateForToken(snapshot?.downloadProgressToken.orEmpty())
                        val projection = result.toAppUpdateResultProjection(snapshot, unavailableMessage, errorStrings)
                        snapshot = projection.snapshot
                        projection.snapshot?.let { RaftAppUpdates.coordinator.publishSnapshot(it) }
                        errorMessage = projection.errorMessage
                    } finally {
                        actionRunning = false
                    }
                }
            }
        )
        // One load line for the notes: it stays up while the cover gives way to the page.
        RaftWebPageLoadLineHost(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // The notes of the build being installed (the transaction's target), else the offer's.
            val versionCode = snapshot?.updateTarget()?.versionCode?.takeIf { it > 0L }?.toString().orEmpty()
            if (versionCode.isNotBlank()) {
                ReleaseNotesWebViewBody(
                    versionCode = versionCode,
                    refreshTrigger = pageVisibleResumeTick,
                )
            } else if (appUpdateShouldShowReleaseNotesLoadingCover(versionCode, loading, errorMessage)) {
                ReleaseNotesLoadingCover()
            }
        }
    }
}

internal fun appUpdateShouldShowReleaseNotesLoadingCover(
    versionCode: String,
    loading: Boolean,
    errorMessage: String?,
): Boolean = versionCode.isBlank() && loading && errorMessage.isNullOrBlank()

internal fun appUpdatePageShouldRefreshOnResume(pageVisibleResumeTick: Int): Boolean =
    pageVisibleResumeTick > 0

internal class AppUpdateRefreshGate {
    private var inFlight = false
    private var refreshPending = false

    fun tryStart(): Boolean {
        if (inFlight) {
            refreshPending = true
            return false
        }
        inFlight = true
        return true
    }

    fun completeAndShouldContinue(): Boolean {
        if (refreshPending) {
            refreshPending = false
            return true
        }
        inFlight = false
        return false
    }

    fun reset() {
        inFlight = false
        refreshPending = false
    }
}

internal fun SharedSettingsUpdateCheckSnapshot.withAppUpdateDisplayFallback(
    previous: SharedSettingsUpdateCheckSnapshot?
): SharedSettingsUpdateCheckSnapshot {
    if (previous == null) return this
    val resolvedStoreChannel = storeChannel.ifBlank { previous.storeChannel }
    val responseTargetVersionCode =
        latestVersionCode.takeIf { it > 0L }
            ?: transactionTargetVersionCode.takeIf { it > 0L }
    val previousTargetVersionCode =
        previous.latestVersionCode.takeIf { it > 0L }
            ?: previous.transactionTargetVersionCode.takeIf { it > 0L }
    val resolvedVersionCode = responseTargetVersionCode ?: previous.latestVersionCode
    if (
        responseTargetVersionCode != null &&
        previousTargetVersionCode != null &&
        responseTargetVersionCode != previousTargetVersionCode
    ) {
        return if (storeChannel.isBlank() && resolvedStoreChannel.isNotBlank()) {
            copy(storeChannel = resolvedStoreChannel)
        } else {
            this
        }
    }
    return copy(
        storeChannel = resolvedStoreChannel,
        latestVersionCode = resolvedVersionCode,
        latestVersionLabel = latestVersionLabel.ifBlank { previous.latestVersionLabel },
        latestChangelog = latestChangelog.ifBlank { previous.latestChangelog },
        downloadUrl = downloadUrl.ifBlank { previous.downloadUrl },
        detail =
            when {
                downloadSizesResolved || errorCode.isNotBlank() -> detail
                resolvedStoreChannel.isNotBlank() -> detail.ifBlank { previous.detail }
                else -> previous.detail.ifBlank { detail }
            },
        downloadSizesResolved = downloadSizesResolved || previous.downloadSizesResolved,
        fullDownloadSizeBytes =
            if (downloadSizesResolved) fullDownloadSizeBytes else previous.fullDownloadSizeBytes,
        patchDownloadSizeBytes =
            if (downloadSizesResolved) patchDownloadSizeBytes else previous.patchDownloadSizeBytes
    )
}

internal fun DataResult<SharedSettingsUpdateCheckSnapshot>.appUpdateErrorMessage(
    unavailableMessage: String,
    errorStrings: ErrorPresentationStrings
): String? =
    when (this) {
        is DataResult.Content ->
            data.errorCode
                .takeIf { it.isNotBlank() }
                ?.let { code ->
                    data.detail.takeIf { it.isNotBlank() }
                        ?: data.screenError?.userFacingMessage(errorStrings)
                        ?: ScreenError(code).userFacingMessage(errorStrings)
                }
        is DataResult.Empty -> unavailableMessage
        is DataResult.Error -> error.userFacingMessage(errorStrings)
        is DataResult.NoPermission -> blocker.userFacingMessage(errorStrings)
    }

internal data class AppUpdateResultProjection(
    val snapshot: SharedSettingsUpdateCheckSnapshot?,
    val errorMessage: String?
)

internal fun DataResult<SharedSettingsUpdateCheckSnapshot>.toAppUpdateResultProjection(
    previousSnapshot: SharedSettingsUpdateCheckSnapshot?,
    unavailableMessage: String,
    errorStrings: ErrorPresentationStrings
): AppUpdateResultProjection =
    when (this) {
        is DataResult.Content -> {
            val currentErrorMessage = appUpdateErrorMessage(unavailableMessage, errorStrings)
            val resolvedSnapshot = data.withAppUpdateDisplayFallback(previousSnapshot)
            AppUpdateResultProjection(
                snapshot = resolvedSnapshot,
                errorMessage = currentErrorMessage
            )
        }
        else ->
            AppUpdateResultProjection(
                snapshot = previousSnapshot,
                errorMessage = appUpdateErrorMessage(unavailableMessage, errorStrings)
            )
    }

/**
 * The "current → latest" pair shown by the updater. A build of the same version (1.13.0 build 1 →
 * 1.13.0 build 8) used to read "1.13.0 → 1.13.0" and looked like a bug (artin 2026-10-10), so when
 * the version names match and both builds are known and differ, each side gets its build number:
 * "1.13.0 (11300001) → 1.13.0 (11300008)". Different versions keep the plain names.
 */
internal fun appUpdateVersionLabels(
    currentLabel: String,
    currentCode: Long,
    latestLabel: String,
    latestCode: Long,
): Pair<String, String> {
    val sameName = currentLabel.isNotBlank() && currentLabel.trim() == latestLabel.trim()
    if (!sameName || currentCode <= 0L || latestCode <= 0L || currentCode == latestCode) {
        return currentLabel to latestLabel
    }
    return "$currentLabel ($currentCode)" to "$latestLabel ($latestCode)"
}

@Composable
internal fun AppUpdateSummary(
    snapshot: SharedSettingsUpdateCheckSnapshot?,
    loading: Boolean,
    actionRunning: Boolean,
    errorMessage: String?,
    onRetry: () -> Unit,
    onSkipVersion: () -> Unit,
    onAction: () -> Unit,
    progress: SharedUpdateDownloadProgress? = null,
    transfer: RaftTransferProgress? = null
) {
    // The target the running update recorded (artin 2026-12-09: "1.37.1 → -" while a delta patch
    // prepared and the check skipped the offer), else the offer.
    val target = snapshot?.updateTarget()
    val versionLabels =
        appUpdateVersionLabels(
            currentLabel = snapshot?.currentVersionLabel.orEmpty(),
            currentCode = snapshot?.currentVersionCode ?: 0L,
            latestLabel = target?.versionLabel.orEmpty(),
            latestCode = target?.versionCode ?: 0L,
        )
    val currentVersion = versionLabels.first.ifBlank { "-" }
    val latestVersion = versionLabels.second.ifBlank { "-" }
    val actionLabel =
        appUpdatePrimaryActionLabel(
            snapshot = snapshot,
            actionRunning = actionRunning,
            progress = progress,
            retryLabel = stringResource(Res.string.app_update_retry),
            workingLabel = stringResource(Res.string.app_update_working),
            checkingLabel = stringResource(Res.string.app_update_checking),
            preparingLabel = stringResource(Res.string.app_update_preparing),
            downloadLabel = stringResource(Res.string.app_update_download),
            downloadingLabel = stringResource(Res.string.app_update_downloading),
            installingLabel = stringResource(Res.string.app_update_installing),
            installLabel = stringResource(Res.string.app_update_install),
            restartToUpdateLabel = stringResource(Res.string.app_update_restart_to_update),
            installedLabel = stringResource(Res.string.app_update_installed),
            updateLabel = stringResource(Res.string.app_update_update)
        )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(RaftColor.SurfaceWhite)
                .raftSafeAreaHorizontalPadding()
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            RaftIconTile(size = RaftIconTileSize.Md) {
                RaftLucideIcon(
                    appUpdateHeaderIcon(snapshot),
                    modifier = Modifier.size(RaftIconTileSize.Md.icon),
                    color = raftArgbHex(RaftColor.TextMuted)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(Res.string.app_update_version_summary, currentVersion, latestVersion),
                    style = RaftType.ButtonBold,
                    color = RaftColor.TextBlack,
                    // Two builds of one version read "1.28.0 (12800001) → 1.28.0 (12800004)", wider than
                    // a phone's row beside the Download button; one line cut the new build off (artin
                    // 2026-11-22), so it wraps.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text =
                        if (snapshot?.errorCode == "settings_hands_update_download_failed") {
                            stringResource(Res.string.app_update_download_failed)
                        } else if (errorMessage != null) {
                            errorMessage
                        } else {
                            snapshot?.detail.orEmpty()
                        },
                    style = RaftType.Caption,
                    color = if (errorMessage == null) RaftColor.TextMutedGray else RaftColor.DangerStrong,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            RaftButton(
                text = actionLabel,
                onClick = if (errorMessage != null && snapshot == null) onRetry else onAction,
                modifier = Modifier.widthIn(min = 96.dp),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = appUpdatePrimaryActionEnabled(snapshot, loading, actionRunning, errorMessage),
                leadingIcon = { RaftSlotIcon(appUpdatePrimaryActionIcon(snapshot, errorMessage)) }
            )
        }
        if (progress?.active == true) {
            val storeChannel = snapshot?.storeChannel.orEmpty()
            val bytes = appUpdateFormatTransferBytes(transfer?.bytesDone ?: progress.downloadedBytes, storeChannel)
            val total = (transfer?.bytesTotal ?: progress.totalBytes)?.let { appUpdateFormatTransferBytes(it, storeChannel) }
            val percent = transfer?.percent
            val label = if (total != null) "$bytes / $total" else bytes
            val progressTotalBytes = progress.totalBytes
            val progressHeading =
                when {
                    progress.phase == "paused" -> Res.string.app_update_download_paused
                    snapshot?.transactionState == SharedSettingsUpdateTransactionState.Patching &&
                        progressTotalBytes != null &&
                        progress.downloadedBytes >= progressTotalBytes -> Res.string.app_update_preparing
                    else -> Res.string.app_update_downloading
                }
            Text(
                text = stringResource(progressHeading),
                style = RaftType.Caption,
                color = RaftColor.TextMutedGray
            )
            // Unknown response length has no fabricated percentage/bar fill.
            if (percent != null) {
                val shown = percent.coerceIn(0, 100)
                RaftProgressBar(value = shown / 100f, modifier = Modifier.fillMaxWidth(), label = label, valueText = "$shown%")
            } else {
                Text(text = label, style = RaftType.Caption, color = RaftColor.TextMutedGray)
            }
        }
        RaftSeparator()
        if (appUpdateCanSkipVersion(snapshot)) {
            RaftTextLink(
                text = stringResource(Res.string.app_update_remind_later),
                onClick = onSkipVersion,
                modifier = Modifier.align(Alignment.End).padding(vertical = 4.dp),
                style = RaftType.Caption,
            )
        }
    }
}

@Composable
internal fun AppUpdateDetailsVisualScreen(chinese: Boolean = false) {
    val snapshot =
        SharedSettingsUpdateCheckSnapshot(
            supported = true,
            statusLabel = "download",
            detail =
                if (chinese) {
                    "更新大小 93.0 KB"
                } else {
                    "Update size: 93.0 KB"
                },
            actionLabel = "download",
            updateAvailable = true,
            currentVersionLabel = "1.5.0",
            currentVersionCode = 1_050_000L,
            latestVersionLabel = "1.6.0",
            latestVersionCode = 1_060_000L,
            downloadSizesResolved = true,
            patchDownloadSizeBytes = 95_256L,
            fullDownloadSizeBytes = 94_411_540L,
            checkedAtLabel = "Just now"
        )
    Column(modifier = Modifier.width(390.dp).height(844.dp).background(RaftColor.SurfaceWhite).padding(top = 48.dp)) {
        RaftTopPageHeader(
            title = stringResource(Res.string.home_notification_app_update_title),
            iconName = RaftLucideIconName.CircleArrowUp,
            backgroundColor = RaftColor.BrandYellow,
            onBack = {}
        )
        AppUpdateSummary(
            snapshot = snapshot,
            loading = false,
            actionRunning = false,
            errorMessage = null,
            onRetry = {},
            onSkipVersion = {},
            onAction = {}
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = if (chinese) "1.6.0 更新内容" else "WHAT'S NEW IN 1.6.0",
                style = RaftType.Caption,
                color = RaftColor.TextMutedGray
            )
            Text(
                text = if (chinese) "专注于更高效协作的更新" else "A focused update for faster collaboration",
                style = RaftType.PageTitle,
                color = RaftColor.TextBlack
            )
            Text(
                text =
                    if (chinese) {
                        "更新 Raft，获得更清晰的动态状态、更流畅的导航和最新的稳定性改进。"
                    } else {
                        "Update Raft to get clearer activity states, smoother navigation, and the latest reliability improvements."
                    },
                style = RaftType.Body,
                color = RaftColor.TextBlack
            )
            Text(
                text =
                    if (chinese) {
                        "- 快速查看最新动态\n- 更顺畅地切换对话\n- 无需离开 Raft 即可下载并安装更新"
                    } else {
                        "- Review new activity at a glance\n- Move between conversations with fewer interruptions\n- Download and install updates without leaving Raft"
                    },
                style = RaftType.Body,
                color = RaftColor.TextBlack
            )
        }
    }
}

private const val SkippedAppUpdateVersionCodeKey = "appUpdate.skippedVersionCode"

/**
 * Returns the version code currently suppressed by an active 24h snooze (or an unmigrated legacy
 * `appUpdate.skippedVersionCode` entry), or `0L` once the 24h window expires.
 */
internal fun skippedAppUpdateVersionCode(
    store: SharedPreferenceStore = raftSharedPreferenceStore(),
    nowMs: Long = defaultNowMillis(),
): Long {
    val promptState = RaftAppUpdatePromptStore(store).readState()
    if (promptState.snoozedVersionCode > 0L && promptState.snoozedUntilMs > 0L) {
        return if (nowMs < promptState.snoozedUntilMs) promptState.snoozedVersionCode else 0L
    }
    return store.getString(SkippedAppUpdateVersionCodeKey)?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
}

internal fun saveSkippedAppUpdateVersionCode(
    versionCode: Long,
    store: SharedPreferenceStore = raftSharedPreferenceStore(),
    nowMs: Long = defaultNowMillis(),
) {
    if (versionCode > 0L) {
        RaftAppUpdatePromptStore(store).snoozeUpdate(versionCode = versionCode, nowMs = nowMs)
    }
}

internal fun SharedSettingsUpdateCheckSnapshot.withSkippedAppUpdateVersionApplied(
    skippedVersionCode: Long = skippedAppUpdateVersionCode()
): SharedSettingsUpdateCheckSnapshot {
    val readyToComplete =
        transactionState == SharedSettingsUpdateTransactionState.ReadyToInstall ||
            transactionState == SharedSettingsUpdateTransactionState.InstallerOpened ||
            transactionState == SharedSettingsUpdateTransactionState.ReadyToRestart
    return if (!readyToComplete && latestVersionCode > 0L && latestVersionCode == skippedVersionCode) {
        copy(updateAvailable = false)
    } else {
        this
    }
}

internal fun appUpdatePrimaryActionLabel(
    snapshot: SharedSettingsUpdateCheckSnapshot?,
    actionRunning: Boolean,
    retryLabel: String = "Retry",
    workingLabel: String = "Working...",
    checkingLabel: String = "Checking",
    preparingLabel: String = "Preparing",
    downloadLabel: String = "Download",
    downloadingLabel: String = "Downloading",
    installingLabel: String = "Installing",
    installLabel: String = "Install",
    restartToUpdateLabel: String = "Restart to update",
    installedLabel: String = "Installed",
    updateLabel: String = "Update",
    progress: SharedUpdateDownloadProgress? = null
): String =
    when {
        // Ready-to-restart updates (e.g. Google Play Flexible download completed) always ask for restart.
        snapshot?.transactionState == SharedSettingsUpdateTransactionState.ReadyToRestart ->
            if (actionRunning) workingLabel else restartToUpdateLabel
        snapshot?.transactionState == SharedSettingsUpdateTransactionState.Downloading -> downloadingLabel
        snapshot?.transactionState == SharedSettingsUpdateTransactionState.Patching -> {
            val totalBytes = progress?.totalBytes
            if (progress?.active == true && (totalBytes == null || progress.downloadedBytes < totalBytes)) {
                downloadingLabel
            } else {
                preparingLabel
            }
        }
        snapshot?.transactionState == SharedSettingsUpdateTransactionState.Checking -> checkingLabel
        snapshot?.transactionState == SharedSettingsUpdateTransactionState.Installed -> installedLabel
        snapshot?.errorCode == "settings_hands_update_download_failed" ->
            when {
                actionRunning && snapshot.storeChannel.isNotBlank() -> workingLabel
                actionRunning && snapshot.isDownloadAction() -> downloadingLabel
                actionRunning -> workingLabel
                else -> retryLabel
            }
        // Store installs (Google Play, App Store, TestFlight) use "Update" rather than "Download"
        // so Play In-App Updates never read like a direct Hands APK download.
        snapshot != null && snapshot.storeChannel.isNotBlank() ->
            if (actionRunning) workingLabel else updateLabel
        actionRunning && snapshot.isDownloadAction() -> downloadingLabel
        actionRunning -> workingLabel
        snapshot == null -> retryLabel
        snapshot.transactionState == SharedSettingsUpdateTransactionState.Idle -> downloadLabel
        snapshot.transactionState == SharedSettingsUpdateTransactionState.ReadyToInstall -> installLabel
        snapshot.transactionState == SharedSettingsUpdateTransactionState.InstallerOpened -> installLabel
        snapshot.transactionState == SharedSettingsUpdateTransactionState.Failed -> downloadLabel
        snapshot.transactionState == SharedSettingsUpdateTransactionState.Stale -> downloadLabel
        snapshot.actionLabel.equals("download", ignoreCase = true) -> downloadLabel
        snapshot.actionLabel.equals("downloading", ignoreCase = true) -> downloadingLabel
        snapshot.actionLabel.equals("installing", ignoreCase = true) -> installingLabel
        snapshot.actionLabel.equals("install", ignoreCase = true) -> installLabel
        snapshot.actionLabel.isNotBlank() -> snapshot.actionLabel
        snapshot.statusLabel.equals("install", ignoreCase = true) -> installLabel
        snapshot.statusLabel.equals("downloading", ignoreCase = true) -> downloadingLabel
        snapshot.statusLabel.equals("installing", ignoreCase = true) -> installingLabel
        else -> downloadLabel
    }

private fun SharedSettingsUpdateCheckSnapshot?.isDownloadAction(): Boolean =
    when (this?.transactionState) {
        SharedSettingsUpdateTransactionState.Idle,
        SharedSettingsUpdateTransactionState.Failed,
        SharedSettingsUpdateTransactionState.Stale -> true
        SharedSettingsUpdateTransactionState.Unknown ->
            actionLabel.equals("download", ignoreCase = true) ||
                (actionLabel.isBlank() && statusLabel.equals("download", ignoreCase = true))
        else -> false
    }

internal fun appUpdatePrimaryActionEnabled(
    snapshot: SharedSettingsUpdateCheckSnapshot?,
    loading: Boolean,
    actionRunning: Boolean,
    errorMessage: String?
): Boolean {
    if (loading || actionRunning) return false
    if (snapshot == null) return errorMessage != null
    if (!snapshot.supported) return false
    return when (snapshot.transactionState) {
        SharedSettingsUpdateTransactionState.Idle -> snapshot.updateAvailable
        SharedSettingsUpdateTransactionState.Failed,
        SharedSettingsUpdateTransactionState.Stale ->
            snapshot.transactionRetryable
        SharedSettingsUpdateTransactionState.ReadyToInstall,
        SharedSettingsUpdateTransactionState.InstallerOpened,
        SharedSettingsUpdateTransactionState.ReadyToRestart -> true
        SharedSettingsUpdateTransactionState.Checking,
        SharedSettingsUpdateTransactionState.Patching,
        SharedSettingsUpdateTransactionState.Downloading,
        SharedSettingsUpdateTransactionState.Installed -> false
        SharedSettingsUpdateTransactionState.Unknown ->
            snapshot.updateAvailable &&
                !snapshot.statusLabel.equals("downloading", ignoreCase = true) &&
                !snapshot.statusLabel.equals("installing", ignoreCase = true)
    }
}

internal fun appUpdateHeaderIcon(
    snapshot: SharedSettingsUpdateCheckSnapshot?,
): RaftLucideIconName =
    if (snapshot?.storeChannel?.isNotBlank() == true) {
        RaftLucideIconName.CircleArrowUp
    } else {
        RaftLucideIconName.Download
    }

/**
 * Formats update download byte counts. Google Play reports sizes in decimal units (1 MB = 10^6 B,
 * matching Android's `Formatter.formatFileSize` and Play Store), while direct Hands APK downloads
 * keep binary units ([RaftFormat.bytes]).
 */
internal fun appUpdateFormatTransferBytes(
    bytes: Long,
    storeChannel: String,
): String =
    if (storeChannel.equals("play", ignoreCase = true) || storeChannel.equals("google_play", ignoreCase = true)) {
        RaftFormat.diskBytes(bytes)
    } else {
        RaftFormat.bytes(bytes)
    }

internal fun appUpdatePrimaryActionIcon(
    snapshot: SharedSettingsUpdateCheckSnapshot?,
    errorMessage: String?
): RaftLucideIconName =
    when {
        snapshot == null && errorMessage != null -> RaftLucideIconName.RefreshCw
        snapshot?.transactionState == SharedSettingsUpdateTransactionState.ReadyToInstall ||
            snapshot?.transactionState == SharedSettingsUpdateTransactionState.InstallerOpened ||
            snapshot?.transactionState == SharedSettingsUpdateTransactionState.ReadyToRestart ->
            RaftLucideIconName.PackageCheck
        snapshot?.transactionState == SharedSettingsUpdateTransactionState.Installed ->
            RaftLucideIconName.CircleCheckBig
        snapshot?.transactionRetryable == true &&
            (snapshot.transactionState == SharedSettingsUpdateTransactionState.Failed ||
                snapshot.transactionState == SharedSettingsUpdateTransactionState.Stale) ->
            RaftLucideIconName.RefreshCw
        snapshot?.storeChannel?.isNotBlank() == true ->
            RaftLucideIconName.CircleArrowUp
        else -> RaftLucideIconName.Download
    }

internal fun appUpdateCanSkipVersion(snapshot: SharedSettingsUpdateCheckSnapshot?): Boolean {
    if (
        snapshot == null ||
        !snapshot.supported ||
        !snapshot.updateAvailable ||
        snapshot.latestVersionCode <= 0L ||
        (snapshot.currentVersionCode > 0L && snapshot.latestVersionCode <= snapshot.currentVersionCode)
    ) {
        return false
    }
    return when (snapshot.transactionState) {
        SharedSettingsUpdateTransactionState.Unknown,
        SharedSettingsUpdateTransactionState.Idle,
        SharedSettingsUpdateTransactionState.Failed,
        SharedSettingsUpdateTransactionState.Stale -> true
        SharedSettingsUpdateTransactionState.Checking,
        SharedSettingsUpdateTransactionState.Patching,
        SharedSettingsUpdateTransactionState.Downloading,
        SharedSettingsUpdateTransactionState.ReadyToInstall,
        SharedSettingsUpdateTransactionState.InstallerOpened,
        SharedSettingsUpdateTransactionState.ReadyToRestart,
        SharedSettingsUpdateTransactionState.Installed -> false
    }
}

/**
 * One poll of the host's update download into the page's meter. "ready" (the APK is complete in
 * Downloads) is the only Done; until then the bar stops at 99.
 */
internal fun RaftTransferMeter.observe(sample: SharedUpdateDownloadProgress): RaftTransferProgress {
    when (sample.phase) {
        "paused" -> {
            bytes(sample.downloadedBytes, sample.totalBytes)
            pause()
        }
        "downloading" -> {
            resume()
            bytes(sample.downloadedBytes, sample.totalBytes)
        }
        "ready" -> done(sample.totalBytes ?: sample.downloadedBytes)
        "failed" -> failed()
    }
    return progress
}

/** Local completion remains actionable even when the subsequent offer refresh fails. */
internal fun SharedSettingsUpdateCheckSnapshot.withLocalDownloadTerminal(
    progress: SharedUpdateDownloadProgress?
): SharedSettingsUpdateCheckSnapshot {
    if (progress == null || progress.active || progress.token != downloadProgressToken) return this
    if (
        transactionState == SharedSettingsUpdateTransactionState.InstallerOpened ||
        transactionState == SharedSettingsUpdateTransactionState.ReadyToRestart ||
        errorCode.startsWith("install_")
    ) {
        return this
    }
    val isPlayToken = progress.token.startsWith("play_in_app:")
    val isStoreUpdate = storeChannel.isNotBlank() || isPlayToken
    val resolvedStoreChannel = storeChannel.ifBlank { if (isPlayToken) "play" else "" }
    return when (progress.phase) {
        "ready" ->
            if (isStoreUpdate) {
                copy(
                    storeChannel = resolvedStoreChannel,
                    transactionState = SharedSettingsUpdateTransactionState.ReadyToRestart,
                    transactionRetryable = true,
                    statusLabel = "Restart",
                    actionLabel = "Restart to update",
                    errorCode = "",
                    detail = "",
                )
            } else {
                copy(
                    transactionState = SharedSettingsUpdateTransactionState.ReadyToInstall,
                    statusLabel = "Install",
                    actionLabel = "Install",
                    errorCode = "",
                    detail = "",
                )
            }
        "failed" -> copy(
            storeChannel = resolvedStoreChannel,
            transactionState = SharedSettingsUpdateTransactionState.Failed,
            transactionRetryable = true,
            statusLabel = "Failed",
            actionLabel = if (isStoreUpdate) "Retry" else "Download",
            errorCode = "settings_hands_update_download_failed",
            detail = "",
        )
        else -> this
    }
}
