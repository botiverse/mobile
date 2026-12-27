package build.raft.app

import build.raft.app.resources.*
import build.raft.app.settings.ImBridgeConnectionSection
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.settings.openRaftUpgradeDialog
import build.raft.app.settings.openSettingsBillingPage
import build.raft.app.settings.openSettingsImBridgesPage
import build.raft.app.settings.settingsBillingOffersUpgrade
import build.raft.app.settings.settingsImBridgesEnabledProviders
import build.raft.app.shell.authenticatedRouteOwnerOrNull
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.raftShellStoreScope
import build.raft.app.shell.raftTopSafeAreaPadding
import build.raft.app.shell.withRaftConversationServer
import build.raft.app.thread.ArchivedNameCollisionBanner
import build.raft.app.thread.ChannelProfileUpdateStatus
import build.raft.app.thread.RaftLongMessageCollapseConversationSetting
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadSettingsAction
import build.raft.app.thread.THREAD_MEMBERS_INITIAL_VIEW_KEY
import build.raft.app.thread.THREAD_MEMBERS_PAGE
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.THREAD_SETTINGS_LINK_KEY
import build.raft.app.thread.ThreadConversationPinUiState
import build.raft.app.thread.ThreadSettingsPageLinks
import build.raft.app.thread.dispatch
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.app.thread.rememberRaftLongMessageCollapseConversationSetting
import build.raft.app.thread.threadLaunchPageData
import build.raft.app.thread.toMemberProfile
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import build.raft.app.base.Utils
import build.raft.app.compat.ui.ProvideRaftImeViewportCoordinator
import build.raft.app.compat.ui.rememberRaftImeAwareContentPadding
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.rememberRaftDesignSystemEditor
import build.raft.app.components.rememberRaftTextareaEditorModifier
import build.raft.designsystem.components.rememberRaftKeyboardDismiss
import build.raft.app.data.ARCHIVED_NAME_COLLISION
import build.raft.app.data.ArchivedNameCollision
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.ErrorPresentationKey
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.RawServerMessagePriority
import build.raft.app.data.ScreenError
import build.raft.app.data.errorPresentation
import build.raft.app.data.usableServerRefusalMessage
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.data.ImBridgeLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import build.raft.designsystem.components.RaftTextFieldDefaults
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.app.data.isSubmittableChannelName
import build.raft.app.model.MemberKind
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftSelectFitMaxWidth
import build.raft.designsystem.components.RaftSelectFitMinWidth
import build.raft.app.data.ChannelSlackBridgeState
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextarea
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowChevron
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowValue
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftAvatarGroupCount
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftSection
import build.raft.designsystem.components.RaftFormSection
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonList
import build.raft.designsystem.components.RaftSkeletonVariant
import build.raft.designsystem.components.RaftSwitch
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.app.data.ChannelSosStore
import build.raft.app.data.RaftAgentControlsApi
import build.raft.app.data.serverRoleCanStopAgents
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.authorityAllows
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.ChannelViewerAuthorityView
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.avatarWireValueForAvatarSlot
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.compat.pager.Page
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.Pager
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.LocalRaftListRowIconSize
import build.raft.designsystem.components.RaftRiskTone
import build.raft.designsystem.components.RaftSaveStatusState
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftPointerInput
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import build.raft.app.base.BridgeModule
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.JointChannelConnections
import build.raft.app.data.JointChannelRole
import build.raft.app.data.JointChannelServer
import build.raft.app.data.RaftSharedStoreProvider
import org.jetbrains.compose.resources.StringResource
import build.raft.designsystem.components.RaftAddSlot

internal const val CHANNEL_SETTINGS_PAGE = "compose_channel_settings"
internal const val ChannelSettingsOtherServersTag = "channel-settings-other-servers"
internal const val ChannelSettingsOtherServersConnectTag = "channel-settings-other-servers-connect"
internal const val ChannelSettingsMembersGuestConnectTag = "channel-overflow-members-add-tile"

internal data class ChannelSettingsRoute(
    val serverId: ServerId,
    val channelId: ChannelId
)

/** [threadLinkKey]: the [ThreadSettingsPageLinks] entry of the conversation that opened the page. */
internal fun channelSettingsPageData(
    serverId: ServerId,
    channelId: ChannelId,
    threadLinkKey: String? = null,
): JSONObject =
    JSONObject().apply {
        put("pageName", CHANNEL_SETTINGS_PAGE)
        put("serverId", serverId.value)
        put("channelId", channelId.value)
        threadLinkKey?.let { put(THREAD_SETTINGS_LINK_KEY, it) }
    }

/** Where the conversation goes once the settings page has closed. */
internal enum class ChannelSettingsCloseLanding {
    /** Archive and Unarchive: the channel is still readable (web keeps it open). */
    StayInChannel,

    /** Leaving a public channel: still readable, the composer offers Join (web EditChannelDialog). */
    StayNotJoined,

    /** Deleted, disconnected, or a private or joint channel left: nothing to read here any more. */
    LeaveConversation,
}

/**
 * Web EditChannelDialog: Delete and Disconnect go elsewhere; Leave stays with membership false. A
 * private or joint channel left is gone until someone invites you back, so that one goes too. A
 * Leave without a loaded channel can't show it is public: it goes rather than show a stale page.
 */
internal fun channelSettingsCloseLanding(
    closedBy: ChannelSettingsAction?,
    channel: HomeChannelRow?,
): ChannelSettingsCloseLanding =
    when (closedBy) {
        ChannelSettingsAction.Delete,
        ChannelSettingsAction.Disconnect -> ChannelSettingsCloseLanding.LeaveConversation
        ChannelSettingsAction.Leave ->
            if (channel == null || channelSettingsIsPrivate(channel)) {
                ChannelSettingsCloseLanding.LeaveConversation
            } else {
                ChannelSettingsCloseLanding.StayNotJoined
            }
        else -> ChannelSettingsCloseLanding.StayInChannel
    }

/** What Home does at once for [this] landing; its Refresh may read a replica that is behind. */
internal fun ChannelSettingsCloseLanding.homeIntent(channelId: ChannelId): SharedHomeIntent? =
    when (this) {
        ChannelSettingsCloseLanding.StayInChannel -> null
        ChannelSettingsCloseLanding.StayNotJoined -> SharedHomeIntent.ChannelMembershipEnded(channelId, keepListed = true)
        ChannelSettingsCloseLanding.LeaveConversation -> SharedHomeIntent.ChannelMembershipEnded(channelId, keepListed = false)
    }

/**
 * What Home does at once when the page closes. Archive keeps you on the page but the channel leaves
 * Home (fetches no longer list it), so its guards must not bring it back.
 */
internal fun channelSettingsCloseHomeIntent(
    closedBy: ChannelSettingsAction?,
    landing: ChannelSettingsCloseLanding,
    channelId: ChannelId,
): SharedHomeIntent? =
    if (closedBy == ChannelSettingsAction.Archive) {
        SharedHomeIntent.ChannelMembershipEnded(channelId, keepListed = false)
    } else {
        landing.homeIntent(channelId)
    }

internal fun JSONObject.toChannelSettingsRouteOrNull(): ChannelSettingsRoute? {
    val serverId = optString("serverId").trim().takeIf(String::isNotBlank)?.let(::ServerId) ?: return null
    val channelId = optString("channelId").trim().takeIf(String::isNotBlank)?.let(::ChannelId) ?: return null
    return ChannelSettingsRoute(serverId = serverId, channelId = channelId)
}

internal fun Pager.openChannelSettingsConversation(
    conversation: ThreadLaunchConversationIdentity,
    serverId: ServerId,
    storeScope: RaftShellStoreScope,
    onWarn: (String) -> Unit,
    beforeOpen: () -> Unit = {},
): Boolean {
    val launch =
        buildStandaloneConversationThreadLaunchPayload(
            conversation = conversation,
            timeContext = null,
            onWarn = onWarn,
        )
    beforeOpen()
    if (launch == null) {
        onWarn("channel_settings_archived_open_rejected reason=identity_unresolved")
        return false
    }
    return openRaftPage(
        THREAD_PAGE,
        threadLaunchPageData(launch).withRaftConversationServer(serverId.value),
        storeScopeOverride = storeScope,
    )
}

internal fun channelSettingsCanManage(content: SharedHomeContentState): Boolean =
    (content as? SharedHomeContentState.Content)?.snapshot?.server?.permissions?.canManageSettings == true

internal fun channelSettingsChannel(
    content: SharedHomeContentState,
    route: ChannelSettingsRoute
): HomeChannelRow? =
    (content as? SharedHomeContentState.Content)
        ?.snapshot
        ?.takeIf { it.server.id == route.serverId }
        ?.channels
        ?.firstOrNull { it.channelId == route.channelId }

internal fun channelSettingsSectionKeys(canManage: Boolean): List<String> =
    buildList {
        add("identity")
        add("members")
        add("preferences")
        if (canManage) add("management")
    }

/** Web ChatPanel `joined && capabilities.stopAgents` (owner/admin, slock #12029); channels only (a DM has no SOS). */
internal fun channelSettingsCanStopAllAgents(channel: HomeChannelRow, serverRole: String?): Boolean =
    channel.joined &&
        !channel.archived &&
        channel.kind != ConversationKind.DirectMessage &&
        serverRoleCanStopAgents(serverRole)

/** The channel's wire type, as `channelTypeSupportsAnnouncement` reads it ("channel", "private", "joint", "dm", ...). */
internal fun channelSettingsAnnouncementChannelType(channel: HomeChannelRow): String =
    when (channel.kind) {
        ConversationKind.Joint -> "joint"
        ConversationKind.Channel -> channel.channelType?.takeIf { it.isNotBlank() } ?: "channel"
        ConversationKind.DirectMessage -> "dm"
        else -> channel.kind.name.lowercase()
    }

internal fun channelSettingsIsJoint(channel: HomeChannelRow): Boolean =
    channel.kind == ConversationKind.Joint ||
        channel.channelType.equals("joint", ignoreCase = true)

internal fun channelSettingsIsPrivate(channel: HomeChannelRow): Boolean =
    channelSettingsIsJoint(channel) ||
        channel.channelType.equals("private", ignoreCase = true)

internal fun channelSettingsCanMakePrivate(channel: HomeChannelRow): Boolean =
    !channelSettingsIsPrivate(channel)

internal fun channelSettingsCanDelete(channel: HomeChannelRow): Boolean =
    !channelSettingsIsJoint(channel)

/** Web `#all` (`initialName === "all"`): no leave, archive or delete; its visibility lives in Server settings. */
internal fun channelSettingsIsAllChannel(channel: HomeChannelRow): Boolean =
    channel.name.removePrefix("#").equals("all", ignoreCase = true)

/** Web `currentVisibility === "private"` on a regular (non-joint) channel: Make Public. */
internal fun channelSettingsCanMakePublic(channel: HomeChannelRow): Boolean =
    !channelSettingsIsJoint(channel) && channel.channelType.equals("private", ignoreCase = true)

/**
 * Web ChatPanel `onLeaveChannel` (`joinedNow && !isAll`) and EditChannelDialog `showLeaveAction`
 * (`!isAllChannel && !isArchived`); the server refuses DMs and archived channels (`POST
 * channels/:id/leave`). Joint channels can be left like any other.
 */
internal fun channelSettingsCanLeave(channel: HomeChannelRow): Boolean =
    channel.joined &&
        !channel.archived &&
        channel.kind != ConversationKind.DirectMessage &&
        !channelSettingsIsAllChannel(channel)

/**
 * Web EditChannelDialog: a completed joint channel shows "Disconnect channel" where other channels
 * show Delete, hidden once archived. The route itself is gated on `federateChannels` (owner/admin),
 * which is the same role set as [ChannelSettingsState.canManage].
 */
internal fun channelSettingsCanDisconnect(channel: HomeChannelRow): Boolean =
    channelSettingsIsJoint(channel) && !channel.archived

/**
 * Web EditChannelDialog `hostCannotDisconnect`: the host's copy of a joint channel (the server's
 * `jointRole`) offers no Disconnect (the server refuses it, `host_cannot_disconnect`) and no
 * Delete; Archive is what it has, and its confirm says it reaches every server.
 */
internal fun channelSettingsHostCannotDisconnect(channel: HomeChannelRow): Boolean =
    channelSettingsIsJoint(channel) && channel.jointRole == "host"

/**
 * Web EditChannelDialog `showPrivateConnectRow` (slock #16395/#16454): a private channel (never
 * #all) the viewer is in shows the Channel settings "Connect your servers · Not connected ·
 * Connect" row when they have a server to connect to it (web `useMemberConnectRows`) and no
 * conversion to an external channel is under way.
 */
internal fun channelSettingsOffersPrivateMemberConnect(
    channel: HomeChannelRow,
    account: MemberConnectAccount?,
    conversionInProgress: Boolean = false,
): Boolean {
    if (conversionInProgress || channelSettingsIsJoint(channel) || !channel.channelType.equals("private", ignoreCase = true)) {
        return false
    }
    val memberChannel =
        MemberConnectChannel(
            isJoint = false,
            isPrivate = true,
            name = channel.name,
            archived = channel.archived,
            joined = channel.joined,
            servers = emptyList(),
        )
    return memberConnectRows(memberChannel, account).any { it.state == MemberConnectRowState.Eligible }
}

/**
 * Web `useGuestConnectDialog` on the members strip (slock #16375/#16389): when the viewer cannot
 * add members and is a Guest of the host bound to this channel (private non-#all, or host's live
 * external channel), the strip's dashed tile shows a Plug and opens Connect your servers with the
 * Guest helper line and Create a server and connect. Hidden while a conversion is under way.
 */
internal fun channelSettingsOffersGuestMemberConnect(
    channel: HomeChannelRow,
    canAddMembers: Boolean,
    account: MemberConnectAccount?,
    conversionInProgress: Boolean = false,
): Boolean {
    if (canAddMembers || conversionInProgress) return false
    val isJoint = channelSettingsIsJoint(channel)
    val isPrivate = !isJoint && channel.channelType.equals("private", ignoreCase = true)
    val jointRole = JointChannelRole.fromWire(channel.jointRole)
    val servers =
        if (isJoint) {
            channel.jointServers
                .map { ref ->
                    JointChannelServer(
                        serverId = ref.id,
                        name = ref.name,
                        slug = ref.slug,
                        active = true,
                        isCurrentServer = ref.id == account?.currentServerId,
                        plan = null,
                        role = if (jointRole == JointChannelRole.Host && ref.id == account?.currentServerId) JointChannelRole.Host else null,
                        avatarUrl = ref.avatarUrl,
                    )
                }
                .ifEmpty {
                    listOf(
                        JointChannelServer(
                            serverId = account?.currentServerId.orEmpty(),
                            name = account?.currentServerName.orEmpty(),
                            slug = account?.currentServerSlug.orEmpty(),
                            active = true,
                            isCurrentServer = true,
                            plan = null,
                            role = jointRole,
                        )
                    )
                }
        } else {
            emptyList()
        }
    return memberConnectGuestEntryAvailable(
        channel =
            MemberConnectChannel(
                isJoint = isJoint,
                isPrivate = isPrivate,
                name = channel.name,
                archived = channel.archived,
                joined = channel.joined,
                servers = servers,
            ),
        account = account,
        jointRole = jointRole,
        conversionInProgress = conversionInProgress,
    )
}

internal fun HomeChannelRow.toSeedJointChannelConnections(
    currentServerId: String,
    conversionInProgress: Boolean = false,
): JointChannelConnections {
    val isJoint = channelSettingsIsJoint(this)
    val isPrivate = !isJoint && channelType.equals("private", ignoreCase = true)
    val resolvedJointRole = JointChannelRole.fromWire(jointRole)
    val servers =
        if (isJoint) {
            jointServers.map { ref ->
                JointChannelServer(
                    serverId = ref.id,
                    name = ref.name,
                    slug = ref.slug,
                    active = true,
                    isCurrentServer = ref.id == currentServerId,
                    plan = null,
                    role = if (resolvedJointRole == JointChannelRole.Host && ref.id == currentServerId) JointChannelRole.Host else null,
                    avatarUrl = ref.avatarUrl,
                )
            }
        } else {
            emptyList()
        }
    return JointChannelConnections(
        channelId = channelId,
        channelName = name.removePrefix("#"),
        isJoint = isJoint,
        archived = archived,
        servers = servers,
        hasCurrentServerPendingInvites = false,
        jointRole = resolvedJointRole,
        federateChannels = channelCapabilities?.federateChannels,
        isPrivate = isPrivate,
        joined = joined,
        conversionInProgress = conversionInProgress,
    )
}

/**
 * The channel-management capabilities the settings page gates on (web EditChannelDialog
 * `effectiveCapabilities = channel.channelCapabilities ?? serverCapabilities`). Mobile's server
 * capability is [ChannelSettingsState.canManage] (`canManageSettings`), standing in for every key
 * when the channel carries no `channelCapabilities`.
 */
internal data class ChannelSettingsPermissions(
    val editMetadata: Boolean = false,
    val changeVisibility: Boolean = false,
    val archive: Boolean = false,
    val delete: Boolean = false,
    val federate: Boolean = false,
    val manageVisitorAccess: Boolean = false,
) {
    /** Web `canEditChannel`. */
    val canEditChannel: Boolean
        get() = editMetadata || changeVisibility || archive || delete || federate
}

internal fun channelSettingsPermissions(capabilities: ChannelCapabilities?): ChannelSettingsPermissions {
    val resolved = capabilities ?: return ChannelSettingsPermissions()
    return ChannelSettingsPermissions(
        editMetadata = resolved.editChannelMetadata == true,
        changeVisibility = resolved.changeChannelVisibility == true,
        archive = resolved.archiveChannels == true,
        delete = resolved.deleteChannels == true,
        federate = resolved.federateChannels == true,
        manageVisitorAccess = resolved.manageVisitorAccess == true,
    )
}

internal fun channelSettingsPermissions(authority: ChannelViewerAuthorityView): ChannelSettingsPermissions =
    when (authority) {
        ChannelViewerAuthorityView.Loading -> ChannelSettingsPermissions()
        is ChannelViewerAuthorityView.Known -> channelSettingsPermissions(authority.authority.capabilities)
    }

/**
 * Resolves channel management actions strictly from server-provided `channelCapabilities`,
 * failing closed while loading or absent rather than falling back to own-server `canManage`
 * (botiverse/slock #17055).
 */
internal fun channelSettingsPermissions(
    channel: HomeChannelRow,
    @Suppress("UNUSED_PARAMETER") canManage: Boolean = false,
): ChannelSettingsPermissions = channelSettingsPermissions(channel.channelCapabilities)

/**
 * Web `showInfoSection`: the inline name / description form (`showManageActions && canEditInfo`).
 * A joint channel's name and description are the host's to edit: there it needs
 * editChannelMetadata, so another server's admin who may only disconnect it (deleteChannels)
 * gets no Edit (botiverse/slock #12766 `canEditInfo`).
 */
internal fun channelSettingsShowsInfo(channel: HomeChannelRow, permissions: ChannelSettingsPermissions): Boolean {
    val canEditInfo = if (channelSettingsIsJoint(channel)) permissions.editMetadata else permissions.canEditChannel
    return permissions.canEditChannel && canEditInfo && !channel.archived
}

/**
 * Web `visibilityActionRow` (`showManageActions && changeChannelVisibility && !isJointChannel`);
 * `#all` is hidden or restored from Settings › Server on mobile, not here.
 */
internal fun channelSettingsShowsVisibilityAction(channel: HomeChannelRow, permissions: ChannelSettingsPermissions): Boolean =
    permissions.canEditChannel &&
        permissions.changeVisibility &&
        !channel.archived &&
        !channelSettingsIsJoint(channel) &&
        !channelSettingsIsAllChannel(channel)

/** Web `archiveActionRow`: Archive while live, Unarchive once archived; never on `#all`. */
internal fun channelSettingsShowsArchiveAction(channel: HomeChannelRow, permissions: ChannelSettingsPermissions): Boolean =
    permissions.archive && !channelSettingsIsAllChannel(channel)

/** Web `deleteActionRow`: Delete (Disconnect on a joint channel) while live; never on `#all`. */
internal fun channelSettingsShowsDeleteAction(channel: HomeChannelRow, permissions: ChannelSettingsPermissions): Boolean =
    permissions.delete && !channel.archived && !channelSettingsIsAllChannel(channel)

/**
 * Web `ChannelSlackBridgeField` host condition (`canEditChannel && !isArchived && type is channel or
 * private`); the field itself then needs `slack_bridge_v0` and a Slack workspace at `health`.
 */
internal fun channelSettingsSlackBridgeApplies(channel: HomeChannelRow, permissions: ChannelSettingsPermissions): Boolean {
    if (!permissions.canEditChannel || channel.archived || channelSettingsIsJoint(channel)) return false
    val type = channel.channelType?.lowercase() ?: "channel"
    return type == "channel" || type == "private"
}

/**
 * Web `showVisitorVisible` (`EditChannelDialog.tsx`, slock #13860): owners and admins only
 * (`channelCapabilities.manageVisitorAccess === true`), never archived, only regular channels
 * (`channel` or `private`).
 */
internal fun channelSettingsShowsVisitorVisible(
    channel: HomeChannelRow,
    permissions: ChannelSettingsPermissions,
): Boolean {
    if (!permissions.manageVisitorAccess || channel.archived || channelSettingsIsJoint(channel)) return false
    val type = channel.channelType?.lowercase() ?: "channel"
    return type == "channel" || type == "private"
}

/**
 * Web `visitorVisibleCanTurnOn` (`EditChannelDialog.tsx`): offered while nothing the client knows
 * would refuse turning it on — public regular channel, not `#all`, server's public page not known
 * to be off (`serverPublicPageLive != false`), and no people or invites from outside.
 */
internal fun channelSettingsVisitorVisibleCanTurnOn(
    channel: HomeChannelRow,
    serverPublicPageLive: Boolean?,
): Boolean =
    !channelSettingsIsJoint(channel) &&
        (channel.channelType?.lowercase() ?: "channel") == "channel" &&
        !channelSettingsIsAllChannel(channel) &&
        serverPublicPageLive != false &&
        !channel.hasExternalRelation

/**
 * Whether the Visible to visitors row is offered now (web `ChannelVisitorVisibleField`:
 * `offered = visitorVisible || canTurnOn`, gated by `showVisitorVisible`).
 */
internal fun channelSettingsOffersVisitorVisible(
    channel: HomeChannelRow,
    permissions: ChannelSettingsPermissions,
    serverPublicPageLive: Boolean?,
): Boolean =
    channelSettingsShowsVisitorVisible(channel, permissions) &&
        (channel.guestVisible || channelSettingsVisitorVisibleCanTurnOn(channel, serverPublicPageLive))

/** Known `PATCH channels/:id { visitorVisible }` refusal codes with dedicated localized copy (Tier 2). */
internal fun channelSettingsVisitorVisibleKnownErrorResOrNull(code: String?): StringResource? =
    when (code?.trim()?.lowercase()) {
        "visitor_visibility_forbidden" -> Res.string.channel_settings_visitor_visible_forbidden
        "visitor_visibility_requires_public_server" -> Res.string.channel_settings_visitor_visible_requires_public_server
        "visitor_visibility_requires_public_channel" -> Res.string.channel_settings_visitor_visible_requires_public_channel
        "visitor_visibility_unsupported_channel" -> Res.string.channel_settings_visitor_visible_unsupported_channel
        else -> null
    }

/** Web `ChannelVisitorVisibleField` `REFUSAL_MESSAGE_IDS`: server refusal code to inline copy. */
internal fun channelSettingsVisitorVisibleErrorRes(code: String): StringResource =
    channelSettingsVisitorVisibleKnownErrorResOrNull(code)
        ?: Res.string.channel_settings_visitor_visible_save_failed

/**
 * Resolves the inline failure message for `Visible to visitors` through the 4-tier refusal policy:
 * Tier 1 (edge_blocked/401/5xx/network) -> localized app copy; Tier 2 (known 4 refusal codes) ->
 * dedicated copy; Tier 3 (other 4xx refusal with server sentence) -> server sentence verbatim;
 * Tier 4 -> generic save-failed fallback.
 */
internal fun channelSettingsVisitorVisibleFailureMessage(
    errorCode: String?,
    errorServerCode: String?,
    errorMessage: String?,
    strings: ErrorPresentationStrings,
    knownCopy: (StringResource) -> String,
    fallback: String,
): String {
    val presentation =
        ScreenError(
            code = errorCode.orEmpty(),
            retryable = false,
            serverMessage = errorMessage,
            serverCode = errorServerCode,
        ).errorPresentation()
    if (
        presentation.key == ErrorPresentationKey.EdgeBlocked ||
        presentation.key == ErrorPresentationKey.SessionExpired ||
        presentation.key == ErrorPresentationKey.ServerUnavailable ||
        presentation.key == ErrorPresentationKey.ServerUnreachable ||
        presentation.key == ErrorPresentationKey.RequestTimedOut ||
        presentation.key == ErrorPresentationKey.NetworkConnectionFailed ||
        presentation.key == ErrorPresentationKey.ResponseUnreadable ||
        presentation.key == ErrorPresentationKey.ServerVersionIncompatible
    ) {
        return strings.value(presentation.key)
    }
    val knownRes =
        channelSettingsVisitorVisibleKnownErrorResOrNull(errorServerCode)
            ?: channelSettingsVisitorVisibleKnownErrorResOrNull(errorCode)
    if (knownRes != null) return knownCopy(knownRes)
    val raw = usableServerRefusalMessage(presentation.rawServerMessage)
    return when {
        presentation.rawServerMessagePriority == RawServerMessagePriority.ServerMessageFirst && raw != null -> raw
        presentation.key != ErrorPresentationKey.Generic && presentation.key != ErrorPresentationKey.PermissionDenied ->
            strings.value(presentation.key)
        else -> fallback
    }
}

/** Web `currentVisibility` for Slack channel privacy matching. */
internal fun channelSettingsSlackVisibility(channel: HomeChannelRow): String =
    if (channel.channelType.equals("private", ignoreCase = true)) "private" else "public"

/**
 * The settings store of one channel as the settings page and the conversation's settings drawer
 * both use it: seeded from Home's snapshot and the members store (no blank first frame), then
 * loading the channel's settings through the route's authority.
 */
internal fun createChannelSettingsStore(
    route: ChannelSettingsRoute,
    routeOwner: build.raft.app.data.AuthenticatedRouteOwner,
    sharedStores: build.raft.app.data.RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    scope: kotlinx.coroutines.CoroutineScope,
    logger: (String) -> Unit,
): ChannelSettingsStore {
    val homeStore = sharedStores.sharedHomeStore(storeScope)
    val membersStore = sharedStores.serverMembersStore(storeScope)
    val initialSharedHandoff =
        channelSettingsSharedHandoffSnapshot(
            owner = routeOwner,
            route = route,
            homeSnapshot = homeStore?.snapshotFor(route.serverId),
            membersHandoff = membersStore.currentChannelMembersHandoff(routeOwner, route.channelId),
        )
    val dataSource =
        RealChannelSettingsDataSource(
            route = route,
            authStore = sharedStores.authStore(storeScope),
            owner = routeOwner,
            gateway = sharedStores.authenticatedRouteAuthorityGateway(storeScope),
            logger = logger,
        )
    return ChannelSettingsStore(
        route = route,
        owner = routeOwner,
        dataSource = dataSource,
        snapshotCache = sharedStores.channelSettingsSnapshotCache,
        initialSharedHandoff = initialSharedHandoff,
        initialAuthorityAccepted = sharedStores.currentAuthenticatedRouteOwner(storeScope) == routeOwner,
        scope = scope,
        channelAuthorityStore = sharedStores.channelAuthorityStore,
        onProfileUpdated = { serverId, channelId, name, description ->
            sharedStores.applyChannelRenamed(
                serverId = serverId,
                channelId = channelId,
                name = name,
                description = description,
                updateDescription = true,
            )
        },
        onChannelMetadataUpdated = { serverId, channelId, channelType, guestVisible ->
            sharedStores.applyChannelMetadataUpdated(
                serverId = serverId,
                channelId = channelId,
                channelType = channelType,
                guestVisible = guestVisible,
            )
        },
        channelMetadataUpdatedEvents = sharedStores.channelMetadataUpdatedEvents,
    )
}

@Page(CHANNEL_SETTINGS_PAGE, supportInLocal = true)
internal class ComposeChannelSettingsPage : AuthenticatedProductPager(AuthenticatedProductRoute.ChannelSettings) {
    override fun willInit() {
        super.willInit()
        setAuthenticatedContent {
            RaftInputFocusDismissHost { focusDismissModifier ->
                Box(modifier = focusDismissModifier.fillMaxSize()) {
                    ChannelSettingsPageScreen()
                }
            }
        }
    }
}

@Composable
private fun ChannelSettingsPageScreen() {
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = Utils.bridgeModule(pager.pagerId)
    val params = pager.pageData.params
    val route = remember(params.toString()) { params.toChannelSettingsRouteOrNull() }
    val threadLinkKey = remember(params.toString()) { params.optString(THREAD_SETTINGS_LINK_KEY).takeIf(String::isNotBlank) }
    val router = remember(pager) { pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME) }
    if (route == null) {
        ChannelSettingsInvalidRouteScreen(onBack = router::closePage)
        return
    }

    val storeScope = remember(params.toString(), pager.pagerId) {
        params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId)
    }
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val routeOwner = remember(params.toString()) { params.authenticatedRouteOwnerOrNull() }
    if (routeOwner == null || routeOwner.serverId != route.serverId.value) {
        ChannelSettingsInvalidRouteScreen(onBack = router::closePage)
        return
    }
    val liveOwner by
        remember(sharedStores, storeScope) {
            sharedStores.authenticatedRouteOwnerFlow(storeScope)
        }.collectAsState(sharedStores.currentAuthenticatedRouteOwner(storeScope))
    val authStore = remember(sharedStores, storeScope) { sharedStores.authStore(storeScope) }
    val homeStore = remember(sharedStores, storeScope) { sharedStores.sharedHomeStore(storeScope) }
    val membersStore = remember(sharedStores, storeScope) { sharedStores.serverMembersStore(storeScope) }
    val scope = rememberCoroutineScope()
    val settingsStore = remember(route, routeOwner, sharedStores, storeScope, scope) {
        createChannelSettingsStore(route, routeOwner, sharedStores, storeScope, scope) { bridge.log("channel_settings_store $it") }
    }
    val settingsState by settingsStore.state.collectAsState()
    val authorityAccepted = liveOwner == routeOwner
    val viewerAuthority by
        remember(sharedStores, route) {
            sharedStores.channelAuthorityStore.observe(route.serverId.value, route.channelId.value)
        }.collectAsState(sharedStores.channelAuthorityStore.viewOf(route.serverId.value, route.channelId.value))
    LaunchedEffect(sharedStores, route, authorityAccepted, viewerAuthority) {
        if (authorityAccepted && viewerAuthority is ChannelViewerAuthorityView.Loading) {
            sharedStores.channelAuthorityStore.requestChannelAuthority(route.serverId.value, route.channelId.value)
        }
    }
    val channel = settingsState.channel.takeIf { authorityAccepted }
    val linkedSources =
        remember(threadLinkKey, route) {
            threadLinkKey
                ?.let(ThreadSettingsPageLinks::get)
                ?.sources
                ?.takeIf { it.serverId == route.serverId && it.channelId == route.channelId }
        }
    val linkedRenderSlice by
        remember(linkedSources) {
            linkedSources?.renderSlices ?: kotlinx.coroutines.flow.MutableStateFlow(null)
        }.collectAsState(linkedSources?.initialRenderSlice)
    val memberSlice =
        remember(settingsState.memberSlice, linkedRenderSlice?.payload?.members, authorityAccepted) {
            if (authorityAccepted) {
                effectiveChannelSettingsMemberSlice(
                    memberSlice = settingsState.memberSlice,
                    fallbackConversationMembers = linkedRenderSlice?.payload?.members.orEmpty(),
                )
            } else {
                settingsState.memberSlice
            }
        }
    // Optimistic: a tapped switch shows its new value while the request runs.
    val pinned = settingsState.displayPinned(route.channelId.value)
    val muted = settingsState.displayMuted
    var confirm by remember(route) { mutableStateOf<ChannelSettingsConfirm?>(null) }
    // Move to section reads and writes MY sidebar through Home's store, as the sidebar does.
    val homeState by remember(homeStore) { homeStore?.state ?: kotlinx.coroutines.flow.MutableStateFlow(null) }.collectAsState()
    val homeSidebarOrder = (homeState?.content as? SharedHomeContentState.Content)?.snapshot?.sidebarOrder
    val sectionPin =
        ThreadConversationPinUiState(
            conversationId = route.channelId.value,
            pinnedKind = "channel",
            pinnedId = route.channelId.value,
            pinned = pinned,
            available = true,
        )
    val section =
        channelSettingsSectionPlacement(
            sidebarOrder = homeSidebarOrder ?: settingsState.sidebarOrder,
            channelId = route.channelId.value,
            pinned = homeSidebarOrder?.let { order -> channelSettingsSidebarPinned(order, route.channelId.value) } ?: pinned,
            joint = channel?.let(::channelSettingsIsJoint) == true,
        )
    val longMessageCollapseConversationId =
        route.channelId.value.takeIf {
            channel?.joined == true &&
                channel.kind != ConversationKind.Task &&
                channel.kind != ConversationKind.Thread
        }
    val longMessageCollapseSetting =
        rememberRaftLongMessageCollapseConversationSetting(
            serverId = route.serverId.value,
            conversationId = longMessageCollapseConversationId,
        )
    // Web ChatPanel: the channel overflow offers "Stop All Agents" (SOS) to
    // joined members holding `controlAgentRuntime` (owner/admin/member).
    var viewerServerRole by remember(route) { mutableStateOf<String?>(null) }
    // Web `currentServerName`: the "{server} disconnected from #{channel}" notice after Disconnect.
    var viewerServerName by remember(route) { mutableStateOf<String?>(null) }
    var viewerServerPublicPageLive by remember(route) { mutableStateOf<Boolean?>(null) }
    var viewerServerLoaded by remember(route) { mutableStateOf(false) }
    // Connect your servers on a private channel / Guest entry: the account's servers and its role on each.
    var memberConnectAccount by remember(route) { mutableStateOf<MemberConnectAccount?>(null) }
    var serversRevision by remember(route) { mutableStateOf(0) }
    LaunchedEffect(authStore, route, serversRevision) {
        val session = authStore.readSession()
        val server = session?.servers?.firstOrNull { it.id == route.serverId.value }
        viewerServerRole = server?.role
        viewerServerName = server?.name
        viewerServerPublicPageLive = server?.publicPageLive
        viewerServerLoaded = true
        memberConnectAccount = session?.memberConnectAccount(route.serverId.value)
    }
    val effectiveCanAddMembers =
        channel != null &&
            !channel.archived &&
            !channelSettingsIsAllChannel(channel) &&
            authorityAllows(viewerAuthority) { it.addChannelMembers }
    val connectWiring =
        rememberChannelSettingsConnectWiring(
            route = route,
            routeOwner = routeOwner,
            liveOwner = liveOwner,
            sharedStores = sharedStores,
            storeScope = storeScope,
            bridge = bridge,
            channel = channel,
            canAddMembers = effectiveCanAddMembers,
            authorityAccepted = authorityAccepted,
            memberConnectAccount = memberConnectAccount,
            onConnectionsChanged = {
                settingsStore.dispatch(ChannelSettingsIntent.Refresh)
                homeStore?.dispatch(SharedHomeIntent.Refresh)
                scope.launch {
                    membersStore.loadChannelMembers(
                        owner = routeOwner,
                        channelId = route.channelId,
                        priority = DataRequestPriority.Background,
                        force = true,
                    )
                }
            },
            onServersChanged = { serversRevision += 1 },
        )
    val connectedServers = connectWiring.connectedServers
    var sosStore by remember(route) { mutableStateOf<ChannelSosStore?>(null) }
    val agentControlsApi = remember(sharedStores, storeScope) {
        RaftAgentControlsApi(sharedStores.networkClient(storeScope))
    }
    // Web members strip: live agent activity on agent faces (AgentActivityDot).
    val agentStatusResolver = rememberRaftScopedAgentStatusResolver(membersStore, route.serverId.value)
    val failureLabels = channelSettingsFailureLabels()
    val errorStrings = localizedErrorPresentationStrings()

    LaunchedEffect(settingsStore, liveOwner, routeOwner) {
        if (liveOwner == routeOwner) {
            settingsStore.dispatch(ChannelSettingsIntent.Refresh)
        } else {
            confirm = null
            settingsStore.invalidateAuthority()
        }
    }

    LaunchedEffect(settingsState.status) {
        if (settingsState.status == ChannelSettingsLoadStatus.AuthorityRejected) {
            confirm = null
        }
    }

    LaunchedEffect(settingsState.effect) {
        when (val effect = settingsState.effect) {
            ChannelSettingsEffect.ProfileSaved -> {
                settingsState.channel?.let { updated ->
                    sharedStores.applyChannelRenamed(
                        serverId = route.serverId,
                        channelId = updated.channelId,
                        name = updated.name.removePrefix("#"),
                        description = updated.subtitle,
                        updateDescription = true,
                    )
                }
            }
            is ChannelSettingsEffect.Updated -> {
                confirm = null
                homeStore?.dispatch(SharedHomeIntent.Refresh)
            }
            is ChannelSettingsEffect.Failure -> {
                confirm = null
                if (effect.action != ChannelSettingsAction.Profile && effect.action != ChannelSettingsAction.VisitorVisible) {
                    bridge.errorToast(
                        channelSettingsDisconnectGuestsPresentMessage(effect, settingsState.channel?.name)
                            ?: channelSettingsFailureMessage(effect, failureLabels, errorStrings),
                        effect.traceId
                    )
                }
            }
            ChannelSettingsEffect.Close -> {
                confirm = null
                if (settingsState.closedWithAccessLost) {
                    sharedStores.publishChannelAccessLost(storeScope, route.channelId)
                }
                if (settingsState.closedBy == ChannelSettingsAction.Disconnect) {
                    channelSettingsDisconnectedToast(
                        serverName = viewerServerName ?: (homeState?.content as? SharedHomeContentState.Content)?.snapshot?.server?.name,
                        channelName = settingsState.channel?.name,
                    )?.let(bridge::toast)
                }
                val landing = channelSettingsCloseLanding(settingsState.closedBy, settingsState.channel)
                channelSettingsCloseHomeIntent(settingsState.closedBy, landing, route.channelId)?.let { intent -> homeStore?.dispatch(intent) }
                homeStore?.dispatch(SharedHomeIntent.Refresh)
                threadLinkKey?.let(ThreadSettingsPageLinks::get)?.sources?.onChannelSettingsClosed?.invoke(landing, route.channelId)
                router.closePage()
            }
            // Web ArchivedNameCollisionBanner: settings close, then the archived channel opens
            // (read-only), or restored after Unarchive.
            is ChannelSettingsEffect.OpenChannel -> {
                confirm = null
                if (effect.unarchived) homeStore?.dispatch(SharedHomeIntent.Refresh)
                pager.openChannelSettingsConversation(
                    conversation = effect.conversation,
                    serverId = route.serverId,
                    storeScope = storeScope,
                    onWarn = bridge::logWarn,
                    beforeOpen = router::closePage,
                )
            }
            null -> Unit
        }
        if (settingsState.effect != null) settingsStore.dispatch(ChannelSettingsIntent.ConsumeEffect)
    }

    // Channel announcements: the Announcement row, for a channel that may have one.
    val announcementKey =
        rememberChannelAnnouncementKey(
            serverId = route.serverId.value,
            channelId = route.channelId.value,
            channelType = channel?.let(::channelSettingsAnnouncementChannelType),
        )
    // Unified IM bridge row (`EditChannelDialog.tsx`): gated by per-provider server flags (`slack_bridge_v0`,
    // `feishu_bridge_v0`) and non-guest role, re-reading whenever the enabled provider set changes.
    val imBridgeFlagRevision by sharedStores.serverFeatureFlags.snapshotRevision.collectAsState()
    LaunchedEffect(sharedStores.serverFeatureFlags, route.serverId, authorityAccepted) {
        if (authorityAccepted) {
            sharedStores.serverFeatureFlags.prefetch(route.serverId)
        }
    }
    val enabledImBridgeProviders =
        remember(sharedStores.serverFeatureFlags, route.serverId, viewerServerRole, imBridgeFlagRevision) {
            settingsImBridgesEnabledProviders(sharedStores.serverFeatureFlags, route.serverId.value, viewerServerRole)
        }
    LaunchedEffect(settingsStore, enabledImBridgeProviders, viewerServerRole, authorityAccepted) {
        settingsStore.updateImBridgeGate(
            enabledProviders = enabledImBridgeProviders,
            serverRole = viewerServerRole,
            authorityAccepted = authorityAccepted,
        )
    }
    val imBridgeState by settingsStore.imBridge.state.collectAsState()
    ProvideChannelEntityStore(sharedStores.channelEntityStore) {
    Box(modifier = Modifier.fillMaxSize()) {
        ChannelSettingsScaffold(
            refreshing =
                channelSettingsHeaderRefreshIndicatorVisible(
                    refreshing = settingsState.refreshing,
                    hasDisplayedContent = channel != null,
                ),
            onBack = router::closePage,
        ) {
            when {
                channel != null -> {
                    val homeServer =
                        (homeState?.content as? SharedHomeContentState.Content)
                            ?.snapshot
                            ?.server
                            ?.takeIf { it.id == route.serverId }
                    val serverPublicPageLive: Boolean? =
                        when {
                            homeServer != null -> homeServer.publicPageLive
                            viewerServerLoaded -> viewerServerPublicPageLive
                            // Avoid latching the row on before session metadata has been read for a cold open.
                            else -> false
                        }
                    ChannelSettingsContent(
                        model =
                            ChannelSettingsUiModel(
                                channel = channel,
                                memberSlice = memberSlice,
                                pinned = pinned,
                                muted = muted,
                                permissions = settingsState.permissions(),
                                writeActionsEnabled = settingsState.writeActionsEnabled && authorityAccepted,
                                canStopAllAgents =
                                    channelSettingsCanStopAllAgents(channel, viewerServerRole) && authorityAccepted,
                                actionInFlight = settingsState.actionInFlight,
                                profileStatus = settingsState.profileStatus,
                                profileErrorCode = settingsState.profileErrorCode,
                                profileErrorServerCode = settingsState.profileErrorServerCode,
                                profileErrorMessage = settingsState.profileErrorMessage,
                                profileErrorTraceId = settingsState.profileErrorTraceId,
                                profileCollision = settingsState.archivedCollisionFor(settingsStore),
                                slackBridge = settingsState.slackBridge,
                                imBridge = imBridgeState,
                                section = section,
                                privateMemberConnect = connectWiring.offersPrivateConnect,
                                guestConnectEntry = connectWiring.offersGuestConnect,
                                conversionInProgress = connectWiring.conversionInProgress,
                                serverName = viewerServerName ?: homeServer?.name,
                                serverPublicPageLive = serverPublicPageLive,
                                visitorVisible = settingsState.displayVisitorVisible,
                                visitorVisibleErrorCode = settingsState.visitorVisibleErrorCode,
                                visitorVisibleErrorServerCode = settingsState.visitorVisibleErrorServerCode,
                                visitorVisibleErrorMessage = settingsState.visitorVisibleErrorMessage,
                                visitorVisibleErrorTraceId = settingsState.visitorVisibleErrorTraceId,
                            ),
                        longMessageCollapseSetting = longMessageCollapseSetting,
                        agentStatusResolver = agentStatusResolver,
                        announcement =
                            if (announcementKey != null) {
                                @Composable {
                                    val isDm = channel.kind == ConversationKind.DirectMessage
                                    ChannelSettingsAnnouncementSection(
                                        sharedStores = sharedStores,
                                        storeScope = storeScope,
                                        key = announcementKey,
                                        channelName = channel.name,
                                        canEdit =
                                            (isDm || settingsState.permissions().editMetadata) &&
                                                !channel.archived &&
                                                authorityAccepted,
                                        active = true,
                                        // On the details' own inset, 24 from the sections around it.
                                        modifier = Modifier.fillMaxWidth(),
                                        isDm = isDm,
                                    )
                                }
                            } else {
                                null
                            },
                        servers = { JointConnectedServersSection(connectedServers) },
                        notificationLevelTarget =
                            RaftNotificationLevelTarget(
                                serverId = route.serverId.value,
                                scope = build.raft.app.data.RaftNotificationLevelScope.Channel,
                                id = route.channelId.value,
                                isDirectMessage = channel.kind == ConversationKind.DirectMessage,
                                muted = muted,
                                // A muted conversation keeps its Unmute even where mute is no longer offered.
                                muteSupported = channel.activityMuteSupported || muted
                            ),
                        callbacks =
                            ChannelSettingsCallbacks(
                                onOpenMembers = {
                                    pager.openRaftPage(
                                        pageName = THREAD_MEMBERS_PAGE,
                                        pageData = channelSettingsMembersPageData(route, threadLinkKey = threadLinkKey),
                                        storeScopeOverride = storeScope,
                                        authenticatedRouteAuthorityRequired = true,
                                    )
                                },
                                onAddMember = {
                                    pager.openRaftPage(
                                        pageName = THREAD_MEMBERS_PAGE,
                                        pageData = channelSettingsMembersPageData(route, openAddMember = true, threadLinkKey = threadLinkKey),
                                        storeScopeOverride = storeScope,
                                        authenticatedRouteAuthorityRequired = true,
                                    )
                                },
                                onToggleMute = { settingsStore.dispatch(ChannelSettingsIntent.ToggleMute) },
                                onTogglePin = { settingsStore.dispatch(ChannelSettingsIntent.TogglePin) },
                                onSetVisitorVisible = { visible ->
                                    settingsStore.dispatch(ChannelSettingsIntent.SetVisitorVisible(visible))
                                },
                                onSaveProfile = { name, description, slackBridge ->
                                    settingsStore.dispatch(ChannelSettingsIntent.UpdateProfile(name, description, slackBridge))
                                },
                                onRefreshSlackBridge = { settingsStore.refreshSlackBridge() },
                                onClearProfileStatus = { settingsStore.dispatch(ChannelSettingsIntent.ClearProfileStatus) },
                                onConfirm = { confirm = it },
                                onUnarchive = { settingsStore.dispatch(ChannelSettingsIntent.Unarchive) },
                                onStopAllAgents = {
                                    sosStore =
                                        ChannelSosStore(
                                            channelId = route.channelId,
                                            channelName = channel.name.removePrefix("#"),
                                            dataSource = agentControlsApi,
                                            scope = scope
                                        )
                                },
                                onMoveSection = { moves ->
                                    if (settingsState.writeActionsEnabled && authorityAccepted) {
                                        channelSectionHomeIntents(sectionPin, moves).forEach { homeStore?.dispatch(it) }
                                    }
                                },
                                onCreateSection = { name, emoji ->
                                    if (settingsState.writeActionsEnabled && authorityAccepted) {
                                        homeStore?.dispatch(
                                            SharedHomeIntent.CreateSidebarSection(
                                                name = name,
                                                emoji = emoji,
                                                moveConversationId = route.channelId.value,
                                                insertBeforeSectionId = section?.currentSectionKey,
                                            )
                                        )
                                    }
                                },
                                onConnectServers = {
                                    connectedServers.store.dispatch(JointChannelConnectionsIntent.OpenMemberConnect)
                                },
                                onGuestConnectServers = {
                                    connectedServers.store.dispatch(JointChannelConnectionsIntent.OpenGuestMemberConnect)
                                },
                                onRetryImBridge = { settingsStore.imBridge.reload() },
                                onRunImBridgeStep = { action, link -> settingsStore.imBridge.runStep(action, link) },
                                onOpenImBridgeSettings = { pager.openSettingsImBridgesPage(storeScope) },
                                onOpenImBridgeConnection = { provider, sectionAnchor ->
                                    pager.openSettingsImBridgesPage(storeScope, provider = provider, section = sectionAnchor)
                                },
                                onCreateImBridgeDialogController = { dialogScope ->
                                    settingsStore.createImBridgeDialogController(dialogScope) {
                                        homeStore?.dispatch(SharedHomeIntent.Refresh)
                                    }
                                },
                                onImBridgeToast = { message -> bridge.toast(message) },
                            ),
                    )
                }
                settingsState.status == ChannelSettingsLoadStatus.Error ||
                    settingsState.status == ChannelSettingsLoadStatus.AuthorityRejected ->
                    ChannelSettingsMessage(
                        title = stringResource(Res.string.channel_settings_unavailable),
                        detail = stringResource(Res.string.channel_settings_unavailable_detail),
                        onRetry = { settingsStore.dispatch(ChannelSettingsIntent.Refresh) }
                    )
                else -> ChannelSettingsLoading()
            }
        }

        val activeConfirm = confirm
        if (channel != null && activeConfirm != null) {
            val channelServerName =
                viewerServerName?.takeIf { it.isNotBlank() }
                    ?: (homeState?.content as? SharedHomeContentState.Content)
                        ?.snapshot
                        ?.server
                        ?.takeIf { it.id == route.serverId }
                        ?.name
                        ?.takeIf { it.isNotBlank() }
                    ?: ""
            ChannelSettingsConfirmDialog(
                confirm = activeConfirm,
                channelName = channel.name.removePrefix("#"),
                serverName = channelServerName,
                leaveVariant = leaveChannelConfirmVariant(channel, memberSlice),
                hostArchiveHint = channelSettingsHostCannotDisconnect(channel),
                busy = settingsState.actionInFlight == activeConfirm.action,
                onDismiss = { if (settingsState.actionInFlight != activeConfirm.action) confirm = null },
                onConfirm = { settingsStore.dispatch(activeConfirm.intent) },
            )
        }

        if (connectWiring.showOverlays) {
            JointConnectedServersOverlays(
                holder = connectedServers,
                onUpgradeServer = { targetServerId ->
                    if (settingsBillingOffersUpgrade()) {
                        pager.openRaftUpgradeDialog(
                            gate = RaftUpgradeGate.ExternalChannelFreeLimit,
                            storeScope = storeScope,
                            targetServerId = targetServerId,
                        )
                    } else {
                        pager.openSettingsBillingPage(storeScope)
                    }
                },
            )
        }

        val activeSosStore = sosStore
        if (channel != null && activeSosStore != null) {
            ChannelSosDialog(
                channelName = channel.name.removePrefix("#"),
                store = activeSosStore,
                onClose = { sosStore = null }
            )
        }
    }
    }
}

private data class ChannelSettingsConnectWiring(
    val connectedServers: JointConnectedServersHolder,
    val conversionInProgress: Boolean,
    val offersPrivateConnect: Boolean,
    val offersGuestConnect: Boolean,
    val showOverlays: Boolean,
)

@Composable
private fun rememberChannelSettingsConnectWiring(
    route: ChannelSettingsRoute,
    routeOwner: AuthenticatedRouteOwner,
    liveOwner: AuthenticatedRouteOwner?,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    bridge: BridgeModule,
    channel: HomeChannelRow?,
    canAddMembers: Boolean,
    authorityAccepted: Boolean,
    memberConnectAccount: MemberConnectAccount?,
    onConnectionsChanged: () -> Unit,
    onServersChanged: () -> Unit,
): ChannelSettingsConnectWiring {
    val conversionStoreActive =
        authorityAccepted &&
            channel != null &&
            !channel.archived &&
            (channelSettingsIsJoint(channel) || channel.channelType.equals("private", ignoreCase = true))
    val conversionFromStore =
        rememberChannelConversionInProgress(
            sharedStores = sharedStores,
            storeScope = storeScope,
            serverId = route.serverId,
            channelId = route.channelId,
            active = conversionStoreActive,
        )
    val offersPrivateBase =
        channel != null && channelSettingsOffersPrivateMemberConnect(channel, memberConnectAccount, conversionFromStore)
    val offersGuestBase =
        channel != null &&
            channelSettingsOffersGuestMemberConnect(channel, canAddMembers, memberConnectAccount, conversionFromStore)
    val needsStore = channel != null && (channelSettingsIsJoint(channel) || offersPrivateBase || offersGuestBase)
    val seedConnections =
        remember(channel, route.serverId, offersPrivateBase, offersGuestBase, conversionFromStore) {
            channel
                ?.takeIf {
                    (!channelSettingsIsJoint(it) && (offersPrivateBase || offersGuestBase)) ||
                        (channelSettingsIsJoint(it) && offersGuestBase && it.jointServers.isNotEmpty())
                }
                ?.toSeedJointChannelConnections(route.serverId.value, conversionInProgress = conversionFromStore)
        }
    val connectedServers =
        rememberJointConnectedServers(
            route = route,
            routeOwner = routeOwner,
            liveOwner = liveOwner,
            sharedStores = sharedStores,
            storeScope = storeScope,
            bridge = bridge,
            active = needsStore && !conversionFromStore,
            seedConnections = seedConnections,
            onConnectionsChanged = onConnectionsChanged,
            onServersChanged = onServersChanged,
        )
    val connectedState by connectedServers.store.state.collectAsState()
    val conversionInProgress = conversionFromStore || connectedState.connections?.conversionInProgress == true
    val showsServers = channel != null && channelSettingsIsJoint(channel) && !conversionInProgress
    val offersPrivateConnect =
        channel != null && channelSettingsOffersPrivateMemberConnect(channel, memberConnectAccount, conversionInProgress)
    val offersGuestConnect =
        channel != null &&
            channelSettingsOffersGuestMemberConnect(channel, canAddMembers, memberConnectAccount, conversionInProgress)
    return ChannelSettingsConnectWiring(
        connectedServers = connectedServers,
        conversionInProgress = conversionInProgress,
        offersPrivateConnect = offersPrivateConnect,
        offersGuestConnect = offersGuestConnect,
        showOverlays = showsServers || offersPrivateConnect || offersGuestConnect || connectedState.memberConnectSheet != null,
    )
}

internal fun channelSettingsMembersPageData(
    route: ChannelSettingsRoute,
    openAddMember: Boolean = false,
    threadLinkKey: String? = null,
): JSONObject =
    JSONObject().apply {
        put("pageName", THREAD_MEMBERS_PAGE)
        put("instanceId", "channel-settings-members-${route.channelId.value}")
        put("serverId", route.serverId.value)
        put("channelId", route.channelId.value)
        if (openAddMember) put(THREAD_MEMBERS_INITIAL_VIEW_KEY, "add")
        threadLinkKey?.takeIf(String::isNotBlank)?.let { put(THREAD_SETTINGS_LINK_KEY, it) }
    }

internal fun channelSettingsHeaderRefreshIndicatorVisible(
    refreshing: Boolean,
    hasDisplayedContent: Boolean,
): Boolean = refreshing && !hasDisplayedContent

internal fun effectiveChannelSettingsMemberSlice(
    memberSlice: SharedServerChannelMembersSlice,
    fallbackConversationMembers: List<RaftThreadMemberItem> = emptyList(),
): SharedServerChannelMembersSlice {
    if (memberSlice.members.isNotEmpty() || memberSlice.externalMembers.isNotEmpty()) return memberSlice
    if (
        memberSlice.status != SharedServerMembersLoadStatus.Idle &&
        memberSlice.status != SharedServerMembersLoadStatus.InFlight
    ) {
        return memberSlice
    }
    val fallbackProfiles =
        fallbackConversationMembers
            .mapNotNull { it.toMemberProfile() }
            .distinctBy { it.id }
    if (fallbackProfiles.isEmpty()) return memberSlice
    return memberSlice.copy(members = fallbackProfiles, storedStandIn = true)
}

/** The confirmations web EditChannelDialog shows before a lifecycle action (`confirmDialogs`). */
internal enum class ChannelSettingsConfirm(
    val action: ChannelSettingsAction,
    val intent: ChannelSettingsIntent,
) {
    MakePrivate(ChannelSettingsAction.Visibility, ChannelSettingsIntent.MakePrivate),
    MakePublic(ChannelSettingsAction.Visibility, ChannelSettingsIntent.MakePublic),
    Archive(ChannelSettingsAction.Archive, ChannelSettingsIntent.Archive),
    Leave(ChannelSettingsAction.Leave, ChannelSettingsIntent.Leave),
    Delete(ChannelSettingsAction.Delete, ChannelSettingsIntent.Delete),
    Disconnect(ChannelSettingsAction.Disconnect, ChannelSettingsIntent.Disconnect),
}

/** What the page renders, resolved from [ChannelSettingsState] (and fixtures in screenshot tests). */
internal data class ChannelSettingsUiModel(
    val channel: HomeChannelRow,
    val memberSlice: SharedServerChannelMembersSlice,
    val pinned: Boolean,
    val muted: Boolean,
    val permissions: ChannelSettingsPermissions,
    val writeActionsEnabled: Boolean,
    val canStopAllAgents: Boolean,
    val actionInFlight: ChannelSettingsAction? = null,
    val profileStatus: ChannelProfileUpdateStatus = ChannelProfileUpdateStatus.Idle,
    val profileErrorCode: String? = null,
    val profileErrorServerCode: String? = null,
    val profileErrorMessage: String? = null,
    val profileErrorTraceId: String? = null,
    /** A rename refused for an archived channel's name (web `archivedCollision`); null hides the warning. */
    val profileCollision: ChannelInfoArchivedCollision? = null,
    /** Legacy Slack bridge state (kept for non-Settings callers); Channel Settings uses [imBridge]. */
    val slackBridge: ChannelSlackBridgeState? = null,
    /** Unified IM bridge row state (`ChannelImBridgeRow.tsx`). */
    val imBridge: ChannelImBridgeRowUiState = ChannelImBridgeRowUiState(),
    /** Move to section (web ChannelSectionSelect, Pinned included); null keeps the Pin switch. */
    val section: ChannelSectionPlacement? = null,
    /**
     * A private channel the viewer can connect one of their servers to
     * ([channelSettingsOffersPrivateMemberConnect]): draws Channel settings › Connect your servers
     * (slock #16395/#16454) instead of a host-only Connected servers section.
     */
    val privateMemberConnect: Boolean = false,
    /**
     * A Guest of the host bound to this channel ([channelSettingsOffersGuestMemberConnect],
     * slock #16375/#16389): the members strip's dashed tile connects their server instead of Add.
     */
    val guestConnectEntry: Boolean = false,
    /** A conversion to an external channel is under way (hides completed external-channel settings, slock #16389). */
    val conversionInProgress: Boolean = false,
    /** The server's name: who a public channel reaches, and who sees its name and description. */
    val serverName: String? = null,
    /** Whether this server's public page is live (`publicPageLive`); null leaves the row up so the server decides. */
    val serverPublicPageLive: Boolean? = null,
    /** Display value for the Visible to visitors switch (pending tap in flight, else `channel.guestVisible`). */
    val visitorVisible: Boolean = channel.guestVisible,
    /** Refusal code from `PATCH channels/:id { visitorVisible }`, rendered inline under the row's description. */
    val visitorVisibleErrorCode: String? = null,
    val visitorVisibleErrorServerCode: String? = null,
    val visitorVisibleErrorMessage: String? = null,
    /** Trace ID of the refused `visitorVisible` request, rendered under the row with a copy action. */
    val visitorVisibleErrorTraceId: String? = null,
)

internal class ChannelSettingsCallbacks(
    val onOpenMembers: () -> Unit = {},
    val onAddMember: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onTogglePin: () -> Unit = {},
    val onSetVisitorVisible: (Boolean) -> Unit = {},
    val onSaveProfile: (name: String, description: String, slackBridge: ChannelSlackBridgeSelection?) -> Unit = { _, _, _ -> },
    val onRefreshSlackBridge: (suspend () -> ChannelSlackBridgeReadOutcome)? = null,
    val onClearProfileStatus: () -> Unit = {},
    val onConfirm: (ChannelSettingsConfirm) -> Unit = {},
    val onUnarchive: () -> Unit = {},
    val onStopAllAgents: () -> Unit = {},
    val onMoveSection: (List<ChannelSectionMove>) -> Unit = {},
    val onCreateSection: (name: String, emoji: String?) -> Unit = { _, _ -> },
    val onConnectServers: () -> Unit = {},
    val onGuestConnectServers: () -> Unit = {},
    val onRetryImBridge: () -> Unit = {},
    val onRunImBridgeStep: (ImBridgeLinkAction, ImBridgeLink) -> Unit = { _, _ -> },
    val onOpenImBridgeSettings: () -> Unit = {},
    val onOpenImBridgeConnection: (provider: String, section: ImBridgeConnectionSection?) -> Unit = { _, _ -> },
    val onCreateImBridgeDialogController: ((CoroutineScope) -> ImBridgeLinkDialogController)? = null,
    val onImBridgeToast: (String) -> Unit = {},
)

/** The rename's archived-name warning as [ChannelInfoForm] shows it, with its store hooks. */
internal class ChannelInfoArchivedCollision(
    val collision: ArchivedNameCollision,
    val unarchiving: Boolean,
    val onUnarchive: () -> Unit,
    val onOpen: () -> Unit,
    val onClear: () -> Unit,
)

/** The warning from the settings store's state, or null when there is none. */
internal fun ChannelSettingsState.archivedCollisionFor(store: ChannelSettingsStore): ChannelInfoArchivedCollision? =
    profileCollision?.let { collision ->
        ChannelInfoArchivedCollision(
            collision = collision,
            unarchiving = collisionUnarchiving,
            onUnarchive = { store.dispatch(ChannelSettingsIntent.UnarchiveArchivedCollision) },
            onOpen = { store.dispatch(ChannelSettingsIntent.OpenArchivedCollision) },
            onClear = { store.dispatch(ChannelSettingsIntent.ClearArchivedCollision) },
        )
    }

internal data class ChannelSettingsFailureLabels(
    val update: String,
    val visibility: String,
    val archive: String,
    val unarchive: String,
    val delete: String,
    val disconnect: String,
)

@Composable
internal fun channelSettingsFailureLabels(): ChannelSettingsFailureLabels =
    ChannelSettingsFailureLabels(
        update = stringResource(Res.string.thread_settings_update_failed),
        visibility = stringResource(Res.string.channel_settings_visibility_failed),
        archive = stringResource(Res.string.thread_error_archive_channel),
        unarchive = stringResource(Res.string.channel_settings_unarchive_failed),
        delete = stringResource(Res.string.thread_error_delete_channel),
        disconnect = stringResource(Res.string.joint_disconnect_failed),
    )

/**
 * Web keeps the server's `{ error }` where it has one (`axiosErr.response?.data?.error ||
 * fallback`) and its own fallback otherwise.
 */
internal fun channelSettingsFailureMessage(
    failure: ChannelSettingsEffect.Failure,
    labels: ChannelSettingsFailureLabels,
    strings: ErrorPresentationStrings,
): String {
    val fallback =
        when (failure.action) {
            ChannelSettingsAction.Visibility -> labels.visibility
            ChannelSettingsAction.Archive -> labels.archive
            ChannelSettingsAction.Unarchive -> labels.unarchive
            ChannelSettingsAction.Delete -> labels.delete
            ChannelSettingsAction.Disconnect -> labels.disconnect
            else -> labels.update
        }
    return channelSettingsDisconnectFailureMessage(failure, strings, fallback)
}

internal fun channelSettingsProfileFailureMessage(
    errorCode: String?,
    errorServerCode: String?,
    errorMessage: String?,
    strings: ErrorPresentationStrings,
    partialSlackLabel: String,
    unarchiveFallback: String,
    updateFallback: String,
): String {
    val presentation =
        ScreenError(
            code = errorCode.orEmpty(),
            retryable = false,
            serverMessage = errorMessage,
            serverCode = errorServerCode,
        ).errorPresentation()
    val scrubbedReason =
        if (presentation.rawServerMessagePriority == RawServerMessagePriority.ServerMessageFirst) {
            usableServerRefusalMessage(presentation.rawServerMessage)
        } else {
            null
        }
    return when (errorCode) {
        CHANNEL_SETTINGS_SLACK_BRIDGE_PARTIAL_FAILURE ->
            if (scrubbedReason != null && !partialSlackLabel.contains(scrubbedReason, ignoreCase = true)) {
                "$partialSlackLabel $scrubbedReason"
            } else {
                partialSlackLabel
            }
        CHANNEL_SETTINGS_ARCHIVED_UNARCHIVE_FAILED ->
            when {
                scrubbedReason != null -> scrubbedReason
                presentation.key != ErrorPresentationKey.Generic -> strings.value(presentation.key)
                else -> unarchiveFallback
            }
        else ->
            when {
                scrubbedReason != null -> scrubbedReason
                presentation.key != ErrorPresentationKey.Generic -> strings.value(presentation.key)
                else -> updateFallback
            }
    }
}

internal fun channelSettingsSlackDialogFailureMessage(
    errorCode: String?,
    errorServerCode: String?,
    errorMessage: String?,
    strings: ErrorPresentationStrings,
    fallback: String,
): String {
    val presentation =
        ScreenError(
            code = errorCode.orEmpty(),
            retryable = false,
            serverMessage = errorMessage,
            serverCode = errorServerCode,
        ).errorPresentation()
    val scrubbedReason =
        if (presentation.rawServerMessagePriority == RawServerMessagePriority.ServerMessageFirst) {
            usableServerRefusalMessage(presentation.rawServerMessage)
        } else {
            null
        }
    return when {
        scrubbedReason != null -> scrubbedReason
        presentation.key != ErrorPresentationKey.Generic -> strings.value(presentation.key)
        else -> fallback
    }
}

/**
 * The details' frame (raft-design channel.md, "The channel details"): on a phone a pushed page
 * whose head is Back and Details (the channel's name is the page's first line, so the head doesn't
 * repeat it); on the wide layout the first page of the profile column's details cell, beside the
 * conversation in its row, whose head is Details and the side pane's Close (×; [RaftPanelBackHeader] in a
 * [LocalRaftSidePanePage]), with no Expand. The panel head is 44 under a mouse or trackpad and 56 with a finger,
 * over the canvas.
 */
@Composable
internal fun ChannelSettingsScaffold(
    refreshing: Boolean,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    RaftDesignSystemTheme {
        Column(modifier = Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
            RaftPanelBackHeader(
                title = stringResource(Res.string.channel_details_title),
                subtitle = null,
                onBack = onBack,
                topSafeArea = raftTopSafeAreaPadding(),
                refreshing = refreshing,
            )
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) { content() }
        }
    }
}

/** web `stack-y-6`: 24 between the details' sections. */
private val ChannelDetailsSectionGap = 24.dp // not a token: the web writes `stack-y-6`, not `--section-gap`

/** web `--surface-inset`: the details' side margin, 16 under a mouse or trackpad, 20 with a finger. */
@Composable
private fun channelDetailsSurfaceInset(): Dp =
    if (RaftTheme.pointerInput == RaftPointerInput.Fine) 16.dp else 20.dp

/**
 * The channel details' body (web EditChannelDialog in ChannelDetailsSurface, raft-design
 * channel.md), the same on a phone and on the wide layout, in the web order: the channel's icon,
 * name, tag and description (Edit turns them into fields in place), the members card, the
 * announcement, the connected servers, Channel settings (Public or Private with Make private or
 * Make public, Slack), Your preferences (Notifications or Mute, Sidebar
 * section, Collapse long messages), then the actions as rows colored by their risk. The body sits
 * on the surface inset, `py-4`, 24 between sections.
 */
@Composable
internal fun ChannelSettingsContent(
    model: ChannelSettingsUiModel,
    longMessageCollapseSetting: RaftLongMessageCollapseConversationSetting,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    /** The channel's notification level row (design §4.3: "Notifications" next to Mute); null hides it. */
    notificationLevelTarget: RaftNotificationLevelTarget? = null,
    /** Reload the server's notification levels when the select appears (off in fixtures). */
    refreshNotificationLevels: Boolean = true,
    /** Channel announcements: the Announcement row after the members (ChannelSettingsAnnouncementSection); null hides it. */
    announcement: (@Composable () -> Unit)? = null,
    /**
     * Connected servers (web `serversSection`, after the announcement): a joint channel's, or a
     * private one offering Connect your servers ([JointConnectedServersSection]); null hides it.
     */
    servers: (@Composable () -> Unit)? = null,
    callbacks: ChannelSettingsCallbacks,
) {
    // task #177: standalone page; the last row clears the system navigation bar.
    val bottomSafeArea = raftBottomSafeAreaPadding()
    val inset = channelDetailsSurfaceInset()
    val channel = model.channel
    val offersVisitorVisible = channelSettingsOffersVisitorVisible(channel, model.permissions, model.serverPublicPageLive)
    var visitorVisibleLatched by remember(channel.channelId) { mutableStateOf(offersVisitorVisible) }
    if (offersVisitorVisible && !visitorVisibleLatched) {
        visitorVisibleLatched = true
    }
    val showVisitorVisibleRow =
        channelSettingsShowsVisitorVisible(channel, model.permissions) && (offersVisitorVisible || visitorVisibleLatched)
    ProvideRaftImeViewportCoordinator {
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .raftSafeAreaHorizontalPadding()
                    .raftDismissKeyboardOnScroll(),
            contentPadding = rememberRaftImeAwareContentPadding(start = inset, top = 16.dp, end = inset, bottom = 16.dp + bottomSafeArea),
            verticalArrangement = Arrangement.spacedBy(ChannelDetailsSectionGap),
        ) {
        item(key = "identity") {
            ChannelDetailsIdentitySection(model = model, callbacks = callbacks)
        }
        item(key = "members") {
            ChannelMembersSection(
                slice = model.memberSlice,
                fallbackCount = channel.memberCount,
                canAdd = model.memberSlice.canAddMembers && !channel.archived,
                guestConnect = model.guestConnectEntry,
                agentStatusResolver = agentStatusResolver,
                onOpen = callbacks.onOpenMembers,
                onAdd = callbacks.onAddMember,
                onGuestConnect = callbacks.onGuestConnectServers,
            )
        }
        if (announcement != null) {
            item(key = "announcement") { announcement() }
        }
        if (servers != null && channelSettingsIsJoint(channel) && !model.conversionInProgress) {
            item(key = "joint-connections") { servers() }
        }
        if (channelDetailsHasChannelSettings(model, visitorVisibleShown = showVisitorVisibleRow)) {
            item(key = "channel-settings") {
                ChannelDetailsChannelSettingsSection(
                    model = model,
                    showVisitorVisible = showVisitorVisibleRow,
                    callbacks = callbacks,
                )
            }
        }
        item(key = "preferences") {
            ChannelPreferencesSection(
                // A muted conversation keeps its Unmute even where mute is no longer offered.
                muteSupported = channel.activityMuteSupported || model.muted,
                muted = model.muted,
                pinned = model.pinned,
                enabled = model.writeActionsEnabled,
                longMessageCollapseSetting = longMessageCollapseSetting,
                onToggleMute = callbacks.onToggleMute,
                onTogglePin = callbacks.onTogglePin,
                notificationLevelTargetInput = notificationLevelTarget,
                refreshNotificationLevels = refreshNotificationLevels,
                section = model.section,
                onMoveSection = callbacks.onMoveSection,
                onCreateSection = callbacks.onCreateSection,
            )
        }
        val actions = channelSettingsActionRows(model).filterNot(::channelSettingsIsVisibilityAction)
        if (actions.isNotEmpty()) {
            item(key = "actions") {
                ChannelActionsSection(
                    actions = actions,
                    enabled = model.writeActionsEnabled,
                    actionInFlight = model.actionInFlight,
                    callbacks = callbacks,
                )
            }
        }
        }
    }
}

/** One action of the details, in the web order ([channelSettingsActionRows]). */
internal enum class ChannelSettingsActionRow {
    MakePrivate,
    MakePublic,
    Archive,
    Unarchive,
    Leave,
    StopAllAgents,
    Delete,
    Disconnect,
}

/**
 * Web `channel-settings-action-zone`: visibility → Archive / Unarchive → Leave → Stop All Agents →
 * Delete (Disconnect on a joint channel). An archived channel offers only Unarchive. The visibility
 * action is drawn in Channel settings' Public or Private row ([channelSettingsIsVisibilityAction]),
 * the rest as the rows at the end of the details.
 */
internal fun channelSettingsActionRows(model: ChannelSettingsUiModel): List<ChannelSettingsActionRow> {
    val channel = model.channel
    val permissions = model.permissions
    return buildList {
        if (channelSettingsShowsVisibilityAction(channel, permissions)) {
            add(if (channelSettingsCanMakePublic(channel)) ChannelSettingsActionRow.MakePublic else ChannelSettingsActionRow.MakePrivate)
        }
        if (channelSettingsShowsArchiveAction(channel, permissions)) {
            add(if (channel.archived) ChannelSettingsActionRow.Unarchive else ChannelSettingsActionRow.Archive)
        }
        if (channelSettingsCanLeave(channel)) add(ChannelSettingsActionRow.Leave)
        if (model.canStopAllAgents) add(ChannelSettingsActionRow.StopAllAgents)
        if (
            channelSettingsShowsDeleteAction(channel, permissions) &&
            !channelSettingsHostCannotDisconnect(channel)
        ) {
            when {
                channelSettingsCanDisconnect(channel) -> add(ChannelSettingsActionRow.Disconnect)
                channelSettingsCanDelete(channel) -> add(ChannelSettingsActionRow.Delete)
            }
        }
    }
}

/** Make private and Make public: the Public or Private row's button, not an action at the end (raft-design channel.md). */
internal fun channelSettingsIsVisibilityAction(row: ChannelSettingsActionRow): Boolean =
    row == ChannelSettingsActionRow.MakePrivate || row == ChannelSettingsActionRow.MakePublic

/** Whether the Channel settings group has a row: visibility, Visible to visitors, IM bridge, or Connect your servers. */
internal fun channelDetailsHasChannelSettings(
    model: ChannelSettingsUiModel,
    visitorVisibleShown: Boolean =
        channelSettingsOffersVisitorVisible(model.channel, model.permissions, model.serverPublicPageLive),
): Boolean =
    channelSettingsActionRows(model).any(::channelSettingsIsVisibilityAction) ||
        visitorVisibleShown ||
        model.imBridge.isRowShown(model.permissions.canEditChannel) ||
        model.privateMemberConnect

/**
 * The top of the details, read first (web ChannelDetailsIdentity): the channel's icon, name and
 * tag, and its description folded after three lines with Show more. People who can edit the
 * channel have Edit at the end of the name's line, which turns the block into the Name and
 * Description fields in place ([ChannelInfoForm]); a save that goes through, or Cancel, turns it back.
 */
@Composable
private fun ChannelDetailsIdentitySection(model: ChannelSettingsUiModel, callbacks: ChannelSettingsCallbacks) {
    val channel = model.channel
    val permissions = model.permissions
    val canEdit = channelSettingsShowsInfo(channel, permissions)
    var editing by remember(channel.channelId) { mutableStateOf(false) }
    LaunchedEffect(model.profileStatus) {
        if (model.profileStatus == ChannelProfileUpdateStatus.Succeeded && editing) editing = false
    }
    if (editing && canEdit) {
        ChannelInfoForm(
            channel = channel,
            nameEditable = permissions.editMetadata && !channelSettingsIsAllChannel(channel),
            enabled = model.writeActionsEnabled,
            status = model.profileStatus,
            errorCode = model.profileErrorCode,
            errorServerCode = model.profileErrorServerCode,
            slackBridge = null,
            onSave = callbacks.onSaveProfile,
            onClearStatus = callbacks.onClearProfileStatus,
            archivedCollision = model.profileCollision,
            errorMessage = model.profileErrorMessage,
            errorTraceId = model.profileErrorTraceId,
            whoSees = channelDetailsWhoSees(channel, model.serverName),
            onCancel = { editing = false },
        )
    } else {
        ChannelDetailsIdentity(channel = channel, onEdit = if (canEdit) ({ editing = true }) else null)
    }
}

/** Web `whoSees`: who sees the name and description, under the fields. */
@Composable
private fun channelDetailsWhoSees(channel: HomeChannelRow, serverName: String?): String? =
    when {
        channelSettingsIsJoint(channel) || channel.hasExternalRelation -> stringResource(Res.string.channel_details_shown_external)
        channelSettingsIsPrivate(channel) -> stringResource(Res.string.channel_details_shown_to_members)
        !serverName.isNullOrBlank() -> stringResource(Res.string.channel_details_shown_to_server, serverName)
        else -> null
    }

/**
 * Web ChannelDetailsIdentity: the channel's icon tile (the one icon source, [raftChannelKindGlyph]),
 * its name in bold, its tag (Public, Private or Joint Channel; and Archived), then Edit at the end
 * of the line ([onEdit] null: none). The description is body text folded after three lines, with
 * Show more and Show less. A long press copies the name or the description.
 */
@Composable
private fun ChannelDetailsIdentity(channel: HomeChannelRow, onEdit: (() -> Unit)?) {
    val colors = RaftTheme.colors
    val description = channel.subtitle?.trim().takeUnless { it.isNullOrBlank() }
    val name = channel.name.removePrefix("#")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RaftIconTile(size = RaftIconTileSize.Md) {
                    RaftChannelKindIcon(
                        channel.raftChannelKindGlyph(serverPublicPageLive = false),
                        size = RaftIconTileSize.Md.icon,
                        color = raftArgbHex(LocalRaftContentColor.current),
                    )
                }
                RaftText(
                    text = name,
                    modifier = Modifier.weight(1f, fill = false).raftCopyable(name),
                    style = RaftTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                RaftBadge(text = channelSettingsStatusLabel(channel), appearance = RaftBadgeAppearance.Outline)
                if (channel.archived) {
                    RaftBadge(
                        text = stringResource(Res.string.channel_settings_status_archived),
                        appearance = RaftBadgeAppearance.Soft,
                        variant = RaftBadgeVariant.Muted,
                    )
                }
            }
            if (onEdit != null) {
                RaftButton(
                    text = stringResource(Res.string.common_edit),
                    onClick = onEdit,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftComputersIcon(RaftLucideIconName.Pencil) },
                )
            }
        }
        if (description != null) {
            var expanded by remember(description) { mutableStateOf(false) }
            var folded by remember(description) { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftText(
                    text = description,
                    modifier = Modifier.raftCopyable(description),
                    style = RaftTheme.typography.callout,
                    color = colors.foreground,
                    maxLines = if (expanded) Int.MAX_VALUE else ChannelDetailsDescriptionLines,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { layout ->
                        if (!expanded && folded != layout.hasVisualOverflow) folded = layout.hasVisualOverflow
                    },
                )
                if (folded || expanded) {
                    RaftTextLink(
                        text = stringResource(if (expanded) Res.string.channel_details_show_less else Res.string.channel_details_show_more),
                        onClick = { expanded = !expanded },
                        style = RaftTheme.typography.callout,
                    )
                }
            }
        }
    }
}

/** raft-design channel.md: the description folds after three lines. */
private const val ChannelDetailsDescriptionLines = 3

/** The header's channel name, shown and copied as `#name` (one `#`, whatever the stored form). */
internal fun channelSettingsHeaderName(name: String): String = "#${name.removePrefix("#")}"

@Composable
private fun channelSettingsStatusLabel(channel: HomeChannelRow): String =
    when {
        channelSettingsIsJoint(channel) -> stringResource(Res.string.channel_settings_status_joint)
        channelSettingsIsPrivate(channel) -> stringResource(Res.string.channel_settings_status_private)
        else -> stringResource(Res.string.channel_settings_status_public)
    }

/**
 * Web MembersStrip, a card (raft-design channel.md): its heading row ("Members", then "N humans ·
 * M agents" and a chevron), then up to three rows of 35dp faces under it (agents carry their live
 * activity light), a `+N` tile when they overflow and the dashed add tile, which opens Add Member
 * directly. The whole card hovers and opens the member list as one (slock #14364); in the wide
 * column the list opens in the same column, with Back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChannelMembersSection(
    slice: SharedServerChannelMembersSlice,
    fallbackCount: Int?,
    canAdd: Boolean,
    agentStatusResolver: RaftAgentStatusResolver,
    onOpen: () -> Unit,
    onAdd: () -> Unit,
    guestConnect: Boolean = false,
    onGuestConnect: () -> Unit = {},
    fallbackMembers: List<build.raft.app.model.MemberProfile> = emptyList(),
) {
    val effectiveSlice =
        if (slice.members.isEmpty() && fallbackMembers.isNotEmpty()) {
            slice.copy(members = fallbackMembers, storedStandIn = true)
        } else {
            slice
        }
    val members = effectiveSlice.members.distinctBy { it.id }
    val loading =
        effectiveSlice.status == SharedServerMembersLoadStatus.InFlight &&
            members.isEmpty() &&
            effectiveSlice.externalMembers.isEmpty()
    val summary = channelSettingsMemberSummary(slice = effectiveSlice, fallbackCount = fallbackCount)
    val showAddTile = canAdd || guestConnect
    RaftListRowGroup(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cardWidth = maxWidth
            val summaryMaxWidth = channelSettingsMembersSummaryMaxWidth(cardWidth)
            val stripWidth = (cardWidth - 32.dp).coerceAtLeast(0.dp)
            Column(Modifier.fillMaxWidth().raftClickable(onClick = onOpen, tier = RaftHoverTier.Subtle)) {
                RaftListRow(
                    title = stringResource(Res.string.channel_settings_members),
                    variant = RaftListRowVariant.Plain,
                    trailing = {
                        RaftListRowValue(summary, maxWidth = summaryMaxWidth)
                        RaftListRowChevron()
                    },
                )
                // A row that belongs to the heading (ListRow `attached`): no top inset, the row's 12 under it.
                Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    val columns = channelSettingsMemberStripColumns(stripWidth)
                    val visible = channelSettingsMemberStripVisibleCount(members.size + slice.externalMembers.size, columns, showAddTile)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(ChannelSettingsStripGap),
                        verticalArrangement = Arrangement.spacedBy(ChannelSettingsStripGap),
                    ) {
                        if (loading) {
                            repeat(3) {
                                RaftSkeleton(Modifier.size(ChannelSettingsStripTile), variant = RaftSkeletonVariant.Circle)
                            }
                        } else {
                            members.take(visible).forEach { member -> ChannelSettingsMemberAvatar(member, agentStatusResolver) }
                            slice.externalMembers.take((visible - members.size).coerceAtLeast(0)).forEach { external ->
                                RaftAppAvatar(
                                    // An external participant (web `type="app"`): their image, else initials.
                                    kind = RaftAvatarKind.Labeled,
                                    avatarWireValue = external.avatarUrl,
                                    label = external.displayName,
                                    avatarSize = ChannelSettingsStripTile,
                                )
                            }
                            val overflow = members.size + slice.externalMembers.size - visible
                            if (overflow > 0) RaftAvatarGroupCount(text = "+$overflow", size = RaftAvatarSize.Md)
                        }
                        // raft-design Shape › The add slot (slock #19218): the avatar's dashed square
                        // with the kind's add icon, the place a new member would take.
                        if (canAdd) {
                            RaftAddSlot(
                                contentDescription = stringResource(Res.string.thread_action_add_member),
                                onClick = onAdd,
                                size = ChannelSettingsStripTile,
                                enabled = !loading,
                            ) { ChannelMembersAddSlotIcon(RaftLucideIconName.UserPlus) }
                        } else if (guestConnect) {
                            // A Guest's Connect your servers (slock #16375/#16389): the same slot with a Plug.
                            RaftAddSlot(
                                contentDescription = stringResource(Res.string.joint_member_connect_menu_item),
                                onClick = onGuestConnect,
                                size = ChannelSettingsStripTile,
                                modifier = Modifier.testTag(ChannelSettingsMembersGuestConnectTag),
                                enabled = !loading,
                            ) { ChannelMembersAddSlotIcon(RaftLucideIconName.Plug) }
                        }
                    }
                }
            }
        }
    }
}

/** An add slot's icon in the slot's ink (`foreground-muted`, `foreground-disabled` while it loads). */
@Composable
private fun ChannelMembersAddSlotIcon(name: RaftLucideIconName) {
    RaftLucideIcon(name, modifier = Modifier.fillMaxSize(), color = raftArgbHex(LocalRaftContentColor.current))
}

/**
 * Cap the trailing member count summary inside the card width so the localized "Members" row title
 * never truncates to "Memb..." in a 300-320dp wide Details side pane.
 */
internal fun channelSettingsMembersSummaryMaxWidth(cardWidth: Dp): Dp =
    (cardWidth - 162.dp).coerceIn(72.dp, 200.dp)

private val ChannelSettingsStripTile = 35.dp
private val ChannelSettingsStripGap = 8.dp
private const val ChannelSettingsStripMaxRows = 3

internal fun channelSettingsMemberStripColumns(width: Dp): Int =
    ((width + ChannelSettingsStripGap) / (ChannelSettingsStripTile + ChannelSettingsStripGap)).toInt().coerceAtLeast(1)

/**
 * Web `getVisibleMemberLimit`: three rows; the add slot is always kept, and once members overflow
 * one more slot goes to `+N`.
 */
internal fun channelSettingsMemberStripVisibleCount(total: Int, columns: Int, withAddSlot: Boolean = false): Int {
    val capacity = ChannelSettingsStripMaxRows * columns
    val addSlots = if (withAddSlot) 1 else 0
    return if (total + addSlots <= capacity) total else (capacity - addSlots - 1).coerceAtLeast(0)
}

/**
 * Web `membersSummary` / `membersSummaryWithSlack` / `…WithFeishu` / `…WithExternal` ("4 humans ·
 * 2 agents · 1 Slack"; slock #17896 names the external part by [externalMembersWording]), or loading.
 */
@Composable
private fun channelSettingsMemberSummary(slice: SharedServerChannelMembersSlice, fallbackCount: Int?): String {
    if (slice.status == SharedServerMembersLoadStatus.InFlight && slice.members.isEmpty()) {
        return stringResource(Res.string.common_loading)
    }
    if (slice.status != SharedServerMembersLoadStatus.Loaded && slice.members.isEmpty()) {
        return (fallbackCount ?: 0).toString()
    }
    val members = slice.members.distinctBy { it.id }
    if (slice.storedStandIn && slice.status != SharedServerMembersLoadStatus.Loaded && fallbackCount != null && fallbackCount > members.size) {
        return fallbackCount.toString()
    }
    val humans = members.count { it.kind == MemberKind.Human }
    val agents = members.count { it.kind == MemberKind.Agent }
    val parts =
        buildList {
            add(
                if (humans == 1) stringResource(Res.string.channel_settings_members_humans_one, humans)
                else stringResource(Res.string.channel_settings_members_humans_other, humans)
            )
            add(
                if (agents == 1) stringResource(Res.string.channel_settings_members_agents_one, agents)
                else stringResource(Res.string.channel_settings_members_agents_other, agents)
            )
            if (slice.externalMembers.isNotEmpty()) {
                val wording = externalMembersWording(slice.externalMembers.map { it.provider })
                add(stringResource(wording.membersCountResource(), slice.externalMembers.size))
            }
        }
    return parts.joinToString(" · ")
}

internal fun channelSettingsMemberCountLabel(
    slice: SharedServerChannelMembersSlice,
    fallbackCount: Int?,
    loadingLabel: String,
): String =
    when {
        slice.status == SharedServerMembersLoadStatus.Loaded -> slice.members.size.toString()
        slice.status == SharedServerMembersLoadStatus.InFlight && slice.members.isEmpty() -> loadingLabel
        else -> (fallbackCount ?: slice.members.size).toString()
    }

@Composable
private fun ChannelSettingsMemberAvatar(member: MemberProfile, agentStatusResolver: RaftAgentStatusResolver) {
    val avatar: @Composable () -> Unit = {
        RaftMemberAvatar(
            identity = RaftMemberAvatarIdentity(member.kind, member.id.value, member.serverId?.value),
            label = member.raftAvatarName(),
            avatarSize = ChannelSettingsStripTile,
            carriedAvatarWireValue = member.avatarWireValueForAvatarSlot(),
        )
    }
    if (member.kind != MemberKind.Agent) {
        avatar()
        return
    }
    // Web AgentActivityDot: the agent's live activity in the corner; it never pulses.
    val indicator = rememberRaftAgentStatusIndicatorState(agentStatusResolver, member.id.value)
    RaftAvatarWithStatus(
        statusColor = indicator?.color,
        avatarSize = ChannelSettingsStripTile,
        // The face's cutout is the members card under it.
        cutoutColor = RaftTheme.surfaceColor,
    ) { avatar() }
}

/**
 * The Name and Description fields Edit opens in place (web EditChannelDialog identity form): the
 * archived-name warning above the name when a rename hit one, Name, Description with who sees them
 * under it ([whoSees]), the failure banner, then Save and Cancel at the start of the line. Save
 * stays off until something changed; Cancel drops the draft and ends the edit ([onCancel]).
 */
@Composable
internal fun ChannelInfoForm(
    channel: HomeChannelRow,
    nameEditable: Boolean,
    enabled: Boolean,
    status: ChannelProfileUpdateStatus,
    errorCode: String?,
    slackBridge: ChannelSlackBridgeState?,
    onSave: (name: String, description: String, slackBridge: ChannelSlackBridgeSelection?) -> Unit,
    onClearStatus: () -> Unit,
    /** Unsaved edits. */
    onDirtyChange: (Boolean) -> Unit = {},
    /** The rename's archived-name warning (web EditChannelDialog `archivedCollision`); null hides it. */
    archivedCollision: ChannelInfoArchivedCollision? = null,
    /** Wire refusal code for [errorCode], preserved separately from HTTP/synthetic codes. */
    errorServerCode: String? = null,
    /** The server's reason for a failed profile save or Unarchive, shown in the failure banner. */
    errorMessage: String? = null,
    /** Server trace id of the failed profile save or unarchive request. */
    errorTraceId: String? = null,
    /** Who sees the name and description (web `whoSees`), under the Description field; null shows none. */
    whoSees: String? = null,
    /** Cancel: the edit ends. */
    onCancel: () -> Unit = {},
    /** `#587 site 11` (slock `#16506`): reads the Slack channel list on menu open / return / Retry. */
    onRefreshSlackBridge: (suspend () -> ChannelSlackBridgeReadOutcome)? = null,
) {
    val savedSlack = slackBridge?.pairedSlackChannelId
    var slackBaseline by remember(channel.channelId) { mutableStateOf(savedSlack) }
    var slackPick by remember(channel.channelId) { mutableStateOf(savedSlack) }
    LaunchedEffect(savedSlack) {
        if (slackBaseline != savedSlack) {
            if (slackPick == slackBaseline) slackPick = savedSlack
            slackBaseline = savedSlack
        }
    }
    val slackDirty = slackBridge != null && slackPick != savedSlack
    val savedName = channel.name.removePrefix("#")
    val savedDescription = channel.subtitle.orEmpty()
    var name by remember(channel.channelId) { mutableStateOf(savedName) }
    var description by remember(channel.channelId) { mutableStateOf(savedDescription) }
    // A background reload moves the saved values; the fields follow them only while untouched.
    var baseline by remember(channel.channelId) { mutableStateOf(savedName to savedDescription) }
    LaunchedEffect(savedName, savedDescription) {
        if (baseline != savedName to savedDescription) {
            if (name.trim() == baseline.first.trim()) name = savedName
            if (description.trim() == baseline.second.trim()) description = savedDescription
            baseline = savedName to savedDescription
        }
    }
    val saving = status == ChannelProfileUpdateStatus.InFlight
    val trimmedName = name.trim()
    val trimmedDescription = description.trim()
    val dirty = trimmedName != savedName.trim() || trimmedDescription != savedDescription.trim() || slackDirty
    LaunchedEffect(dirty) { onDirtyChange(dirty) }
    val nameInvalid = trimmedName.isNotEmpty() && !trimmedName.isSubmittableChannelName()
    val nameError =
        when {
            nameInvalid -> stringResource(Res.string.channel_create_error_name_format)
            status == ChannelProfileUpdateStatus.Failed && errorCode == "channel_name_invalid" ->
                stringResource(Res.string.channel_create_error_name_format)
            else -> null
        }
    val clearStatusOnEdit: () -> Unit = { if (status != ChannelProfileUpdateStatus.Idle && !saving) onClearStatus() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Web: the warning sits above the name it is about, with Unarchive (when allowed) and Open
        // Channel; no Change Name on a rename, the field is right below.
        archivedCollision?.let { warning ->
            ArchivedNameCollisionBanner(
                archivedChannelName = warning.collision.archivedChannelName,
                canUnarchive = warning.collision.canUnarchive,
                unarchiving = warning.unarchiving,
                onUnarchive = warning.onUnarchive,
                onOpen = warning.onOpen,
                onChangeName = null,
            )
        }
        val dismissKeyboard = rememberRaftKeyboardDismiss()
        val nameEditor =
            rememberRaftDesignSystemEditor(
                keyboardOptions = RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions.copy(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { dismissKeyboard() }),
                keyboardHeightChange = {},
                focusRequester = remember { FocusRequester() },
                autoFocus = false,
                onFocus = {},
                onBlur = {},
            )
        RaftField(
            label = stringResource(Res.string.thread_settings_name),
            required = true,
            error = nameError,
            enabled = enabled && nameEditable && !saving,
        ) {
            RaftTextField(
                value = name,
                modifier = Modifier.fillMaxWidth().then(nameEditor.modifier),
                keyboardOptions = nameEditor.keyboardOptions,
                keyboardActions = nameEditor.keyboardActions,
                onValueChange = {
                    name = it
                    clearStatusOnEdit()
                    // Web `handleNameChange`: a new name drops the warning.
                    archivedCollision?.onClear?.invoke()
                },
                placeholder = stringResource(Res.string.thread_settings_name_placeholder),
            )
        }
        RaftField(
            label = stringResource(Res.string.thread_settings_description),
            description = whoSees,
            optional = true,
            enabled = enabled && !saving,
        ) {
            RaftTextarea(
                value = description,
                onValueChange = {
                    description = it
                    clearStatusOnEdit()
                },
                placeholder = stringResource(Res.string.thread_settings_description_placeholder),
                inputModifier = rememberRaftTextareaEditorModifier(),
            )
        }
        if (slackBridge != null) {
            ChannelSlackBridgeField(
                state = slackBridge,
                selected = slackPick,
                enabled = enabled && !saving,
                onSelect = {
                    slackPick = it
                    clearStatusOnEdit()
                },
                onRefresh = onRefreshSlackBridge,
            )
        }
        // Web: the warning takes the place of the error for the refused rename.
        val namedByWarning = errorCode == ARCHIVED_NAME_COLLISION && archivedCollision != null
        if (status == ChannelProfileUpdateStatus.Failed && errorCode != "channel_name_invalid" && !namedByWarning) {
            val errorStrings = localizedErrorPresentationStrings()
            RaftBanner(
                description =
                    channelSettingsProfileFailureMessage(
                        errorCode = errorCode,
                        errorServerCode = errorServerCode,
                        errorMessage = errorMessage,
                        strings = errorStrings,
                        partialSlackLabel = stringResource(Res.string.channel_settings_slack_partial_failure),
                        unarchiveFallback = stringResource(Res.string.channel_create_failed_unarchive),
                        updateFallback = stringResource(Res.string.thread_settings_update_failed),
                    ),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
            )
            RaftTraceIdNote(errorTraceId)
        }
        // Web: Save, then Cancel, at the start of the line under the fields.
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftButton(
                text = stringResource(Res.string.common_save),
                onClick = {
                    onSave(trimmedName, trimmedDescription, if (slackDirty) ChannelSlackBridgeSelection(slackPick) else null)
                },
                variant = RaftButtonVariant.Primary,
                enabled =
                    enabled &&
                        dirty &&
                        trimmedName.isSubmittableChannelName() &&
                        trimmedDescription.length <= ChannelSettingsDescriptionLimit,
                loading = saving,
                loadingLabel = stringResource(Res.string.thread_settings_saving),
            )
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = {
                    name = savedName
                    description = savedDescription
                    slackPick = savedSlack
                    clearStatusOnEdit()
                    // Web `resetDraft` drops the warning too.
                    archivedCollision?.onClear?.invoke()
                    onCancel()
                },
                variant = RaftButtonVariant.Ghost,
                enabled = !saving,
            )
        }
    }
}

/**
 * Web ChannelSlackBridgeField: "Connect to Slack" with its line, and the Slack channel select
 * ([ChannelSlackBridgeSelect]).
 */
@Composable
private fun ChannelSlackBridgeField(
    state: ChannelSlackBridgeState,
    selected: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
    onRefresh: (suspend () -> ChannelSlackBridgeReadOutcome)? = null,
) {
    RaftField(
        label = stringResource(Res.string.channel_settings_slack_title),
        description = stringResource(Res.string.channel_settings_slack_detail),
        enabled = enabled,
        labelTrailing = { RaftBadge(text = stringResource(Res.string.channel_bridge_provider_slack), appearance = RaftBadgeAppearance.Outline) },
    ) {
        ChannelSlackBridgeSelect(state = state, selected = selected, enabled = enabled, onSelect = onSelect, onRefresh = onRefresh)
    }
}

/**
 * The Slack channel select: "Do not connect to Slack" first, then the Slack channels of the
 * channel's visibility; one the Raft app is not in yet, or paired with another channel, is listed
 * but can't be picked.
 */
@Composable
private fun ChannelSlackBridgeSelect(
    state: ChannelSlackBridgeState,
    selected: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
    label: String? = null,
    onRefresh: (suspend () -> ChannelSlackBridgeReadOutcome)? = null,
) {
    ChannelSlackBridgePicker(
        state = state,
        selected = selected,
        enabled = enabled,
        onSelect = onSelect,
        label = label,
        onRefresh = onRefresh,
    )
}

/** Server PATCH `/channels/:id`: "Description must be a string of at most 500 characters". */
private const val ChannelSettingsDescriptionLimit = 500

/**
 * Channel settings (web EditChannelDialog `channelSettingsSection`): the same for everyone in the
 * channel, for who can manage it. Public or Private with Make private or Make public at its end
 * (it keeps its confirmation), then Slack with Connect or Change, which opens
 * a dialog of its own. Its heading carries no hint: its name says whom it reaches.
 */
@Composable
private fun ChannelDetailsChannelSettingsSection(
    model: ChannelSettingsUiModel,
    showVisitorVisible: Boolean,
    callbacks: ChannelSettingsCallbacks,
) {
    val channel = model.channel
    val visibility = channelSettingsActionRows(model).firstOrNull(::channelSettingsIsVisibilityAction)
    val imBridgeShown = model.imBridge.isRowShown(model.permissions.canEditChannel)
    var imBridgeDialogOpen by remember(channel.channelId) { mutableStateOf(false) }
    ChannelDetailsSection(
        title = stringResource(Res.string.channel_details_channel_settings),
        icon = RaftLucideIconName.SlidersHorizontal,
    ) {
        var rowAfterFirst = false
        if (visibility != null) {
            val makePublic = visibility == ChannelSettingsActionRow.MakePublic
            val serverName = model.serverName?.takeIf { it.isNotBlank() }
            RaftListRow(
                title =
                    stringResource(
                        if (makePublic) Res.string.channel_settings_status_private else Res.string.channel_settings_status_public
                    ),
                variant = RaftListRowVariant.Plain,
                description =
                    when {
                        makePublic -> stringResource(Res.string.channel_details_private_description)
                        serverName != null -> stringResource(Res.string.channel_details_public_description, serverName)
                        else -> null
                    },
                wrapDescription = true,
                trailing = {
                    RaftButton(
                        text =
                            stringResource(
                                if (makePublic) Res.string.channel_settings_make_public else Res.string.thread_settings_make_private
                            ),
                        onClick = {
                            callbacks.onConfirm(if (makePublic) ChannelSettingsConfirm.MakePublic else ChannelSettingsConfirm.MakePrivate)
                        },
                        size = RaftButtonSize.Md,
                        enabled = model.writeActionsEnabled && model.actionInFlight == null,
                    )
                },
            )
            rowAfterFirst = true
        }
        if (showVisitorVisible) {
            val title = stringResource(Res.string.channel_settings_visitor_visible_title)
            val errorStrings = localizedErrorPresentationStrings()
            val failureMessage =
                model.visitorVisibleErrorCode?.let { errorCode ->
                    val knownRes =
                        channelSettingsVisitorVisibleKnownErrorResOrNull(model.visitorVisibleErrorServerCode)
                            ?: channelSettingsVisitorVisibleKnownErrorResOrNull(errorCode)
                    val knownText = knownRes?.let { stringResource(it) }
                    channelSettingsVisitorVisibleFailureMessage(
                        errorCode = errorCode,
                        errorServerCode = model.visitorVisibleErrorServerCode,
                        errorMessage = model.visitorVisibleErrorMessage,
                        strings = errorStrings,
                        knownCopy = { knownText ?: "" },
                        fallback = stringResource(Res.string.channel_settings_visitor_visible_save_failed),
                    )
                }
            RaftListRow(
                title = title,
                modifier = Modifier.testTag("channel-settings-visitor-visible"),
                variant = RaftListRowVariant.Plain,
                divider = rowAfterFirst,
                titleMaxLines = 2,
                description = stringResource(Res.string.channel_settings_visitor_visible_description),
                wrapDescription = true,
                saveStatus =
                    if (failureMessage != null) {
                        RaftSaveStatusState.Failed(failureMessage)
                    } else {
                        RaftSaveStatusState.Idle
                    },
                trailing = {
                    RaftSwitch(
                        checked = model.visitorVisible,
                        onCheckedChange = callbacks.onSetVisitorVisible,
                        modifier = Modifier.testTag("channel-settings-visitor-visible-switch"),
                        enabled = model.writeActionsEnabled && model.actionInFlight == null,
                        label = title,
                    )
                },
            )
            if (failureMessage != null) {
                RaftTraceIdNote(model.visitorVisibleErrorTraceId, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
            }
            rowAfterFirst = true
        }
        if (imBridgeShown) {
            ChannelImBridgeRow(
                state = model.imBridge,
                canManageHint = model.permissions.canEditChannel,
                disabled = !model.writeActionsEnabled || model.actionInFlight != null,
                divider = rowAfterFirst,
                onRetry = callbacks.onRetryImBridge,
                onOpenDialog = { imBridgeDialogOpen = true },
                onOpenSettings = callbacks.onOpenImBridgeSettings,
                onOpenConnection = callbacks.onOpenImBridgeConnection,
                onRunStep = callbacks.onRunImBridgeStep,
            )
            rowAfterFirst = true
        }
        if (model.privateMemberConnect) {
            // Web OtherServersConnectRow (slock #16395/#16454): private channel's Connect your servers row.
            RaftListRow(
                title = stringResource(Res.string.channel_details_other_servers_title),
                modifier = Modifier.testTag(ChannelSettingsOtherServersTag),
                variant = RaftListRowVariant.Plain,
                divider = rowAfterFirst,
                description = stringResource(Res.string.channel_details_other_servers_not_connected),
                wrapDescription = true,
                trailing = {
                    RaftButton(
                        text = stringResource(Res.string.channel_details_other_servers_connect),
                        onClick = callbacks.onConnectServers,
                        modifier = Modifier.testTag(ChannelSettingsOtherServersConnectTag),
                        size = RaftButtonSize.Md,
                        enabled = model.writeActionsEnabled && model.actionInFlight == null,
                    )
                },
            )
        }
    }
    val createImBridgeDialogController = callbacks.onCreateImBridgeDialogController
    if (imBridgeDialogOpen && createImBridgeDialogController != null) {
        ChannelImBridgeLinkDialog(
            channelId = channel.channelId,
            channelLabel = channelSettingsHeaderName(channel.name),
            createController = createImBridgeDialogController,
            onClose = { imBridgeDialogOpen = false },
            onOpenConnection = callbacks.onOpenImBridgeConnection,
            onLinkedToast = callbacks.onImBridgeToast,
        )
    }
}

/**
 * Web ChannelSlackBridgeRow's dialog: the Slack channel, with its line, submitted by the dialog's
 * own Connect button (Save when disconnecting): connecting has a side effect, so it is a button that
 * names it, never a part of another Save (raft-design channel.md).
 */
@Composable
internal fun ChannelSlackBridgeDialog(
    channel: HomeChannelRow,
    state: ChannelSlackBridgeState,
    saving: Boolean,
    failed: Boolean,
    errorCode: String? = null,
    errorServerCode: String? = null,
    errorMessage: String? = null,
    errorTraceId: String? = null,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String?) -> Unit,
    onRefresh: (suspend () -> ChannelSlackBridgeReadOutcome)? = null,
) {
    var baseline by remember(channel.channelId) { mutableStateOf(state.pairedSlackChannelId) }
    var pick by remember(channel.channelId) { mutableStateOf(state.pairedSlackChannelId) }
    LaunchedEffect(state.pairedSlackChannelId) {
        if (baseline != state.pairedSlackChannelId) {
            if (pick == baseline) pick = state.pairedSlackChannelId
            baseline = state.pairedSlackChannelId
        }
    }
    val title = stringResource(Res.string.channel_details_slack_dialog_title, channel.name.removePrefix("#"))
    val errorStrings = localizedErrorPresentationStrings()
    RaftDesignSystemTheme {
        RaftDialog(
            onDismissRequest = onDismiss,
            title = title,
            description = stringResource(Res.string.channel_details_slack_dialog_lead),
            size = RaftDialogSize.Sm,
            dismissOnClickOutside = !saving,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !saving,
                )
                RaftButton(
                    text =
                        stringResource(
                            if (pick != null) Res.string.channel_details_slack_connect else Res.string.common_save
                        ),
                    onClick = { onSubmit(pick) },
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Lg,
                    enabled = enabled && pick != state.pairedSlackChannelId,
                    loading = saving,
                    loadingLabel = stringResource(Res.string.thread_settings_saving),
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ChannelSlackBridgeSelect(
                    state = state,
                    selected = pick,
                    enabled = enabled && !saving,
                    onSelect = { pick = it },
                    label = stringResource(Res.string.channel_details_slack_title),
                    onRefresh = onRefresh,
                )
                if (failed) {
                    RaftBanner(
                        description =
                            channelSettingsSlackDialogFailureMessage(
                                errorCode = errorCode,
                                errorServerCode = errorServerCode,
                                errorMessage = errorMessage,
                                strings = errorStrings,
                                fallback = stringResource(Res.string.channel_details_slack_failed),
                            ),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                    )
                    RaftTraceIdNote(errorTraceId)
                }
            }
        }
    }
}

/**
 * A group of the details (web SectionHeader + ListRowGroup, Forms "A setting's row"): the heading
 * with its 16dp icon, then 12 under it the card of rows.
 */
@Composable
private fun ChannelDetailsSection(
    title: String,
    icon: RaftLucideIconName,
    rows: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RaftSectionEyebrow(text = title, icon = { RaftComputersIcon(icon, size = 16.dp) })
        RaftListRowGroup(Modifier.fillMaxWidth(), content = rows)
    }
}

/**
 * Your preferences (web ChannelPreferencesSection in the details): only for the person.
 * Notifications, a channel's level and its mute as one choice, All / Only what involves me / Mute
 * (slock #12231, as in Slack), or a Mute switch where the server has no levels; Sidebar section
 * (Pinned is one of its choices), or the Pin switch without the sidebar order; Collapse long
 * messages. Each row is its title and its control; only Mute keeps a line.
 */
@Composable
private fun ChannelPreferencesSection(
    muteSupported: Boolean,
    muted: Boolean,
    pinned: Boolean,
    enabled: Boolean,
    longMessageCollapseSetting: RaftLongMessageCollapseConversationSetting,
    onToggleMute: () -> Unit,
    onTogglePin: () -> Unit,
    notificationLevelTargetInput: RaftNotificationLevelTarget? = null,
    refreshNotificationLevels: Boolean = true,
    section: ChannelSectionPlacement? = null,
    onMoveSection: (List<ChannelSectionMove>) -> Unit = {},
    onCreateSection: (name: String, emoji: String?) -> Unit = { _, _ -> },
) {
    // An older server without the unified API shows the Mute switch instead.
    val notificationLevelTarget = notificationLevelTargetInput.whenLevelsSupported()
    ChannelDetailsSection(
        title = stringResource(Res.string.channel_details_your_preferences),
        icon = RaftLucideIconName.UserRound,
    ) {
        if (notificationLevelTarget != null) {
            val title = stringResource(Res.string.notification_level_title)
            ChannelDetailsSelectRow(title = title, divider = false) { fit ->
                RaftNotificationLevelSelect(
                    target = notificationLevelTarget,
                    enabled = enabled,
                    refresh = refreshNotificationLevels,
                    label = title,
                    fit = fit,
                    onSetMuted = { next -> if (next != muted && muteSupported && enabled) onToggleMute() },
                )
            }
        } else {
            ChannelPreferenceRow(
                title = stringResource(Res.string.channel_settings_mute),
                detail = stringResource(Res.string.channel_settings_mute_detail),
                checked = muted,
                enabled = muteSupported && enabled,
                divider = false,
                onToggle = onToggleMute,
            )
        }
        if (section != null) {
            val title = stringResource(Res.string.channel_details_sidebar_section)
            ChannelDetailsSelectRow(title = title, divider = true) { fit ->
                ChannelSectionSelect(state = section, enabled = enabled, onMove = onMoveSection, onCreate = onCreateSection, label = title, fit = fit)
            }
        } else {
            ChannelPreferenceRow(
                title = stringResource(Res.string.channel_settings_pin),
                detail = stringResource(Res.string.channel_settings_pin_detail),
                checked = pinned,
                enabled = enabled,
                divider = true,
                onToggle = onTogglePin,
            )
        }
        // Display preference (web ChannelPreferencesSection): offered only on joined channels.
        if (longMessageCollapseSetting.available) {
            ChannelPreferenceRow(
                title = stringResource(Res.string.conversation_long_message_collapse),
                detail = stringResource(Res.string.channel_settings_collapse_detail),
                checked = longMessageCollapseSetting.effective,
                enabled = true,
                divider = true,
                onToggle = { longMessageCollapseSetting.onSetEnabled(!longMessageCollapseSetting.effective) },
            )
        }
    }
}

/** A setting with a switch: its title and line, the switch at the row's end, on every width. */
@Composable
private fun ChannelPreferenceRow(
    title: String,
    detail: String?,
    checked: Boolean,
    enabled: Boolean,
    divider: Boolean,
    onToggle: () -> Unit,
) {
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        onClick = onToggle,
        enabled = enabled,
        divider = divider,
        description = detail,
        wrapDescription = true,
        titleMaxLines = 2,
        trailing = {
            RaftSwitch(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled, label = title)
        },
    )
}

/** forms.md (raft-design #1204): a row this wide or wider has its select at its end. */
internal val ChannelDetailsWideRowMinWidth = 512.dp

/** A select under a narrow row's title: `max-w-sm`. */
private val ChannelDetailsUnderSelectMaxWidth = 384.dp

/**
 * Where a settings row of [rowWidth] puts its select or segmented control (Forms, "A setting's
 * row", raft-design #1204): at the row's end from 32rem of the row's own width, whatever its
 * options say; under the title in a narrower row (on a phone, and in the 400 wide details column).
 * A switch or a button stays at the end on every width.
 */
internal fun channelDetailsSelectAtRowEnd(rowWidth: Dp): Boolean = rowWidth >= ChannelDetailsWideRowMinWidth

/**
 * A setting whose control is a select (or a segmented control), laid out by its own width
 * ([channelDetailsSelectAtRowEnd]): its title (and [description]) then the control under it, at most
 * `max-w-sm` wide; or, in a row 32rem wide or wider, the control at the row's end. [control] gets
 * `fit` = at the row's end: a select there is as wide as its longest option, 11rem to 20rem
 * (raft-ui 0.95.1 `SelectTrigger fit`, [RaftSelectFitMinWidth]..[RaftSelectFitMaxWidth]), so the
 * row's end doesn't move with the chosen value.
 * Kept here, not in the design system: [RaftListRow] has no slot under its text yet.
 */
@Composable
private fun ChannelDetailsSelectRow(
    title: String,
    divider: Boolean,
    description: String? = null,
    control: @Composable (fit: Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val atEnd = channelDetailsSelectAtRowEnd(maxWidth)
        Column(Modifier.fillMaxWidth()) {
            // ListRow `plain`'s hairline, from where the text starts.
            if (divider) RaftSeparator(Modifier.padding(start = 16.dp))
            if (atEnd) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChannelDetailsRowText(title, description, Modifier.weight(1f))
                    Box(Modifier.widthIn(max = RaftSelectFitMaxWidth), contentAlignment = Alignment.CenterEnd) { control(true) }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ChannelDetailsRowText(title, description)
                    Box(Modifier.fillMaxWidth().widthIn(max = ChannelDetailsUnderSelectMaxWidth)) { control(false) }
                }
            }
        }
    }
}

/** A settings row's text as [RaftListRow] sets it: the title 16/24 semibold, its line 14/20 muted. */
@Composable
private fun ChannelDetailsRowText(title: String, description: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RaftText(
            title,
            style = RaftTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
            color = RaftTheme.colors.foreground,
        )
        if (description != null) {
            RaftText(description, style = RaftTheme.typography.callout, color = RaftTheme.colors.foregroundMuted)
        }
    }
}

/**
 * The actions at the end of the details (web EditChannelDialog `actionsSection`): a card of rows
 * with no heading (raft-ui ListRow "An action's risk"): only Delete or Disconnect, which can't be
 * undone, is red. Archive, Leave and Stop all agents are ink: they interrupt but can be undone,
 * and their confirmations' buttons are orange (web slock #15515, cindyz #triage:f2e107f7); see
 * [channelSettingsActionRisk]. Each asks first as before (web
 * `confirmDialogs`), except Unarchive and Stop all agents (its own dialog).
 */
@Composable
internal fun ChannelActionsSection(
    actions: List<ChannelSettingsActionRow>,
    enabled: Boolean,
    actionInFlight: ChannelSettingsAction?,
    callbacks: ChannelSettingsCallbacks,
) {
    val buttonEnabled = enabled && actionInFlight == null
    RaftListRowGroup(Modifier.fillMaxWidth()) {
        actions.forEachIndexed { index, row ->
            val divider = index > 0
            when (row) {
                // Drawn in Channel settings' Public or Private row.
                ChannelSettingsActionRow.MakePrivate,
                ChannelSettingsActionRow.MakePublic -> Unit
                ChannelSettingsActionRow.Archive ->
                    ChannelActionRow(
                        stringResource(Res.string.thread_settings_archive),
                        RaftLucideIconName.Archive,
                        risk = channelSettingsActionRisk(ChannelSettingsActionRow.Archive),
                        enabled = buttonEnabled,
                        divider = divider,
                    ) { callbacks.onConfirm(ChannelSettingsConfirm.Archive) }
                ChannelSettingsActionRow.Unarchive ->
                    ChannelActionRow(
                        stringResource(
                            if (actionInFlight == ChannelSettingsAction.Unarchive) {
                                Res.string.channel_settings_unarchiving
                            } else {
                                Res.string.channel_settings_unarchive
                            }
                        ),
                        RaftLucideIconName.ArchiveRestore,
                        risk = channelSettingsActionRisk(ChannelSettingsActionRow.Unarchive),
                        enabled = buttonEnabled,
                        divider = divider,
                        onClick = callbacks.onUnarchive,
                    )
                ChannelSettingsActionRow.Leave ->
                    ChannelActionRow(
                        stringResource(Res.string.channel_settings_leave),
                        RaftLucideIconName.DoorOpen,
                        risk = channelSettingsActionRisk(ChannelSettingsActionRow.Leave),
                        enabled = buttonEnabled,
                        divider = divider,
                    ) { callbacks.onConfirm(ChannelSettingsConfirm.Leave) }
                ChannelSettingsActionRow.StopAllAgents ->
                    ChannelActionRow(
                        stringResource(Res.string.channel_sos_entry),
                        RaftLucideIconName.Square,
                        risk = channelSettingsActionRisk(ChannelSettingsActionRow.StopAllAgents),
                        enabled = true,
                        divider = divider,
                        onClick = callbacks.onStopAllAgents,
                    )
                ChannelSettingsActionRow.Delete ->
                    ChannelActionRow(
                        stringResource(Res.string.thread_settings_delete),
                        RaftLucideIconName.Trash2,
                        risk = channelSettingsActionRisk(ChannelSettingsActionRow.Delete),
                        enabled = buttonEnabled,
                        divider = divider,
                    ) { callbacks.onConfirm(ChannelSettingsConfirm.Delete) }
                ChannelSettingsActionRow.Disconnect ->
                    ChannelActionRow(
                        stringResource(Res.string.joint_disconnect_channel),
                        RaftLucideIconName.Unplug,
                        risk = channelSettingsActionRisk(ChannelSettingsActionRow.Disconnect),
                        enabled = buttonEnabled,
                        divider = divider,
                    ) { callbacks.onConfirm(ChannelSettingsConfirm.Disconnect) }
            }
        }
    }
}

/**
 * An action row's risk tone (web EditChannelDialog `actionRows`, slock #15515): red only for what
 * can't be undone (Delete, Disconnect); every other row is ink.
 */
internal fun channelSettingsActionRisk(row: ChannelSettingsActionRow): RaftRiskTone? =
    when (row) {
        ChannelSettingsActionRow.Delete,
        ChannelSettingsActionRow.Disconnect -> RaftRiskTone.Danger
        else -> null
    }

/**
 * One action row: its icon and its name, both in the risk's ink. The icon is 18dp on a red row and
 * 20dp on an ink one (raft-design #1296), as the row provides it.
 */
@Composable
private fun ChannelActionRow(
    text: String,
    icon: RaftLucideIconName,
    risk: RaftRiskTone?,
    enabled: Boolean,
    divider: Boolean,
    onClick: () -> Unit,
) {
    RaftListRow(
        title = text,
        variant = RaftListRowVariant.Plain,
        onClick = onClick,
        risk = risk,
        enabled = enabled,
        divider = divider,
        leading = { RaftComputersIcon(icon, size = LocalRaftListRowIconSize.current) },
    )
}

/**
 * Web EditChannelDialog `confirmDialogs` (raft-ui ConfirmDialog): the action's title, the web
 * consequence copy, Cancel and the confirm button — orange (Warning) for what can be undone,
 * red (Danger) for Delete and Disconnect. The confirm button shows the web's busy label while
 * the request runs; the dialog closes when it ends.
 */
@Composable
internal fun ChannelSettingsConfirmDialog(
    confirm: ChannelSettingsConfirm,
    channelName: String,
    serverName: String,
    leaveVariant: LeaveChannelConfirmVariant,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    /** The host's joint copy ([channelSettingsHostCannotDisconnect]): Archive says it reaches every server. */
    hostArchiveHint: Boolean = false,
) {
    if (confirm == ChannelSettingsConfirm.Leave) {
        LeaveChannelConfirmDialog(leaveVariant, channelName, busy, onDismiss, onConfirm)
        return
    }
    val title: String
    val description: String
    val confirmLabel: String
    val loadingLabel: String
    val variant: RaftButtonVariant
    when (confirm) {
        ChannelSettingsConfirm.MakePrivate -> {
            title = stringResource(Res.string.thread_settings_make_private_title)
            description = stringResource(Res.string.channel_settings_make_private_confirm, channelName)
            confirmLabel = stringResource(Res.string.thread_settings_make_private)
            loadingLabel = stringResource(Res.string.channel_settings_updating)
            variant = RaftButtonVariant.Warning
        }
        ChannelSettingsConfirm.MakePublic -> {
            title = stringResource(Res.string.channel_settings_make_public_title)
            description = stringResource(Res.string.channel_settings_make_public_confirm, channelName)
            confirmLabel = stringResource(Res.string.channel_settings_make_public)
            loadingLabel = stringResource(Res.string.channel_settings_updating)
            variant = RaftButtonVariant.Warning
        }
        ChannelSettingsConfirm.Archive -> {
            title = stringResource(Res.string.thread_settings_archive_title)
            val archiveConfirm = stringResource(Res.string.channel_settings_archive_confirm, channelName)
            val hint = stringResource(Res.string.joint_host_archive_hint)
            // Web: the hint is a second paragraph of the confirm (cindyz).
            description = if (hostArchiveHint) "$archiveConfirm\n\n$hint" else archiveConfirm
            confirmLabel = stringResource(Res.string.thread_settings_archive_confirm)
            loadingLabel = stringResource(Res.string.channel_settings_archiving)
            variant = RaftButtonVariant.Warning
        }
        // Shown by LeaveChannelConfirmDialog above (web shares it with the sidebar menu).
        ChannelSettingsConfirm.Leave -> return
        ChannelSettingsConfirm.Delete -> {
            title = stringResource(Res.string.thread_settings_delete_title)
            description = stringResource(Res.string.channel_settings_delete_confirm, channelName, serverName)
            confirmLabel = stringResource(Res.string.thread_settings_delete)
            loadingLabel = stringResource(Res.string.channel_settings_deleting)
            variant = RaftButtonVariant.Danger
        }
        ChannelSettingsConfirm.Disconnect -> {
            title = stringResource(Res.string.joint_disconnect_title)
            description = stringResource(Res.string.joint_disconnect_confirm, channelName)
            confirmLabel = stringResource(Res.string.joint_disconnect_action)
            loadingLabel = stringResource(Res.string.joint_disconnecting)
            variant = RaftButtonVariant.Danger
        }
    }
    RaftDesignSystemTheme {
        RaftDialog(
            onDismissRequest = onDismiss,
            title = title,
            description = description,
            size = RaftDialogSize.Sm,
            dismissOnClickOutside = false,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !busy,
                )
                RaftButton(
                    text = confirmLabel,
                    onClick = onConfirm,
                    variant = variant,
                    size = RaftButtonSize.Lg,
                    loading = busy,
                    loadingLabel = loadingLabel,
                )
            },
        )
    }
}

/**
 * Web `channel.edit.disconnectedToast` after this server let go of a joint channel: "{server}
 * disconnected from #{channel}", said before the page closes. Null without a server name.
 */
internal fun channelSettingsDisconnectedToast(serverName: String?, channelName: String?): String? {
    val server = serverName?.trim()?.takeIf(String::isNotBlank) ?: return null
    val channel = channelName?.trim()?.removePrefix("#")?.takeIf(String::isNotBlank) ?: return null
    return Res.string.joint_disconnected_toast.format(server, channel).resolve()
}

/**
 * Web `jointDisconnectGuestRefusalMessage` (botiverse/slock #13220): the server refuses to
 * disconnect a joint channel that has Guests bound to this copy (`409 guests_present`), since
 * they would be stranded. Say so in this locale, with the next step (remove the guests, or archive
 * the channel), instead of the server's English. Null for any other failure.
 */
internal fun channelSettingsDisconnectGuestsPresentMessage(
    failure: ChannelSettingsEffect.Failure,
    channelName: String?,
): String? {
    val isGuestsPresent =
        failure.code.equals("guests_present", ignoreCase = true) ||
            failure.serverCode.equals("guests_present", ignoreCase = true)
    if (failure.action != ChannelSettingsAction.Disconnect || !isGuestsPresent) return null
    val channel = channelName?.trim()?.removePrefix("#")?.takeIf(String::isNotBlank) ?: return null
    return Res.string.joint_disconnect_guests_present.format("#$channel").resolve()
}

/** Channel settings failures keep the server's reason (web shows the route's `error`), via the app error pipeline. */
internal fun channelSettingsDisconnectFailureMessage(
    failure: ChannelSettingsEffect.Failure,
    strings: ErrorPresentationStrings,
    fallback: String,
): String {
    val presentation =
        ScreenError(
            code = failure.code,
            retryable = false,
            serverMessage = failure.serverMessage,
            serverCode = failure.serverCode,
            traceId = failure.traceId,
        ).errorPresentation()
    val raw = usableServerRefusalMessage(presentation.rawServerMessage)
    return when {
        presentation.rawServerMessagePriority == RawServerMessagePriority.ServerMessageFirst && raw != null -> raw
        presentation.key != ErrorPresentationKey.Generic -> strings.value(presentation.key)
        else -> fallback
    }
}

internal fun channelSettingsManagementActions(
    showMakePrivate: Boolean,
    showDelete: Boolean = true,
): List<RaftThreadSettingsAction> =
    buildList {
        if (showMakePrivate) {
            add(RaftThreadSettingsAction(id = "visibility"))
        }
        add(RaftThreadSettingsAction(id = "archive"))
        if (showDelete) {
            add(RaftThreadSettingsAction(id = "delete"))
        }
    }

/**
 * Placeholders in the page's shape while the first load runs, shown only after 1s of it
 * (raft-ui 0.22.1 #720), so a fast load doesn't flash them.
 */
@Composable
private fun ChannelSettingsLoading() {
    RaftSkeletonList(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RaftSkeleton(Modifier.width(160.dp), variant = RaftSkeletonVariant.Line)
        RaftSkeleton(Modifier.fillMaxWidth(0.8f), variant = RaftSkeletonVariant.Line)
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(ChannelSettingsStripGap)) {
            repeat(3) { RaftSkeleton(Modifier.size(ChannelSettingsStripTile), variant = RaftSkeletonVariant.Circle) }
        }
        RaftSkeleton(Modifier.fillMaxWidth().height(180.dp))
    }
}

@Composable
private fun ChannelSettingsMessage(title: String, detail: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RaftText(title, style = RaftTheme.typography.headline, color = RaftTheme.colors.foreground, textAlign = TextAlign.Center)
        RaftText(detail, style = RaftTheme.typography.callout, color = RaftTheme.colors.foregroundMuted, textAlign = TextAlign.Center)
        RaftButton(
            text = stringResource(Res.string.common_retry),
            onClick = onRetry,
            leadingIcon = { RaftComputersIcon(RaftLucideIconName.RefreshCw) },
        )
    }
}

@Composable
private fun ChannelSettingsInvalidRouteScreen(onBack: () -> Unit) {
    ChannelSettingsScaffold(refreshing = false, onBack = onBack) {
        ChannelSettingsMessage(
            title = stringResource(Res.string.channel_settings_unavailable),
            detail = stringResource(Res.string.channel_settings_invalid_route),
            onRetry = onBack
        )
    }
}
