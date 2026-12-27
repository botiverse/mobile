package build.raft.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.NetworkOrphanedJointChannelsDataSource
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.ServerJointConnection
import build.raft.app.data.SharedOrphanedJointChannelsIntent
import build.raft.app.data.SharedOrphanedJointChannelsState
import build.raft.app.data.SharedOrphanedJointChannelsStore
import build.raft.app.data.serverRoleCanFederateChannels
import build.raft.app.members.memberRemovalImpactJoinLocalized
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroupItem
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * Settings › Server's Orphaned joint channels (web
 * `components/settings/OrphanedJointChannelsSection.tsx`), between Archived channels and Archived
 * agents as the web's ServerTabContent orders them. Shown to owner/admin only when at least one
 * non-host joint channel connected to this server has zero local members.
 */

internal const val SettingsOrphanedJointChannelsSectionTag = "orphaned-joint-channels-section"
internal const val SettingsOrphanedJointChannelsToggleTag = "orphaned-joint-channels-section-toggle"
internal const val SettingsOrphanedJointChannelsErrorTag = "orphaned-joint-channels-error"
internal const val SettingsOrphanedJointChannelsConfirmDialogTag = "orphaned-joint-channels-confirm-dialog"
internal const val SettingsOrphanedJointChannelsConfirmButtonTag = "orphaned-joint-channels-confirm-button"

internal fun settingsOrphanedJointChannelRowTag(id: String) = "orphaned-joint-channel-row-$id"

internal fun settingsOrphanedJointChannelDisconnectTag(id: String) = "orphaned-joint-channel-disconnect-$id"

internal class SettingsOrphanedJointChannelsUi(
    val state: SharedOrphanedJointChannelsState,
    val serverName: String,
    val canFederate: Boolean,
    val dispatch: (SharedOrphanedJointChannelsIntent) -> Unit,
)

internal val SettingsOrphanedJointChannelsUi.visible: Boolean
    get() = canFederate && state.orphaned.isNotEmpty()

@Composable
internal fun rememberSettingsOrphanedJointChannels(
    networkClient: RaftNetworkClient?,
    serverId: String?,
    serverName: String,
    role: String?,
    onToast: (String) -> Unit = {},
    onChannelDisconnected: () -> Unit = {},
): SettingsOrphanedJointChannelsUi? {
    if (networkClient == null) return null
    val scope = rememberCoroutineScope()
    val store =
        remember(networkClient, scope) {
            SharedOrphanedJointChannelsStore(NetworkOrphanedJointChannelsDataSource(networkClient), scope)
        }
    val canFederate = serverRoleCanFederateChannels(role)
    LaunchedEffect(store, serverId, canFederate) {
        store.dispatch(SharedOrphanedJointChannelsIntent.Load(serverId = serverId, canFederate = canFederate))
    }
    val latestServerName by rememberUpdatedState(serverName)
    val latestOnToast by rememberUpdatedState(onToast)
    val latestOnChannelDisconnected by rememberUpdatedState(onChannelDisconnected)
    val state by store.state.collectAsState()
    val toast = state.disconnectedToast
    LaunchedEffect(toast?.id) {
        val pending = toast ?: return@LaunchedEffect
        val message =
            Res.string.joint_disconnected_toast.format(latestServerName, pending.channelName).resolve()
        latestOnToast(message)
        latestOnChannelDisconnected()
        store.dispatch(SharedOrphanedJointChannelsIntent.ConsumeToast(pending.id))
    }
    return SettingsOrphanedJointChannelsUi(
        state = state,
        serverName = serverName,
        canFederate = canFederate,
        dispatch = store::dispatch,
    )
}

@Composable
internal fun SettingsOrphanedJointChannelsSection(
    ui: SettingsOrphanedJointChannelsUi,
    forceExpanded: Boolean = false,
) {
    if (!ui.visible) return
    val state = ui.state
    RaftDesignSystemTheme {
        SettingsFormSection(
            iconName = RaftLucideIconName.GitBranch,
            title = stringResource(Res.string.settings_orphaned_joint_channels_title),
            count = state.orphaned.size,
            collapsible = true,
            initiallyExpanded = forceExpanded || state.orphaned.size <= SettingsArchiveDefaultCollapsedThreshold,
            headerTestTag = SettingsOrphanedJointChannelsToggleTag,
            modifier =
                Modifier
                    .testTag(SettingsOrphanedJointChannelsSectionTag)
                    .settingsSearchAnchor("orphaned-joint-channels"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RaftText(
                    text = stringResource(Res.string.settings_orphaned_joint_channels_description, ui.serverName),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
                val error =
                    state.disconnectError
                        ?: if (state.disconnectFailedGeneric) {
                            stringResource(Res.string.settings_orphaned_joint_channels_failed_disconnect)
                        } else {
                            null
                        }
                error?.let { message ->
                    RaftBanner(
                        description = message,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        modifier = Modifier.testTag(SettingsOrphanedJointChannelsErrorTag),
                    )
                }
                RaftListRowGroup(Modifier.fillMaxWidth()) {
                    state.orphaned.forEachIndexed { index, connection ->
                        SettingsOrphanedJointChannelRow(
                            connection = connection,
                            currentServerId = state.serverId,
                            divider = index > 0,
                            enabled = state.confirmingChannelId == null && state.disconnectingChannelId == null,
                            onDisconnectClick = {
                                ui.dispatch(SharedOrphanedJointChannelsIntent.OpenConfirm(connection.channelId))
                            },
                        )
                    }
                }
            }
        }
    }
    SettingsOrphanedJointChannelsConfirmDialog(ui)
}

internal fun LazyListScope.settingsOrphanedJointChannelsItems(
    ui: SettingsOrphanedJointChannelsUi,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
) {
    if (!ui.visible) return
    val state = ui.state
    item(
        key = "$SettingsOrphanedJointChannelsSectionTag-header",
        contentType = SettingsLazySectionHeaderContentType,
    ) {
        RaftDesignSystemTheme {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(SettingsOrphanedJointChannelsSectionTag)
                        .settingsSearchAnchor("orphaned-joint-channels"),
            ) {
                SettingsServerSectionHeader(
                    iconName = RaftLucideIconName.GitBranch,
                    title = stringResource(Res.string.settings_orphaned_joint_channels_title),
                    count = state.orphaned.size,
                    expanded = expanded,
                    onToggleExpanded = onToggleExpanded,
                    headerTestTag = SettingsOrphanedJointChannelsToggleTag,
                )
            }
        }
    }
    if (!expanded) return
    item(
        key = "$SettingsOrphanedJointChannelsSectionTag-preamble",
        contentType = SettingsLazySectionPreambleContentType,
    ) {
        RaftDesignSystemTheme {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RaftText(
                    text = stringResource(Res.string.settings_orphaned_joint_channels_description, ui.serverName),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
                val error =
                    state.disconnectError
                        ?: if (state.disconnectFailedGeneric) {
                            stringResource(Res.string.settings_orphaned_joint_channels_failed_disconnect)
                        } else {
                            null
                        }
                error?.let { message ->
                    RaftBanner(
                        description = message,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        modifier = Modifier.testTag(SettingsOrphanedJointChannelsErrorTag),
                    )
                }
            }
        }
    }
    item(
        key = "$SettingsOrphanedJointChannelsSectionTag-list-gap",
        contentType = SettingsLazySectionSpacerContentType,
    ) {
        Spacer(Modifier.height(12.dp))
    }
    itemsIndexed(
        items = state.orphaned,
        key = { _, connection -> "orphaned-joint-channel-${connection.channelId}" },
        contentType = { _, _ -> "settings-orphaned-joint-channel-row" },
    ) { index, connection ->
        RaftDesignSystemTheme {
            RaftListRowGroupItem(index = index, count = state.orphaned.size) {
                SettingsOrphanedJointChannelRow(
                    connection = connection,
                    currentServerId = state.serverId,
                    divider = index > 0,
                    enabled = state.confirmingChannelId == null && state.disconnectingChannelId == null,
                    onDisconnectClick = {
                        ui.dispatch(SharedOrphanedJointChannelsIntent.OpenConfirm(connection.channelId))
                    },
                )
            }
        }
    }
}

@Composable
internal fun SettingsOrphanedJointChannelsConfirmDialog(ui: SettingsOrphanedJointChannelsUi) {
    if (!ui.visible) return
    val state = ui.state
    val confirming = state.confirmingChannel ?: return
    val disconnecting = state.disconnectingChannelId == confirming.channelId
    RaftDesignSystemTheme {
        RaftDialog(
            onDismissRequest = {
                if (!disconnecting) ui.dispatch(SharedOrphanedJointChannelsIntent.DismissConfirm)
            },
            title = stringResource(Res.string.joint_disconnect_title),
            modifier = Modifier.testTag(SettingsOrphanedJointChannelsConfirmDialogTag),
            description = stringResource(Res.string.joint_disconnect_confirm, confirming.name),
            dismissOnClickOutside = !disconnecting,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = { ui.dispatch(SharedOrphanedJointChannelsIntent.DismissConfirm) },
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !disconnecting,
                )
                RaftButton(
                    text = stringResource(Res.string.joint_disconnect_action),
                    onClick = { ui.dispatch(SharedOrphanedJointChannelsIntent.ConfirmDisconnect) },
                    variant = RaftButtonVariant.Danger,
                    size = RaftButtonSize.Lg,
                    enabled = !disconnecting,
                    loading = disconnecting,
                    loadingLabel = stringResource(Res.string.joint_disconnecting),
                    modifier = Modifier.testTag(SettingsOrphanedJointChannelsConfirmButtonTag),
                )
            },
        )
    }
}

@Composable
private fun SettingsOrphanedJointChannelRow(
    connection: ServerJointConnection,
    currentServerId: String?,
    divider: Boolean,
    enabled: Boolean,
    onDisconnectClick: () -> Unit,
) {
    val otherServers =
        remember(connection.servers, currentServerId) {
            connection.servers
                .filter { it.serverId != currentServerId }
                .map { it.name.trim() }
                .filter { it.isNotEmpty() }
        }
    val subtitle =
        if (otherServers.isNotEmpty()) {
            stringResource(
                Res.string.settings_orphaned_joint_channels_metadata,
                memberRemovalImpactJoinLocalized(otherServers),
            )
        } else {
            stringResource(Res.string.settings_orphaned_joint_channels_metadata_no_servers)
        }
    val disconnectLabel = stringResource(Res.string.settings_orphaned_joint_channels_disconnect_label, connection.name)
    RaftListRow(
        title = stringResource(Res.string.settings_orphaned_joint_channels_channel_name, connection.name),
        modifier = Modifier.testTag(settingsOrphanedJointChannelRowTag(connection.channelId)),
        variant = RaftListRowVariant.Plain,
        divider = divider,
        subtitle = subtitle,
        leading = {
            RaftIconTile(size = RaftIconTileSize.Sm) {
                RaftSlotIcon(RaftLucideIconName.GitBranch, size = RaftIconTileSize.Sm.icon)
            }
        },
        trailing = {
            RaftButton(
                text = stringResource(Res.string.joint_disconnect_action),
                onClick = onDisconnectClick,
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Unplug) },
                enabled = enabled,
                modifier =
                    Modifier
                        .testTag(settingsOrphanedJointChannelDisconnectTag(connection.channelId))
                        .semantics { contentDescription = disconnectLabel },
            )
        },
    )
}
