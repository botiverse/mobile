package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftType
import build.raft.app.components.RaftSlotIcon
import build.raft.app.components.SegmentedControlOption
import build.raft.app.components.raftCardSurface
import build.raft.app.data.MOBILE_ACTION_FOREGROUND_KEEP_ALIVE
import build.raft.app.data.MOBILE_ACTION_FOREGROUND_MESSAGE_BANNERS
import build.raft.app.data.MOBILE_ACTION_NOTIFICATION_PREFERENCE
import build.raft.app.data.MOBILE_ACTION_PERMISSION
import build.raft.app.data.MOBILE_ACTION_PUSH_PREVIEW_MODE
import build.raft.app.data.MOBILE_ACTION_SERVER_MUTE
import build.raft.app.data.MOBILE_ACTION_SETTINGS
import build.raft.app.data.MOBILE_ACTION_TEST_NOTIFICATION
import build.raft.app.data.NotificationPreferenceSnapshot
import build.raft.app.data.PushPreviewMode
import build.raft.app.data.RaftBackgroundConnectionControls
import build.raft.app.data.RaftBackgroundConnectionControlsRegistry
import build.raft.app.data.RaftBackgroundWhitelistGuide
import build.raft.app.data.RaftFcmProbeUiStatus
import build.raft.app.data.RaftNotificationAccountSettings
import build.raft.app.data.RaftNotificationAccountSettingsPatch
import build.raft.app.data.RaftNotificationAccountSettingsStore
import build.raft.app.data.RaftNotificationMobileDelay
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.ServerPushMode
import build.raft.app.data.SettingsMobileSnapshot
import build.raft.app.data.SharedSettingsActionState
import build.raft.app.data.raftCurrentTimeZoneId
import build.raft.app.data.raftNowEpochMillis
import build.raft.app.fill
import build.raft.app.localizedUserFacingMessage
import build.raft.app.raftArgbHex
import build.raft.app.raftPlatformProductName
import build.raft.app.raftPlatformSupportsBackgroundRealtime
import build.raft.app.raftPlatformSupportsPushPreviewPrivacySetting
import build.raft.app.resources.*
import build.raft.app.thread.key
import build.raft.app.traceId
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowValue
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSwitch
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.theme.RaftTheme
import build.raft.app.assistant.AssistantSettingChangesSection
import build.raft.app.assistant.LocalAssistantSettingChangesSource
import build.raft.app.assistant.rememberAssistantSettingChanges
import build.raft.app.available
import build.raft.app.data.ASSISTANT_NOTIFICATION_SETTINGS
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier

@Composable
internal fun SettingsNotificationsContent(
    state: ScreenLoadState<SettingsMobileSnapshot>,
    /**
     * The On {server} > Notifications page (web `CurrentServerNotificationsCard`): only how the
     * current server notifies, without this device's and the account's settings.
     */
    serverOnly: Boolean = false,
    actionState: SharedSettingsActionState?,
    bottomContentPadding: Dp,
    notificationPreferenceSnapshot: NotificationPreferenceSnapshot,
    preferenceBusy: Boolean,
    foregroundKeepAliveBusy: Boolean,
    foregroundMessageBannersBusy: Boolean,
    onNotificationPreferenceChange: (Boolean) -> Unit,
    onForegroundKeepAlivePreferenceChange: (Boolean) -> Unit,
    onForegroundMessageBannersChange: (Boolean) -> Unit,
    onServerNotificationModeChange: (String) -> Unit,
    onPushPreviewModeChange: (String) -> Unit,
    onPermission: () -> Unit,
    onSettings: () -> Unit,
    onTest: () -> Unit,
    onRetry: () -> Unit,
    /** The account's servers, the current one first ([settingsNotificationServers]). */
    servers: List<SettingsNotificationServer> = emptyList(),
    /** Fixed clock and zone for screenshot fixtures; null: the device's. */
    nowEpochMillis: Long? = null,
    timeZoneId: String? = null,
    /** Fixture account settings in place of the store's (screenshot and visual fixtures). */
    accountSettingsOverride: RaftNotificationAccountSettings? = null,
) {
    // The account settings (`me/notification-settings`): null on an older server or before they
    // load, which keeps the previous workspace and preview cards instead of controls that could
    // only fail.
    val accountState by RaftNotificationAccountSettingsStore.state.collectAsState()
    val accountSettings = accountSettingsOverride ?: accountState.settings
    val scope = rememberCoroutineScope()
    var failedSection by remember { mutableStateOf<SettingsNotificationsSaveSection?>(null) }
    fun save(section: SettingsNotificationsSaveSection, patch: RaftNotificationAccountSettingsPatch, onDone: (Boolean) -> Unit = {}) {
        failedSection = null
        scope.launch {
            val saved = RaftNotificationAccountSettingsStore.update(patch)
            if (!saved) failedSection = section
            onDone(saved)
        }
    }
    val now = nowEpochMillis ?: raftNowEpochMillis()
    val zone = timeZoneId ?: raftCurrentTimeZoneId()
    // Web NotificationSettingsSection: what the assistant did here as the viewer (muted a
    // conversation, set a level). Not on the On {server} page, as on the web.
    val assistantChangesSource = LocalAssistantSettingChangesSource.current.takeIf { !serverOnly }
    val assistantChanges = rememberAssistantSettingChanges(ASSISTANT_NOTIFICATION_SETTINGS, assistantChangesSource)
    LazyColumn(
        state = rememberSettingsSearchListState(),
        modifier = Modifier.fillMaxSize().background(RaftColor.Canvas).raftSafeAreaHorizontalPadding().padding(horizontal = settingsPageHorizontalPadding()),
        // The top and bottom inset inside the list, so a located section first on the page has room
        // for its highlight (SettingsSearchSectionShape) instead of being cut where the list starts.
        contentPadding = PaddingValues(vertical = 16.dp),
        // Web `stack-y-6` between the sections.
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        when (state) {
            ScreenLoadState.Loading ->
                item {
                    SettingsLoadStateCard(
                        RaftLucideIconName.Bell,
                        stringResource(Res.string.common_loading),
                        stringResource(Res.string.settings_notifications_loading),
                        null,
                        onRetry,
                        loading = true
                    )
                }
            is ScreenLoadState.Empty ->
                item {
                    SettingsLoadStateCard(
                        RaftLucideIconName.Bell,
                        stringResource(Res.string.settings_state_unavailable),
                        state.reason.localizedUserFacingMessage(),
                        stringResource(Res.string.common_retry),
                        onRetry
                    )
                }
            is ScreenLoadState.Error ->
                item {
                    SettingsLoadStateCard(
                        RaftLucideIconName.TriangleAlert,
                        stringResource(Res.string.settings_error_notification),
                        state.error.localizedUserFacingMessage(),
                        stringResource(Res.string.common_retry),
                        onRetry,
                        traceId = state.error.traceId
                    )
                }
            is ScreenLoadState.NoPermission ->
                item {
                    SettingsLoadStateCard(
                        RaftLucideIconName.Lock,
                        stringResource(Res.string.settings_state_permission_required),
                        state.blocker.localizedUserFacingMessage(),
                        null,
                        onRetry,
                        traceId = state.blocker.traceId
                    )
                }
            is ScreenLoadState.Content -> {
                val snapshot = state.data
                val currentServer = servers.firstOrNull { it.current }
                if (serverOnly) {
                    item {
                        // The web's CurrentServerNotificationsCard; an older server without the
                        // unified settings keeps the previous workspace card.
                        val currentServerCard = accountSettings != null && currentServer != null
                        // The previous card starts with its section's label: the highlight reaches around it.
                        val shape = if (currentServerCard) SettingsSearchCardShape else SettingsSearchSectionShape
                        Box(Modifier.fillMaxWidth().settingsSearchAnchor("mute-server", shape)) {
                            if (currentServerCard && currentServer != null) {
                                SettingsNotificationCurrentServerCard(currentServer)
                            } else {
                                SettingsServerNotificationModeCard(
                                    snapshot = snapshot,
                                    actionState = actionState,
                                    onServerNotificationModeChange = onServerNotificationModeChange
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(bottomContentPadding)) }
                    return@LazyColumn
                }
                // Web order (NotificationSettingsSection): this device, pause and schedule, content,
                // servers.
                item {
                    SettingsPushStatusCard(
                        snapshot = snapshot,
                        actionState = actionState,
                        notificationPreferenceSnapshot = notificationPreferenceSnapshot,
                        preferenceBusy = preferenceBusy,
                        foregroundKeepAliveBusy = foregroundKeepAliveBusy,
                        foregroundMessageBannersBusy = foregroundMessageBannersBusy,
                        onNotificationPreferenceChange = onNotificationPreferenceChange,
                        onForegroundKeepAlivePreferenceChange = onForegroundKeepAlivePreferenceChange,
                        onForegroundMessageBannersChange = onForegroundMessageBannersChange,
                        onPermission = onPermission,
                        onSettings = onSettings,
                        onTest = onTest
                    )
                }
                if (accountSettings != null) {
                    item {
                        SettingsNotificationPauseSection(
                            settings = accountSettings,
                            saving = accountState.saving,
                            saveFailed = failedSection == SettingsNotificationsSaveSection.Schedule,
                            saveFailedTraceId = accountState.errorTraceId.takeIf { failedSection == SettingsNotificationsSaveSection.Schedule },
                            nowEpochMillis = now,
                            timeZoneId = zone,
                            onSave = { patch, onDone -> save(SettingsNotificationsSaveSection.Schedule, patch, onDone) }
                        )
                    }
                    item {
                        // The phone keeps a device copy of the preview for the text it builds itself:
                        // it saves through the settings store, which writes the account too.
                        val devicePreview = raftPlatformSupportsPushPreviewPrivacySetting() && snapshot.pushPreviewMode.available
                        SettingsNotificationContentSection(
                            settings = accountSettings,
                            previewMode = accountSettings.preview,
                            saving = accountState.saving || actionState?.action == MOBILE_ACTION_PUSH_PREVIEW_MODE && actionState.inProgress,
                            saveFailed =
                                failedSection == SettingsNotificationsSaveSection.Content ||
                                    actionState?.action == MOBILE_ACTION_PUSH_PREVIEW_MODE && actionState.errorCode != null,
                            saveFailedTraceId = accountState.errorTraceId.takeIf { failedSection == SettingsNotificationsSaveSection.Content },
                            onPreviewChange = { mode ->
                                if (devicePreview) {
                                    onPushPreviewModeChange(mode.wireName)
                                } else {
                                    save(SettingsNotificationsSaveSection.Content, RaftNotificationAccountSettingsPatch(previewMode = mode))
                                }
                            },
                            onSave = { patch -> save(SettingsNotificationsSaveSection.Content, patch) }
                        )
                    }
                    if (servers.isNotEmpty()) {
                        item { SettingsNotificationServersSection(servers) }
                    }
                } else {
                    item {
                        SettingsServerNotificationModeCard(
                            snapshot = snapshot,
                            actionState = actionState,
                            onServerNotificationModeChange = onServerNotificationModeChange
                        )
                    }
                    if (raftPlatformSupportsPushPreviewPrivacySetting() && snapshot.pushPreviewMode.available) {
                        item {
                            Box(Modifier.fillMaxWidth().settingsSearchAnchor("notification-preview", SettingsSearchCardShape)) {
                                SettingsPushPreviewModeCard(
                                    snapshot = snapshot,
                                    actionState = actionState,
                                    onPushPreviewModeChange = onPushPreviewModeChange
                                )
                            }
                        }
                    }
                }
                if (assistantChanges.isNotEmpty()) {
                    item {
                        AssistantSettingChangesSection(assistantChanges, currentServerId = assistantChangesSource?.serverId)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(bottomContentPadding)) }
    }
}

/** The card a failed account save shows its warning in. */
private enum class SettingsNotificationsSaveSection { Schedule, Content }

/**
 * This device (web `ThisDeviceCard`): what this device can do. The system permission, the device's
 * own switches and a test notification through the real push path.
 */
@Composable
private fun SettingsPushStatusCard(
    snapshot: SettingsMobileSnapshot,
    actionState: SharedSettingsActionState?,
    notificationPreferenceSnapshot: NotificationPreferenceSnapshot,
    preferenceBusy: Boolean,
    foregroundKeepAliveBusy: Boolean,
    foregroundMessageBannersBusy: Boolean,
    onNotificationPreferenceChange: (Boolean) -> Unit,
    onForegroundKeepAlivePreferenceChange: (Boolean) -> Unit,
    onForegroundMessageBannersChange: (Boolean) -> Unit,
    onPermission: () -> Unit,
    onSettings: () -> Unit,
    onTest: () -> Unit
) {
    val anyActionBusy = actionState?.inProgress == true
    val permissionGranted = settingsNotificationPermissionGranted(snapshot.notificationPermission.statusLabel)
    val permissionCopy =
        settingsNotificationPermissionCopy(
            permissionGranted = permissionGranted,
            permissionAvailable = snapshot.notificationPermission.available,
            settingsAvailable = snapshot.notificationSettings.available
        )
    val testRow =
        settingsTestNotificationRow(
            statusLabel = snapshot.testNotification.statusLabel,
            available = snapshot.testNotification.available && snapshot.sendTestEnabled,
            permissionGranted = permissionGranted
        )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsNotificationsSectionHeader(RaftLucideIconName.Bell, stringResource(Res.string.settings_notifications_device_section))
        // No permission control on this platform: no row (writing rule "What can't be done isn't explained").
        if (permissionCopy != null) {
            SettingsNotificationPermissionBanner(
                detail = settingsNotificationPermissionDetail(permissionCopy),
                permissionGranted = permissionGranted,
                permissionAvailable = snapshot.notificationPermission.available,
                settingsAvailable = snapshot.notificationSettings.available,
                busy = anyActionBusy,
                onPermission = onPermission,
                onSettings = onSettings
            )
        }
        if (actionState?.action in setOf(MOBILE_ACTION_PERMISSION, MOBILE_ACTION_SETTINGS) && actionState?.errorCode != null) {
            SettingsFormErrorText(actionState)
        }
        val backgroundControls = remember { RaftBackgroundConnectionControlsRegistry.installedControls() }
        if (backgroundControls != null) {
            SettingsFcmProbeStatusBanner(backgroundControls)
        }
        RaftListRowGroup {
            Box(Modifier.fillMaxWidth().settingsSearchAnchor("push-notifications")) {
                SettingsNotificationSwitchRow(
                    title = stringResource(Res.string.settings_notifications_message_title),
                    detail = stringResource(Res.string.settings_notifications_message_detail),
                    checked = notificationPreferenceSnapshot.enabled,
                    enabled = !preferenceBusy,
                    divider = false,
                    onCheckedChange = onNotificationPreferenceChange
                )
            }
            val backgroundPlan =
                remember(backgroundControls) {
                    settingsNotificationsBackgroundControlsPlan(
                        controls = backgroundControls,
                        platformSupportsBackgroundRealtime = raftPlatformSupportsBackgroundRealtime(),
                    )
                }
            if (backgroundPlan.mode != SettingsNotificationsBackgroundKeepAliveMode.None) {
                Column(Modifier.fillMaxWidth().settingsSearchAnchor(SETTINGS_NOTIFICATIONS_BACKGROUND_KEEP_ALIVE_ANCHOR)) {
                    when (backgroundPlan.mode) {
                        SettingsNotificationsBackgroundKeepAliveMode.NoPlayServicesFallback -> {
                            // Android without Google Play services: the same preference keeps the realtime connection
                            // alive from a foreground service, the only notification path such a device has.
                            SettingsNotificationSwitchRow(
                                title = stringResource(Res.string.settings_notifications_keep_connection_title),
                                detail = stringResource(Res.string.settings_notifications_keep_connection_detail),
                                checked = notificationPreferenceSnapshot.foregroundKeepAliveEnabled,
                                enabled = !foregroundKeepAliveBusy,
                                modifier = Modifier.testTag(SETTINGS_NOTIFICATIONS_KEEP_CONNECTION_ROW_TAG),
                                onCheckedChange = { enabled ->
                                    onForegroundKeepAlivePreferenceChange(enabled)
                                    if (
                                        enabled &&
                                        backgroundControls != null &&
                                        backgroundPlan.showBatteryExemptionRow &&
                                        !backgroundControls.isBatteryOptimizationExempt()
                                    ) {
                                        backgroundControls.requestBatteryOptimizationExemption()
                                    }
                                }
                            )
                        }
                        SettingsNotificationsBackgroundKeepAliveMode.RealtimeSwitchOnly -> {
                            if (backgroundPlan.showBackgroundRealtimeSwitch) {
                                SettingsNotificationSwitchRow(
                                    title = stringResource(Res.string.settings_notifications_background_realtime_title),
                                    detail = stringResource(Res.string.settings_notifications_background_realtime_detail, raftPlatformProductName()),
                                    checked = notificationPreferenceSnapshot.foregroundKeepAliveEnabled,
                                    enabled = !foregroundKeepAliveBusy,
                                    modifier = Modifier.testTag(SETTINGS_NOTIFICATIONS_BACKGROUND_REALTIME_ROW_TAG),
                                    onCheckedChange = onForegroundKeepAlivePreferenceChange
                                )
                            }
                        }
                        // On GMS (AndroidWithPlayServices), FCM delivers background notifications and
                        // direct-install APKs expose RaftDirectGmsKeepAliveOverrideRow for explicit FGS
                        // opt-in. Hide the non-FGS switch without deleting the persisted preference.
                        SettingsNotificationsBackgroundKeepAliveMode.AndroidWithPlayServices,
                        SettingsNotificationsBackgroundKeepAliveMode.None -> Unit
                    }
                    if (backgroundControls != null && backgroundPlan.showDirectGmsOverrideRow) {
                        RaftDirectGmsKeepAliveOverrideRow(
                            controls = backgroundControls,
                            permissionGranted = permissionGranted,
                            showBatteryExemptionRow = backgroundPlan.showBatteryExemptionRow,
                            onPermission = onPermission,
                        )
                    }
                    if (backgroundControls != null && backgroundPlan.showBatteryExemptionRow) {
                        RaftBackgroundConnectionBatteryRow(backgroundControls)
                    }
                    if (backgroundControls != null && backgroundPlan.showVendorBackgroundRow) {
                        RaftBackgroundVendorSettingsRow(
                            controls = backgroundControls,
                            guide = backgroundPlan.whitelistGuide,
                            useUnifiedTitle = !backgroundPlan.showBatteryExemptionRow,
                        )
                    }
                }
            }
            SettingsNotificationSwitchRow(
                title = stringResource(Res.string.settings_foreground_banners_title),
                detail = stringResource(Res.string.settings_foreground_banners_detail),
                checked = snapshot.foregroundMessageBanners.enabled,
                enabled = snapshot.foregroundMessageBanners.available && !foregroundMessageBannersBusy,
                onCheckedChange = onForegroundMessageBannersChange
            )
            when (testRow) {
                SettingsTestNotificationRow.Shown ->
                    SettingsNotificationActionRow(
                        title = stringResource(Res.string.settings_notifications_test_title),
                        detail = snapshot.testNotification.localizedTestNotificationDetail(),
                        status = snapshot.testNotification.localizedTestNotificationStatus(),
                        enabled = !anyActionBusy,
                        onClick = onTest
                    )
                // Will work once notifications are allowed: disabled, with only that step.
                SettingsTestNotificationRow.NeedsPermission ->
                    SettingsNotificationActionRow(
                        title = stringResource(Res.string.settings_notifications_test_title),
                        detail = stringResource(Res.string.settings_notifications_test_allow_permission),
                        status = null,
                        enabled = false,
                        onClick = onTest
                    )
                SettingsTestNotificationRow.Ready ->
                    SettingsNotificationActionRow(
                        title = stringResource(Res.string.settings_notifications_test_title),
                        detail = stringResource(Res.string.settings_notifications_test_detail),
                        status = stringResource(Res.string.settings_state_ready),
                        enabled = !anyActionBusy,
                        onClick = onTest
                    )
                SettingsTestNotificationRow.BlockedRetry ->
                    SettingsNotificationActionRow(
                        title = stringResource(Res.string.settings_notifications_test_title),
                        detail = stringResource(Res.string.settings_notifications_test_allow_permission),
                        status = stringResource(Res.string.settings_state_error),
                        enabled = !anyActionBusy,
                        onClick = onTest
                    )
                SettingsTestNotificationRow.Hidden -> Unit
            }
        }
        if (actionState?.action in setOf(
                MOBILE_ACTION_NOTIFICATION_PREFERENCE,
                MOBILE_ACTION_FOREGROUND_KEEP_ALIVE,
                MOBILE_ACTION_FOREGROUND_MESSAGE_BANNERS,
                MOBILE_ACTION_TEST_NOTIFICATION
            ) && actionState?.errorCode != null
        ) {
            SettingsFormErrorText(actionState)
        }
    }
}

/** A device setting that applies at once: ListRow plain with its switch (web `ListRow` + `Switch`). */
@Composable
private fun SettingsNotificationSwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    divider: Boolean = true,
    modifier: Modifier = Modifier,
) {
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        titleMaxLines = 2,
        description = detail,
        wrapDescription = true,
        divider = divider,
        modifier = modifier,
        trailing = { RaftSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, label = title) }
    )
}

internal fun settingsNotificationPermissionGranted(status: String): Boolean =
    status.trim().lowercase() in setOf("allowed", "granted", "enabled", "on")

internal enum class SettingsNotificationPermissionCopy {
    Allowed,
    Needed
}

/**
 * The permission row's state, or null when this platform has no permission control at all (neither
 * a request nor the system settings): then the row is hidden rather than explained.
 */
internal fun settingsNotificationPermissionCopy(
    permissionGranted: Boolean,
    permissionAvailable: Boolean,
    settingsAvailable: Boolean
): SettingsNotificationPermissionCopy? =
    when {
        permissionGranted -> SettingsNotificationPermissionCopy.Allowed
        permissionAvailable || settingsAvailable -> SettingsNotificationPermissionCopy.Needed
        else -> null
    }

@Composable
private fun settingsNotificationPermissionDetail(copy: SettingsNotificationPermissionCopy): String =
    when (copy) {
        SettingsNotificationPermissionCopy.Allowed ->
            stringResource(Res.string.settings_notifications_permission_allowed_detail)
        SettingsNotificationPermissionCopy.Needed ->
            stringResource(Res.string.settings_notifications_permission_open_settings, raftPlatformProductName())
    }

internal enum class SettingsTestNotificationRow {
    /** Sendable (or showing the last send's outcome). */
    Shown,
    /**
     * The last send failed for permission (Denied / Disabled) but notifications are allowed now:
     * sendable again, drawn as Ready rather than with that stale outcome.
     */
    Ready,
    /** Can't send until notifications are allowed: disabled, with that one step. */
    NeedsPermission,
    /**
     * The last send found Raft's notification channel blocked: the row the person just tapped
     * stays, with the step and an error status, and can be tapped again once they allow it.
     */
    BlockedRetry,
    /** Can't send here for any other reason: not shown. */
    Hidden
}

/**
 * The row starts from the platform's answer ([available]: this host can post a test). A host that
 * can't, with notification permission missing, shows the step disabled; for any other reason no
 * row. Once a send has run, its outcome keeps the row: Denied / Disabled turn it into the disabled
 * step only while permission is still missing (allowing it makes the row Ready again, without
 * reopening the page), a blocked channel into the step with Retry.
 */
internal fun settingsTestNotificationRow(
    statusLabel: String,
    available: Boolean,
    permissionGranted: Boolean
): SettingsTestNotificationRow {
    val status = statusLabel.trim().lowercase()
    return when {
        available && status == "blocked" -> SettingsTestNotificationRow.BlockedRetry
        available && (status == "denied" || status == "disabled") ->
            if (permissionGranted) SettingsTestNotificationRow.Ready else SettingsTestNotificationRow.NeedsPermission
        available && settingsTestNotificationCopy(statusLabel, available) != SettingsTestNotificationCopy.Unavailable ->
            SettingsTestNotificationRow.Shown
        !permissionGranted -> SettingsTestNotificationRow.NeedsPermission
        else -> SettingsTestNotificationRow.Hidden
    }
}

internal enum class SettingsTestNotificationCopy {
    Ready,
    Sent,
    Requested,
    Unavailable,
    Error
}

internal fun settingsTestNotificationCopy(
    statusLabel: String,
    available: Boolean
): SettingsTestNotificationCopy =
    when (statusLabel.trim().lowercase()) {
        "sent", "done", "opened" -> SettingsTestNotificationCopy.Sent
        "requested" -> SettingsTestNotificationCopy.Requested
        "unsupported", "unavailable", "disabled", "blocked", "denied" ->
            SettingsTestNotificationCopy.Unavailable
        "error", "failed", "failure" -> SettingsTestNotificationCopy.Error
        else -> if (available) SettingsTestNotificationCopy.Ready else SettingsTestNotificationCopy.Unavailable
    }

@Composable
private fun build.raft.app.data.SettingsMobileActionSnapshot.localizedTestNotificationStatus(): String =
    when (settingsTestNotificationCopy(statusLabel, available)) {
        SettingsTestNotificationCopy.Ready -> stringResource(Res.string.settings_state_ready)
        SettingsTestNotificationCopy.Sent -> stringResource(Res.string.settings_notifications_test_status_sent)
        SettingsTestNotificationCopy.Requested -> stringResource(Res.string.settings_notifications_test_status_requested)
        SettingsTestNotificationCopy.Unavailable -> stringResource(Res.string.settings_state_unavailable)
        SettingsTestNotificationCopy.Error -> stringResource(Res.string.settings_state_error)
    }

@Composable
private fun build.raft.app.data.SettingsMobileActionSnapshot.localizedTestNotificationDetail(): String =
    when (settingsTestNotificationCopy(statusLabel, available)) {
        SettingsTestNotificationCopy.Ready -> stringResource(Res.string.settings_notifications_test_detail)
        SettingsTestNotificationCopy.Sent -> stringResource(Res.string.settings_notifications_test_sent_detail)
        SettingsTestNotificationCopy.Requested -> stringResource(Res.string.settings_notifications_test_requested_detail)
        SettingsTestNotificationCopy.Unavailable -> stringResource(Res.string.settings_notifications_test_allow_permission)
        SettingsTestNotificationCopy.Error -> stringResource(Res.string.settings_notifications_test_error_detail)
    }

@Composable
private fun SettingsNotificationSectionLabel(label: String) {
    Text(
        // raft-ui section titles keep source case.
        text = label,
        style = RaftType.SectionLabel.copy(color = RaftColor.ForegroundHint, letterSpacing = 0.sp),
        color = RaftColor.ForegroundHint,
        modifier = Modifier.fillMaxWidth().padding(start = 2.dp, top = 4.dp, bottom = 2.dp)
    )
}

@Composable
private fun SettingsNotificationPermissionBanner(
    detail: String,
    permissionGranted: Boolean,
    permissionAvailable: Boolean,
    settingsAvailable: Boolean,
    busy: Boolean,
    onPermission: () -> Unit,
    onSettings: () -> Unit
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftCardSurface(fill = if (permissionGranted) RaftColor.SuccessSoft else RaftColor.BrandSoft)
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .raftClickable(onClick = onSettings, enabled = settingsAvailable && !busy, tier = RaftHoverTier.Subtle),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RaftLucideIcon(
                if (permissionGranted) RaftLucideIconName.ShieldCheck else RaftLucideIconName.Bell,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text =
                        if (permissionGranted) {
                            stringResource(Res.string.settings_notifications_permission_allowed)
                        } else {
                            stringResource(Res.string.settings_notifications_permission_needed)
                        },
                    style = RaftType.Button.copy(color = RaftColor.TextBlack),
                    color = RaftColor.TextBlack,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = detail,
                    style = RaftType.Caption.copy(color = RaftColor.TextBlack),
                    color = RaftColor.TextBlack,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            RaftLucideIcon(RaftLucideIconName.ChevronRight, modifier = Modifier.size(18.dp))
        }
        if (!permissionGranted) {
            RaftButton(
                text = stringResource(Res.string.settings_notifications_request_permission),
                onClick = onPermission,
                enabled = permissionAvailable && !busy,
                size = RaftButtonSize.Md,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Bell) }
            )
        }
    }
}

@Composable
private fun SettingsNotificationPreferenceGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().raftCardSurface(),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        content = content
    )
}

@Composable
private fun SettingsNotificationActionRow(
    title: String,
    detail: String,
    status: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: RaftLucideIconName = RaftLucideIconName.Send,
) {
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        titleMaxLines = 2,
        description = detail,
        wrapDescription = true,
        divider = true,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier,
        trailing = {
            if (status != null) RaftListRowValue(status)
            RaftLucideIcon(trailingIcon, modifier = Modifier.size(18.dp), color = raftArgbHex(RaftTheme.colors.foregroundHint))
        }
    )
}

/** Anchor id used when jumping from the background-kill notice banner into Settings › Notifications. */
internal const val SETTINGS_NOTIFICATIONS_BACKGROUND_KEEP_ALIVE_ANCHOR = "background-keep-alive"
internal const val SETTINGS_NOTIFICATIONS_KEEP_CONNECTION_ROW_TAG = "settings_notifications_keep_connection_row"
internal const val SETTINGS_NOTIFICATIONS_BACKGROUND_REALTIME_ROW_TAG = "settings_notifications_background_realtime_row"
internal const val SETTINGS_NOTIFICATIONS_DIRECT_GMS_OVERRIDE_ROW_TAG = "settings_notifications_direct_gms_override_row"
internal const val SETTINGS_NOTIFICATIONS_BATTERY_OPTIMIZATION_ROW_TAG = "settings_notifications_battery_optimization_row"
internal const val SETTINGS_NOTIFICATIONS_VENDOR_BACKGROUND_ROW_TAG = "settings_notifications_vendor_background_row"
internal const val SETTINGS_NOTIFICATIONS_PLAY_FCM_UNREACHABLE_NOTICE_TAG = "settings_notifications_play_fcm_unreachable_notice"
internal const val SETTINGS_NOTIFICATIONS_DIRECT_FCM_FALLBACK_ACTIVE_NOTICE_TAG = "settings_notifications_direct_fcm_fallback_active_notice"

/**
 * Surfaces the probed FCM reachability status (`mobile_fcm_probe_v0`, `#proj-mobile:#379`):
 * - Google Play build + probed unreachable: gentle dismissible notice explaining Google push
 *   notifications cannot be reached on the current network (without mentioning sideloading).
 * - Direct-install APK + automatic fallback active: non-dismissible status banner reflecting that
 *   the automatic background connection is active.
 * - Flag off / reachable / no-GMS / non-Android: renders nothing.
 */
@Composable
private fun SettingsFcmProbeStatusBanner(controls: RaftBackgroundConnectionControls) {
    val probeStatus by controls.fcmProbeUiStatusState.collectAsState()
    when (probeStatus) {
        RaftFcmProbeUiStatus.None -> Unit
        RaftFcmProbeUiStatus.PlayPushUnreachableNotice -> {
            RaftBanner(
                title = stringResource(Res.string.settings_notifications_play_push_unreachable_title),
                description = stringResource(Res.string.settings_notifications_play_push_unreachable_body),
                status = RaftBannerStatus.Info,
                onDismiss = { controls.dismissPlayFcmUnreachableNotice() },
                dismissLabel = stringResource(Res.string.common_dismiss),
                modifier = Modifier.fillMaxWidth().testTag(SETTINGS_NOTIFICATIONS_PLAY_FCM_UNREACHABLE_NOTICE_TAG),
            )
        }
        RaftFcmProbeUiStatus.DirectAutoFallbackActive -> {
            RaftBanner(
                title = stringResource(Res.string.settings_notifications_direct_fcm_fallback_active_title),
                description = stringResource(Res.string.settings_notifications_direct_fcm_fallback_active_body),
                status = RaftBannerStatus.Info,
                onDismiss = null,
                modifier = Modifier.fillMaxWidth().testTag(SETTINGS_NOTIFICATIONS_DIRECT_FCM_FALLBACK_ACTIVE_NOTICE_TAG),
            )
        }
    }
}

internal enum class SettingsNotificationsBackgroundKeepAliveMode {
    /** Non-Android hosts (iOS / desktop) with no background keep-alive controls. */
    None,

    /** Android test/fixture surface without installed host controls (switch only). */
    RealtimeSwitchOnly,

    /** Android without Google Play services: foreground-service keep-connection switch + keep-alive rows. */
    NoPlayServicesFallback,

    /** Android with Google Play services / GMS (direct or Play): FCM + keep-alive rows (no non-FGS switch). */
    AndroidWithPlayServices,
}

internal data class SettingsNotificationsBackgroundControlsPlan(
    val mode: SettingsNotificationsBackgroundKeepAliveMode,
    /**
     * Show the non-FGS "Stay connected in the background" switch. Hidden on
     * [SettingsNotificationsBackgroundKeepAliveMode.AndroidWithPlayServices] (GMS uses FCM, and
     * direct-install APKs already expose [showDirectGmsOverrideRow] for explicit FGS opt-in).
     * Persisted `notifications:foreground_keep_alive_enabled` storage is left untouched.
     */
    val showBackgroundRealtimeSwitch: Boolean = mode == SettingsNotificationsBackgroundKeepAliveMode.RealtimeSwitchOnly,
    /**
     * Show the direct-install Android APK opt-in foreground-service keep-alive override when GMS
     * is available (for networks where FCM cannot be reached). Always false on Google Play builds,
     * no-GMS devices, iOS, and desktop.
     */
    val showDirectGmsOverrideRow: Boolean = false,
    /** Show the direct battery-optimization exemption row (direct/non-Play builds declaring the permission). */
    val showBatteryExemptionRow: Boolean,
    /**
     * Show the OEM / system background settings row. On direct builds this appears alongside the
     * battery exemption row when a device-specific OEM whitelist guide applies; on Play builds
     * (where the direct battery prompt is removed) it serves as the single unified "Allow running
     * in background" entry for every Android device.
     */
    val showVendorBackgroundRow: Boolean,
    val whitelistGuide: RaftBackgroundWhitelistGuide,
)

internal fun settingsNotificationsBackgroundControlsPlan(
    controls: RaftBackgroundConnectionControls?,
    platformSupportsBackgroundRealtime: Boolean,
): SettingsNotificationsBackgroundControlsPlan {
    if (controls == null) {
        val mode =
            if (platformSupportsBackgroundRealtime) {
                SettingsNotificationsBackgroundKeepAliveMode.RealtimeSwitchOnly
            } else {
                SettingsNotificationsBackgroundKeepAliveMode.None
            }
        return SettingsNotificationsBackgroundControlsPlan(
            mode = mode,
            showBackgroundRealtimeSwitch = mode == SettingsNotificationsBackgroundKeepAliveMode.RealtimeSwitchOnly,
            showDirectGmsOverrideRow = false,
            showBatteryExemptionRow = false,
            showVendorBackgroundRow = false,
            whitelistGuide = RaftBackgroundWhitelistGuide.AppDetails,
        )
    }
    val fallbackOffered = runCatching { controls.isOffered() }.getOrDefault(false)
    val canOverrideWithForegroundService =
        !fallbackOffered && runCatching { controls.canOverrideWithForegroundService() }.getOrDefault(false)
    val canRequestBattery = runCatching { controls.canRequestBatteryOptimizationExemption() }.getOrDefault(false)
    val guide = runCatching { controls.whitelistGuide() }.getOrDefault(RaftBackgroundWhitelistGuide.AppDetails)
    val hasOemWhitelist = guide != RaftBackgroundWhitelistGuide.AppDetails
    return SettingsNotificationsBackgroundControlsPlan(
        mode =
            if (fallbackOffered) {
                SettingsNotificationsBackgroundKeepAliveMode.NoPlayServicesFallback
            } else {
                SettingsNotificationsBackgroundKeepAliveMode.AndroidWithPlayServices
            },
        showBackgroundRealtimeSwitch = false,
        showDirectGmsOverrideRow = canOverrideWithForegroundService,
        showBatteryExemptionRow = canRequestBattery,
        showVendorBackgroundRow = if (canRequestBattery) hasOemWhitelist else true,
        whitelistGuide = guide,
    )
}

/**
 * Direct-install APK opt-in switch when GMS is available but FCM cannot be reached on the user's
 * network. Never rendered on Google Play builds, no-GMS devices, iOS, or desktop.
 */
@Composable
private fun RaftDirectGmsKeepAliveOverrideRow(
    controls: RaftBackgroundConnectionControls,
    permissionGranted: Boolean,
    showBatteryExemptionRow: Boolean,
    onPermission: () -> Unit,
) {
    val overrideEnabled by controls.directGmsKeepAliveOverrideState.collectAsState()
    SettingsNotificationSwitchRow(
        title = stringResource(Res.string.settings_notifications_direct_keep_connection_title),
        detail = stringResource(Res.string.settings_notifications_direct_keep_connection_detail),
        checked = overrideEnabled,
        enabled = true,
        modifier = Modifier.testTag(SETTINGS_NOTIFICATIONS_DIRECT_GMS_OVERRIDE_ROW_TAG),
        onCheckedChange = { enabled ->
            controls.setDirectGmsKeepAliveOverrideEnabled(enabled)
            if (enabled) {
                if (!permissionGranted) {
                    onPermission()
                } else if (showBatteryExemptionRow && !controls.isBatteryOptimizationExempt()) {
                    controls.requestBatteryOptimizationExemption()
                }
            }
        },
    )
}

/**
 * Direct battery-optimization row for Android builds that declare `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
 * The exemption is only ever requested from a tap here or on the switch above; the host re-reads the status
 * when the app resumes (the system prompt returns without a callback), so nothing polls here.
 */
@Composable
private fun RaftBackgroundConnectionBatteryRow(controls: RaftBackgroundConnectionControls) {
    val exempt by controls.batteryOptimizationExemptState.collectAsState()
    SettingsNotificationActionRow(
        title = stringResource(Res.string.settings_notifications_battery_optimization_title),
        detail = stringResource(Res.string.settings_notifications_battery_optimization_detail),
        status =
            if (exempt) {
                stringResource(Res.string.settings_notifications_battery_optimization_allowed)
            } else {
                stringResource(Res.string.settings_notifications_battery_optimization_request)
            },
        enabled = !exempt,
        onClick = { controls.requestBatteryOptimizationExemption() },
        modifier = Modifier.testTag(SETTINGS_NOTIFICATIONS_BATTERY_OPTIMIZATION_ROW_TAG),
        trailingIcon = RaftLucideIconName.ChevronRight,
    )
}

/**
 * OEM / system background management row inside Settings › Notifications.
 * Routes through the unified Android launcher (OEM auto-start -> system battery optimization
 * settings -> App Info), safe on both direct and Google Play builds.
 */
@Composable
private fun RaftBackgroundVendorSettingsRow(
    controls: RaftBackgroundConnectionControls,
    guide: RaftBackgroundWhitelistGuide,
    useUnifiedTitle: Boolean,
) {
    val title =
        if (useUnifiedTitle) {
            stringResource(Res.string.settings_notifications_battery_optimization_title)
        } else {
            stringResource(Res.string.settings_notifications_vendor_background_title)
        }
    val detail =
        when (guide) {
            RaftBackgroundWhitelistGuide.HuaweiAppLaunch ->
                stringResource(Res.string.settings_notifications_vendor_background_detail_huawei)
            RaftBackgroundWhitelistGuide.LenovoZui ->
                stringResource(Res.string.settings_notifications_vendor_background_detail_lenovo)
            RaftBackgroundWhitelistGuide.VendorSettings ->
                stringResource(Res.string.settings_notifications_vendor_background_detail_vendor)
            RaftBackgroundWhitelistGuide.AppDetails ->
                stringResource(Res.string.settings_notifications_vendor_background_detail_app_details)
        }
    SettingsNotificationActionRow(
        title = title,
        detail = detail,
        status = stringResource(Res.string.common_open),
        enabled = true,
        onClick = { controls.openVendorBackgroundSettings() },
        modifier = Modifier.testTag(SETTINGS_NOTIFICATIONS_VENDOR_BACKGROUND_ROW_TAG),
        trailingIcon = RaftLucideIconName.ChevronRight,
    )
}

@Composable
internal fun SettingsNotificationToggleRow(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                style = RaftType.Button.copy(color = RaftColor.TextBlack),
                color = RaftColor.TextBlack,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            SettingsFormDetailText(detail)
        }
        RaftSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SettingsServerNotificationModeCard(
    snapshot: SettingsMobileSnapshot,
    actionState: SharedSettingsActionState?,
    onServerNotificationModeChange: (String) -> Unit
) {
    val busy = actionState?.action == MOBILE_ACTION_SERVER_MUTE && actionState.inProgress
    val preference = snapshot.serverNotificationMode
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsNotificationSectionLabel(stringResource(Res.string.settings_notifications_workspace))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            preference.options.mapNotNull { option -> ServerPushMode.fromWire(option.key) }.forEach { mode ->
                SettingsServerSelectRow(
                    title = mode.settingsNotificationModeTitle(),
                    detail = mode.settingsNotificationModeDetail(),
                    selected = preference.selectedKey == mode.wireName,
                    enabled = preference.available && !busy,
                    onClick = { onServerNotificationModeChange(mode.wireName) }
                )
            }
        }
        if (!preference.available) {
            // The live value did not load: the rows show the last-known mode (or none), read-only.
            SettingsFormDetailText(stringResource(Res.string.settings_notifications_mode_unavailable))
        }
        if (actionState?.action == MOBILE_ACTION_SERVER_MUTE && actionState.errorCode != null) {
            SettingsFormErrorText(actionState)
        }
    }
}

@Composable
private fun SettingsPushPreviewModeCard(
    snapshot: SettingsMobileSnapshot,
    actionState: SharedSettingsActionState?,
    onPushPreviewModeChange: (String) -> Unit
) {
    val busy = actionState?.action == MOBILE_ACTION_PUSH_PREVIEW_MODE && actionState.inProgress
    val preference = snapshot.pushPreviewMode
    SettingsNotificationPreferenceGroup {
        // Inside the card like its sibling rows: the same 14/12 inset and the row title type
        // (artin 2026-10-21: the label and control ran flush against the card's edge).
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = stringResource(Res.string.settings_notifications_preview_mode_title),
                style = RaftType.Button.copy(color = RaftColor.TextBlack),
                color = RaftColor.TextBlack,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            SettingsFormDetailText(stringResource(Res.string.settings_notifications_preview_mode_detail))
        }
        SettingsSegmentedControlField(
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            fillWidth = true,
            selectedValue = preference.selectedKey,
            options =
                PushPreviewMode.entries.map { mode ->
                    SegmentedControlOption(
                        mode.wireName,
                        stringResource(mode.settingsPreviewModeLabel()),
                        mode.settingsPreviewModeIcon(),
                    )
                },
            enabled = preference.available && !busy,
            onValueSelected = { onPushPreviewModeChange(it) },
        )
        if (actionState?.action == MOBILE_ACTION_PUSH_PREVIEW_MODE && actionState.errorCode != null) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                SettingsFormErrorText(actionState)
            }
        }
    }
}

internal fun PushPreviewMode.settingsPreviewModeIcon(): RaftLucideIconName =
    when (this) {
        PushPreviewMode.Full -> RaftLucideIconName.Eye
        PushPreviewMode.SenderOnly -> RaftLucideIconName.MessageSquare
        PushPreviewMode.Hidden -> RaftLucideIconName.EyeOff
    }

internal fun PushPreviewMode.settingsPreviewModeLabel(): StringResource =
    when (this) {
        PushPreviewMode.Full -> Res.string.settings_notifications_preview_mode_full
        PushPreviewMode.SenderOnly -> Res.string.settings_notifications_preview_mode_sender_only
        PushPreviewMode.Hidden -> Res.string.settings_notifications_preview_mode_hidden
    }

@Composable
private fun ServerPushMode.settingsNotificationModeTitle(): String =
    when (this) {
        ServerPushMode.All -> stringResource(Res.string.settings_notifications_mode_all)
        ServerPushMode.Mentions -> stringResource(Res.string.settings_notifications_mode_mentions)
        ServerPushMode.None -> stringResource(Res.string.settings_notifications_mode_none)
    }

@Composable
private fun ServerPushMode.settingsNotificationModeDetail(): String =
    when (this) {
        ServerPushMode.All -> stringResource(Res.string.settings_notifications_mode_all_detail)
        ServerPushMode.Mentions -> stringResource(Res.string.settings_notifications_mode_mentions_detail)
        ServerPushMode.None -> stringResource(Res.string.settings_notifications_mode_none_detail)
    }

/**
 * The PATCH for picking [option], or null when it is already the stored wire value. An unknown
 * stored value shows as Inactive, so picking Inactive still writes it.
 */
internal fun settingsMobileDelayPatch(
    settings: RaftNotificationAccountSettings,
    option: RaftNotificationMobileDelay
): RaftNotificationAccountSettingsPatch? =
    if (settings.mobileDelay == null || settings.mobileDelay == option.wireName) {
        null
    } else {
        RaftNotificationAccountSettingsPatch(mobileDelay = option)
    }

@Composable
internal fun RaftNotificationMobileDelay.localizedMobileDelayLabel(): String =
    when (this) {
        RaftNotificationMobileDelay.Always -> stringResource(Res.string.settings_notifications_mobile_delay_always)
        RaftNotificationMobileDelay.Inactive -> stringResource(Res.string.settings_notifications_mobile_delay_inactive)
        RaftNotificationMobileDelay.Minutes1 -> stringResource(Res.string.settings_notifications_mobile_delay_minute_1)
        else -> stringResource(Res.string.settings_notifications_mobile_delay_minutes, minutes ?: 0)
    }
