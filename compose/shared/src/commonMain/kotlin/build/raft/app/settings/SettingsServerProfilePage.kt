package build.raft.app.settings

import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.textFieldValueAtEnd
import build.raft.app.thread.dispatch
import build.raft.app.thread.icon
import build.raft.app.userFacingErrorMessage
import build.raft.app.withRaftFontWeight
import build.raft.designsystem.components.RaftTextFieldDefaults
import build.raft.designsystem.components.RaftReadOnlyField
import build.raft.designsystem.components.RaftAvatar
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftAvatarType
import build.raft.designsystem.components.RaftAvatarInitialsText
import build.raft.app.data.RaftAvatarCacheSubject
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftDialogHeader
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftFieldLabelSize
import build.raft.designsystem.components.RaftTextField
import build.raft.app.components.RaftSlotIcon
import build.raft.designsystem.components.RaftTextFieldAddonVariant
import build.raft.designsystem.components.RaftSwitch
import build.raft.app.components.raftLookOverlaySurface
import build.raft.app.components.rememberRaftDesignSystemEditor
import build.raft.app.raftDismissKeyboardOnScroll
import build.raft.app.compat.ui.rememberRaftImeAwareContentPadding
import build.raft.designsystem.components.rememberRaftKeyboardDismiss
import build.raft.app.compat.ui.keyboardHeightChange
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.raftWindowTopSafeAreaPadding
import build.raft.app.raftUnifiedDialogEffectiveBottomInset
import build.raft.app.raftUnifiedDialogOuterClearance
import build.raft.app.data.SharedSettingsActionState
import build.raft.app.data.ServerPublicExposedChannel
import build.raft.app.data.ServerPublicVisibilityRepository
import build.raft.app.data.MemberRemovalImpactRepository
import build.raft.app.data.MemberRemovalImpactState
import build.raft.app.data.holdsLeaveConfirm
import build.raft.app.data.isMemberHasComputerRefusalCode
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowVariant
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.StringResource
import build.raft.app.data.PROFILE_AVATAR_TOO_LARGE_CODE
import build.raft.app.data.SERVER_ACTION_AVATAR_UPLOAD
import build.raft.app.data.SERVER_ACTION_CONFIRM
import build.raft.app.data.SERVER_ACTION_DELETE
import build.raft.app.data.SERVER_ACTION_LEAVE
import build.raft.app.data.SERVER_ACTION_PROFILE_SAVE
import build.raft.app.data.SharedAuthDataSource
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.serverConfirmationItemId
import build.raft.app.fill
import build.raft.app.hasUserFacingError
import build.raft.app.iconName
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.localizedUserFacingMessage
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.SettingsBillingSubscriptionSnapshot
import build.raft.app.data.SettingsServerSectionSnapshot
import build.raft.app.data.SettingsServerSnapshot
import kotlin.coroutines.cancellation.CancellationException
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftArgbHex
import build.raft.app.raftFloatingContentClickTarget
import build.raft.app.raftSpanStyleForWeight
import build.raft.app.members.rememberMemberRemovalImpact
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.members.HandedOverComputersNote
import build.raft.app.members.MemberRemovalImpactNote
import build.raft.app.members.iconName
import build.raft.app.Modal
import build.raft.app.RaftAppRadius
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftAvatarHttpImage
import build.raft.app.RaftColor
import build.raft.app.RaftDialogFooter
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftModalDismissBarrier
import build.raft.app.RaftType
import build.raft.app.RaftUnifiedDialog
import build.raft.app.ServerPublicVisibilityErrorKind
import build.raft.app.ServerPublicVisibilityIntent
import build.raft.app.ServerPublicVisibilityState
import build.raft.app.ServerPublicVisibilityStore

@Composable
internal fun rememberSettingsServerPublicAccessBinding(
    repository: ServerPublicVisibilityRepository?,
    serverId: String?,
    role: String?,
    authDataSource: SharedAuthDataSource,
    webBaseUrl: String,
    onCopyUrl: (String) -> Unit,
): SettingsServerPublicAccessBinding? {
    if (repository == null) return null
    val scope = rememberCoroutineScope()
    val store =
        remember(repository, scope, authDataSource) {
            ServerPublicVisibilityStore(
                repository = repository,
                scope = scope,
                refreshServerList = { authDataSource.loadServers() }
            )
        }
    LaunchedEffect(store, serverId, role) {
        store.dispatch(ServerPublicVisibilityIntent.Start(serverId = serverId, role = role))
    }
    val state by store.state.collectAsState()
    return SettingsServerPublicAccessBinding(
        state = state,
        webBaseUrl = webBaseUrl,
        onIntent = store::dispatch,
        onCopyUrl = onCopyUrl,
    )
}

internal data class SettingsServerPublicAccessBinding(
    val state: ServerPublicVisibilityState,
    val webBaseUrl: String,
    val onIntent: (ServerPublicVisibilityIntent) -> Unit,
    val onCopyUrl: (String) -> Unit,
)

@Composable
internal fun SharedSettingsServerContent(
    payload: RaftSharedSettingsPayload,
    profileName: String,
    onProfileNameChange: (String) -> Unit,
    serverSnapshot: SettingsServerSnapshot?,
    serverRole: String,
    actionState: build.raft.app.data.SharedSettingsActionState?,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    /** The current server's slug, what Delete Server's confirmation asks to be typed (web `server.slug`). */
    expectedServerSlug: String = "",
    showProfileCard: Boolean = true,
    /** Owner "Public access" section; null on surfaces that do not host it (Administration, fixtures). */
    publicAccess: SettingsServerPublicAccessBinding? = null,
    /**
     * Leave server's confirmation reads what leaving takes offline (slock #13547) with the viewer's
     * own id; null on surfaces without a network (fixtures), which then say nothing about Computers.
     */
    leaveImpact: SettingsServerLeaveImpactBinding? = null,
    /**
     * Billing summary read when Delete Server's confirmation opens (web `DeleteServerConfirmDialog`
     * `ensureBilling` -> `GET /billing/subscription`, slock #19201); null on surfaces without a
     * network (fixtures), which then omit the paid-plan line.
     */
    deleteBilling: SettingsServerDeleteBillingBinding? = null,
    /** Archived channels and agents (web ArchivedChannelsSection / ArchivedAgentsSection); null on surfaces without a network. */
    archive: SettingsServerArchiveUi? = null,
    /** Orphaned joint channels (web OrphanedJointChannelsSection); null on surfaces without a network. */
    orphanedJointChannels: SettingsOrphanedJointChannelsUi? = null,
    onAction: (String, String?) -> Unit
) {
    val visualFullHeight = settingsVisualFullHeightEnabled()
    val archivedChannelsExpanded =
        rememberSettingsCollapsibleSectionExpanded(
            visible = archive != null && archive.channelsVisible,
            sectionKey = SettingsArchivedChannelsToggleTag,
            scopeKey = archive?.state?.serverId,
            itemCount = archive?.state?.channels?.size ?: 0,
            forceExpanded = visualFullHeight,
        )
    val orphanedJointChannelsExpanded =
        rememberSettingsCollapsibleSectionExpanded(
            visible = orphanedJointChannels != null && orphanedJointChannels.visible,
            sectionKey = SettingsOrphanedJointChannelsToggleTag,
            scopeKey = orphanedJointChannels?.state?.serverId,
            itemCount = orphanedJointChannels?.state?.orphaned?.size ?: 0,
            forceExpanded = visualFullHeight,
        )
    val archivedAgentsExpanded =
        rememberSettingsCollapsibleSectionExpanded(
            visible = archive != null && archive.agentsVisible,
            sectionKey = SettingsArchivedAgentsToggleTag,
            scopeKey = archive?.state?.serverId,
            itemCount = archive?.state?.agents?.size ?: 0,
            forceExpanded = visualFullHeight,
        )
    // Web: each section is `mb-6`, 24dp apart. Section spacing is emitted explicitly between
    // sections (instead of `Arrangement.spacedBy(24.dp)`) so virtualized list rows inside
    // collapsible archive / orphaned sections stay flush inside their grouped card.
    LazyColumn(
        state = rememberSettingsSearchListState(),
        modifier =
            Modifier
                .fillMaxSize()
                .background(RaftColor.Canvas)
                .raftSafeAreaHorizontalPadding()
                .raftDismissKeyboardOnScroll()
                .padding(horizontal = 16.dp)
                .testTag(SETTINGS_SERVER_PROFILE_LIST_TAG),
        contentPadding = rememberRaftImeAwareContentPadding(top = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.Top
    ) {
        var hasPreviousSection = false
        fun sectionGap(key: String) {
            if (hasPreviousSection) {
                item(key = "server-section-gap-$key", contentType = SettingsLazySectionSpacerContentType) {
                    Spacer(Modifier.height(24.dp))
                }
            }
            hasPreviousSection = true
        }
        if (showProfileCard) {
            sectionGap("profile")
            item(key = "server-profile-form-card") {
                SettingsServerProfileFormCard(
                    profile = serverSnapshot?.profile,
                    draftName = profileName,
                    fallbackName = payload.heroLabel,
                    fallbackSlug = expectedServerSlug,
                    role = serverRole,
                    actionState = actionState,
                    onNameChange = onProfileNameChange,
                    onUploadAvatar = { onAction(SERVER_ACTION_AVATAR_UPLOAD, null) },
                    onSubmit = { onAction(SERVER_ACTION_PROFILE_SAVE, profileName.trim()) }
                )
            }
        }
        // Web ServerTabContent order: Profile, then Public access.
        if (publicAccess != null && publicAccess.state.sectionVisible) {
            sectionGap("public-access")
            item(key = "server-public-access") {
                Box(Modifier.fillMaxWidth().settingsSearchAnchor("public-access", SettingsSearchSectionShape)) {
                    SettingsServerPublicAccessCard(
                        state = publicAccess.state,
                        webBaseUrl = publicAccess.webBaseUrl,
                        onIntent = publicAccess.onIntent,
                        onCopyUrl = publicAccess.onCopyUrl
                    )
                }
            }
        }
        // Web ServerTabContent: Archived channels, Orphaned joint channels, then Archived agents, before the Danger zone.
        if (archive != null && archive.channelsVisible && archivedChannelsExpanded != null) {
            sectionGap(SettingsArchivedChannelsSectionTag)
            settingsArchivedChannelsItems(
                ui = archive,
                expanded = archivedChannelsExpanded.value,
                onToggleExpanded = { archivedChannelsExpanded.value = !archivedChannelsExpanded.value },
            )
        }
        if (orphanedJointChannels != null && orphanedJointChannels.visible && orphanedJointChannelsExpanded != null) {
            sectionGap(SettingsOrphanedJointChannelsSectionTag)
            settingsOrphanedJointChannelsItems(
                ui = orphanedJointChannels,
                expanded = orphanedJointChannelsExpanded.value,
                onToggleExpanded = { orphanedJointChannelsExpanded.value = !orphanedJointChannelsExpanded.value },
            )
        }
        if (archive != null && archive.agentsVisible && archivedAgentsExpanded != null) {
            sectionGap(SettingsArchivedAgentsSectionTag)
            settingsArchivedAgentsItems(
                ui = archive,
                expanded = archivedAgentsExpanded.value,
                onToggleExpanded = { archivedAgentsExpanded.value = !archivedAgentsExpanded.value },
            )
        }
        payload.sections.forEach { section ->
            when (section.title) {
                "Profile", "Danger Zone" -> Unit
                else -> {
                    sectionGap("payload-${section.title}")
                    item(key = "server-payload-section-${section.title}") {
                        SharedSettingsSectionCard(section, onAction = onAction)
                    }
                }
            }
        }
        sectionGap("danger-zone")
        item(key = "server-danger-zone") {
            SettingsServerDangerZoneCard(
                serverName = serverSnapshot?.profile?.name ?: payload.heroLabel,
                // The loaded profile's slug, else the session's: the confirmation needs one to match.
                expectedServerSlug = serverSnapshot?.profile?.slug?.trim()?.takeIf { it.isNotEmpty() } ?: expectedServerSlug.trim(),
                role = serverRole,
                dangerSection = serverSnapshot?.sections?.firstOrNull { it.key == "danger" },
                actionState = actionState,
                onLeave = { onAction(SERVER_ACTION_LEAVE, null) },
                onDelete = { typedSlug -> onAction(SERVER_ACTION_DELETE, typedSlug.trim()) },
                leaveImpact = leaveImpact,
                deleteBilling = deleteBilling,
            )
        }
        sectionGap("bottom-padding")
        item(key = "server-bottom-padding") { Spacer(Modifier.height(bottomContentPadding)) }
        if (visualFullHeight) {
            sectionGap("visual-full-height")
            item(key = "server-visual-full-height-sentinel") { SettingsVisualFullHeightSentinel() }
        }
    }
    if (orphanedJointChannels != null && orphanedJointChannels.visible) {
        SettingsOrphanedJointChannelsConfirmDialog(orphanedJointChannels)
    }
}

internal const val SETTINGS_SERVER_PROFILE_LIST_TAG = "server-profile-list"
internal const val SETTINGS_SERVER_PROFILE_AVATAR_UPLOAD_TAG = "server-profile-avatar-upload"
internal const val SETTINGS_SERVER_PROFILE_AVATAR_ERROR_TAG = "server-profile-avatar-error"

@Composable
private fun SettingsServerProfileFormCard(
    profile: build.raft.app.data.SettingsServerProfileSnapshot?,
    draftName: String,
    fallbackName: String,
    fallbackSlug: String,
    role: String,
    actionState: build.raft.app.data.SharedSettingsActionState?,
    onNameChange: (String) -> Unit,
    onUploadAvatar: () -> Unit,
    onSubmit: () -> Unit
) {
    val currentName = profile?.name ?: fallbackName
    val currentSlug = profile?.slug?.takeIf { it.isNotBlank() } ?: fallbackSlug
    val canSave = profile?.canSave == true
    val busy = actionState?.action == SERVER_ACTION_PROFILE_SAVE && actionState.inProgress
    val avatarBusy = actionState?.action == SERVER_ACTION_AVATAR_UPLOAD && actionState.inProgress
    val avatarError =
        if (
            actionState?.action == SERVER_ACTION_AVATAR_UPLOAD &&
            !actionState.inProgress &&
            actionState.emptyReason == null &&
            actionState.hasUserFacingError()
        ) {
            val isTooLarge =
                actionState.errorCode == PROFILE_AVATAR_TOO_LARGE_CODE ||
                    actionState.screenError?.serverCode == PROFILE_AVATAR_TOO_LARGE_CODE
            when {
                isTooLarge -> stringResource(Res.string.member_avatar_too_large)
                else ->
                    actionState.screenError?.serverMessage?.trim()?.takeIf { it.isNotEmpty() }
                        ?: actionState.permissionBlocker?.serverMessage?.trim()?.takeIf { it.isNotEmpty() }
                        ?: stringResource(Res.string.settings_server_avatar_upload_failed)
            }
        } else {
            null
        }
    val trimmedName = draftName.trim()
    val dirty = trimmedName.isNotBlank() && trimmedName != currentName
    val enabled = canSave && dirty && !busy
    val status = actionState.serverLocalizedStatusFor(SERVER_ACTION_PROFILE_SAVE, if (canSave) stringResource(Res.string.settings_server_action_save_profile) else stringResource(Res.string.settings_server_state_read_only))
    // Web ProfileSection: the "Profile" header over SettingsProfileCard (the server's tile, its
    // name and "/slug"), then Name, the read-only "/" slug and Save Profile.
    SettingsFormSection(iconName = RaftLucideIconName.Building2, title = stringResource(Res.string.settings_profile_title)) {
        SettingsProfileIdentityCard(
            title = currentName,
            subtitle = currentSlug.takeIf { it.isNotBlank() }?.let { "/$it" }.orEmpty(),
            avatar = {
                SettingsServerProfileAvatar(
                    name = currentName,
                    serverId = profile?.serverId,
                    avatarUrl = profile?.avatarUrl,
                    canEdit = canSave,
                    busy = avatarBusy,
                    onUploadAvatar = onUploadAvatar,
                )
            }
        ) {
            avatarError?.let { message ->
                RaftText(
                    text = message,
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.dangerStrong,
                    modifier = Modifier.testTag(SETTINGS_SERVER_PROFILE_AVATAR_ERROR_TAG),
                )
            }
            RaftField(
                label = stringResource(Res.string.settings_server_label_name),
                modifier = Modifier.fillMaxWidth().settingsSearchAnchor("server-name"),
                labelSize = RaftFieldLabelSize.Sm,
                enabled = canSave && !busy
            ) {
                val dismissKeyboard = rememberRaftKeyboardDismiss()
                val nameEditor =
                    rememberRaftDesignSystemEditor(
                        keyboardOptions = RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions.copy(imeAction = ImeAction.Done),
                        keyboardActions =
                            KeyboardActions(
                                onDone = {
                                    dismissKeyboard()
                                    if (enabled) onSubmit()
                                }
                            ),
                        keyboardHeightChange = {},
                        focusRequester = remember { FocusRequester() },
                        autoFocus = false,
                        onFocus = {},
                        onBlur = {},
                    )
                RaftTextField(
                    value = if (canSave) draftName else currentName,
                    modifier = Modifier.fillMaxWidth().then(nameEditor.modifier),
                    keyboardOptions = nameEditor.keyboardOptions,
                    keyboardActions = nameEditor.keyboardActions,
                    onValueChange = onNameChange,
                    placeholder = currentName.ifBlank { stringResource(Res.string.settings_server_placeholder_name) }
                )
            }
            RaftField(
                label = stringResource(Res.string.settings_server_label_slug),
                modifier = Modifier.fillMaxWidth(),
                labelSize = RaftFieldLabelSize.Sm
            ) {
                SettingsReadOnlyPrefixedField(
                    prefix = "/",
                    text = currentSlug.ifBlank { stringResource(Res.string.settings_server_state_not_provided) },
                    copyText = currentSlug.takeIf { it.isNotBlank() }
                )
            }
            if (actionState?.action == SERVER_ACTION_PROFILE_SAVE && actionState.errorCode != null) {
                SettingsFormErrorText(actionState)
            }
            if (canSave) {
                // Web: `<Button variant="accent" size="md">`, no icon.
                RaftButton(
                    text = status,
                    onClick = onSubmit,
                    enabled = enabled,
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Md
                )
            }
        }
    }
}

/**
 * Web `AvatarSlot context="profile-tile" type="server"`: raft-ui's lg (51dp) server avatar, the
 * uploaded image or the name's initial in `brand` on `sticker-ink`. Owners and admins can tap to
 * upload a new image (web `ProfileSection` `AvatarEditVeil`).
 */
@Composable
private fun SettingsServerProfileAvatar(
    name: String,
    serverId: String?,
    avatarUrl: String?,
    canEdit: Boolean = false,
    busy: Boolean = false,
    onUploadAvatar: () -> Unit = {},
) {
    val initial = name.trim().take(1).uppercase().ifBlank { "S" }
    val source = avatarUrl?.takeIf { it.isNotBlank() }
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val avatar = @Composable {
        RaftAvatar(
            type = RaftAvatarType.Server,
            size = RaftAvatarSize.Lg,
            initials = initial,
            image =
                source?.let { url ->
                    @Composable {
                        RaftAvatarHttpImage(
                            source = url,
                            modifier = Modifier.fillMaxSize(),
                            cacheSubject = cleanServerId?.let { id -> RaftAvatarCacheSubject.Server(id) },
                            cacheServerId = cleanServerId,
                            serverDiagnosticsId = cleanServerId,
                            fallback = { SettingsServerProfileAvatarInitial(initial) },
                            placeholder = {}
                        )
                    }
                }
        )
    }
    if (!canEdit) {
        avatar()
        return
    }
    val actionLabel = stringResource(Res.string.member_action_choose_avatar)
    val uploadingLabel = stringResource(Res.string.settings_common_uploading_avatar)
    Box(
        modifier =
            Modifier
                // raft-ui Avatar lg (web AvatarSlot "profile-tile"): 51dp.
                .size(51.dp)
                .testTag(SETTINGS_SERVER_PROFILE_AVATAR_UPLOAD_TAG)
                .semantics { contentDescription = if (busy) uploadingLabel else actionLabel }
                // raw-click: an avatar face; the busy veil draws over it, where raftClickable's
                // overlay would sit behind the opaque avatar.
                .clickable(
                    enabled = !busy,
                    onClickLabel = actionLabel,
                    role = Role.Button,
                    onClick = onUploadAvatar,
                ),
        contentAlignment = Alignment.Center,
    ) {
        avatar()
        if (busy) {
            Box(
                modifier =
                    Modifier
                        .size(30.dp)
                        .background(RaftTheme.colors.layerCard, RaftTheme.shapes.control)
                        .border(RaftStroke.Hairline, RaftTheme.colors.lineHairline, RaftTheme.shapes.control),
                contentAlignment = Alignment.Center,
            ) {
                RaftSpinner(size = RaftSpinnerSize.Md)
            }
        }
    }
}

/** A failed image's face: the initial on the avatar's own face, never a second sticker inside it. */
@Composable
private fun SettingsServerProfileAvatarInitial(initial: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        RaftAvatarInitialsText(initial, RaftAvatarType.Server, RaftAvatarSize.Lg)
    }
}

@Composable
private fun SettingsServerDangerZoneCard(
    serverName: String,
    expectedServerSlug: String,
    role: String,
    dangerSection: SettingsServerSectionSnapshot?,
    actionState: build.raft.app.data.SharedSettingsActionState?,
    onLeave: () -> Unit,
    /** Delete Server confirmed with the slug typed in its dialog. */
    onDelete: (String) -> Unit,
    leaveImpact: SettingsServerLeaveImpactBinding? = null,
    deleteBilling: SettingsServerDeleteBillingBinding? = null,
) {
    val normalizedRole = role.lowercase()
    val canLeave = normalizedRole == "admin" || normalizedRole == "member"
    val canDelete = normalizedRole == "owner" || dangerSection?.state?.name == "Available"
    val deleteServerKey = deleteBilling?.serverId?.trim().orEmpty()
    var showDeleteModal by remember(deleteServerKey) { mutableStateOf(false) }
    var showLeaveModal by remember { mutableStateOf(false) }
    var leaveImpactRevision by remember { mutableStateOf(0) }
    var leaveAttemptPending by remember { mutableStateOf(false) }
    var leaveErrorVisible by remember { mutableStateOf(false) }
    var leaveSubmittedActionState by remember { mutableStateOf<SharedSettingsActionState?>(null) }
    var modalConfirmationSlug by remember(deleteServerKey) { mutableStateOf("") }
    val currentDeleteBilling by rememberUpdatedState(deleteBilling)
    var deleteBillingSummary by remember(deleteServerKey) {
        mutableStateOf<SettingsBillingSubscriptionSnapshot?>(null)
    }
    if (!canLeave && !canDelete) {
        return
    }
    val leaveConfirmed = actionState.isServerConfirmation(SERVER_ACTION_LEAVE)
    val deleteBusy = actionState?.action == SERVER_ACTION_DELETE && actionState.inProgress
    val leaveBusy = actionState?.action == SERVER_ACTION_LEAVE && actionState.inProgress
    val deleteEnabled =
        settingsServerDeleteEnabled(
            canDelete = canDelete,
            deleteBusy = deleteBusy,
            expectedServerSlug = expectedServerSlug,
            typedSlug = modalConfirmationSlug,
        )
    // Web DangerZoneSection: Leave Server and Delete Server are DangerActionRow inset groups, 12dp apart.
    SettingsFormSection(iconName = RaftLucideIconName.TriangleAlert, title = stringResource(Res.string.settings_section_danger_zone_title)) {
        if (canLeave) {
            SettingsDangerActionCard(
                title = stringResource(Res.string.settings_server_action_leave),
                detail = stringResource(Res.string.settings_server_leave_detail),
                buttonLabel = actionState.serverLocalizedStatusFor(SERVER_ACTION_LEAVE, stringResource(Res.string.settings_server_action_leave)),
                buttonIcon = RaftLucideIconName.DoorOpen,
                buttonVariant = RaftButtonVariant.Warning,
                enabled = !leaveBusy,
                modifier = Modifier.settingsSearchAnchor("leave-server", SettingsSearchCardShape),
                footnoteNote = if (leaveConfirmed) stringResource(Res.string.settings_server_leave_confirm) else null,
                // Web DangerZoneSection: Leave server asks first (LeaveServerConfirmDialog).
                onClick = {
                    leaveImpactRevision = 0
                    leaveAttemptPending = false
                    leaveErrorVisible = false
                    leaveSubmittedActionState = actionState
                    showLeaveModal = true
                }
            )
        }
        if (canDelete) {
            SettingsDangerActionCard(
                title = stringResource(Res.string.settings_server_action_delete),
                detail = stringResource(Res.string.settings_server_delete_detail),
                buttonLabel = stringResource(Res.string.settings_server_action_delete),
                buttonIcon = RaftLucideIconName.Trash2,
                buttonVariant = RaftButtonVariant.Danger,
                enabled = !deleteBusy,
                buttonTestTag = SETTINGS_SERVER_DELETE_OPEN_TAG,
                onClick = { showDeleteModal = true }
            )
        }
    }
    if (showLeaveModal) {
        LaunchedEffect(actionState, leaveAttemptPending) {
            if (
                leaveAttemptPending &&
                actionState !== leaveSubmittedActionState &&
                actionState?.action == SERVER_ACTION_LEAVE &&
                !actionState.inProgress
            ) {
                leaveAttemptPending = false
                if (actionState.screenError?.serverCode.isMemberHasComputerRefusalCode()) {
                    leaveImpactRevision += 1
                }
            }
        }
        SettingsServerLeaveConfirmationDialog(
            serverName = serverName,
            impact =
                rememberMemberRemovalImpact(
                    repository = leaveImpact?.repository,
                    serverId = leaveImpact?.serverId,
                    // A Guest attaches no Computers (and the route refuses one asking): nothing is read.
                    memberId = if (leaveImpact == null || normalizedRole == "guest") null else leaveImpact.currentUserId.orEmpty(),
                    revision = leaveImpactRevision,
                ),
            leaveBusy = leaveBusy,
            errorMessage =
                actionState
                    ?.takeIf {
                        leaveErrorVisible &&
                            it !== leaveSubmittedActionState &&
                            it.action == SERVER_ACTION_LEAVE &&
                            !it.inProgress
                    }
                    ?.userFacingErrorMessage(localizedErrorPresentationStrings()),
            onDeleteComputer =
                leaveImpact?.onOpenComputer?.let { openComputer ->
                    { machineId ->
                        if (!leaveBusy) {
                            showLeaveModal = false
                            openComputer(machineId)
                        }
                    }
                },
            onDismiss = { if (!leaveBusy) showLeaveModal = false },
            onLeave = {
                leaveSubmittedActionState = actionState
                leaveAttemptPending = true
                leaveErrorVisible = true
                onLeave()
            }
        )
    }
    if (showDeleteModal && canDelete) {
        LaunchedEffect(deleteServerKey) {
            val binding = currentDeleteBilling ?: return@LaunchedEffect
            if (deleteServerKey.isEmpty()) return@LaunchedEffect
            val loaded =
                try {
                    binding.loadSummary(deleteServerKey)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    null
                }
            if (loaded != null) {
                deleteBillingSummary = loaded
            }
        }
        SettingsServerDeleteConfirmationDialog(
            serverName = serverName,
            expectedServerSlug = expectedServerSlug,
            confirmationSlug = modalConfirmationSlug,
            deleteBusy = deleteBusy,
            deleteEnabled = deleteEnabled,
            paidLoss = settingsServerDeletePaidLoss(deleteBillingSummary),
            refundEnabled = deleteBilling?.refundEnabled == true,
            errorMessage =
                actionState
                    ?.takeIf { it.action == SERVER_ACTION_DELETE && !it.inProgress }
                    ?.userFacingErrorMessage(localizedErrorPresentationStrings()),
            onDismiss = {
                if (!deleteBusy) {
                    showDeleteModal = false
                    modalConfirmationSlug = ""
                }
            },
            onConfirmationSlugChange = { modalConfirmationSlug = it },
            onCancel = {
                if (!deleteBusy) {
                    showDeleteModal = false
                    modalConfirmationSlug = ""
                }
            },
            // As Leave: the dialog stays up while deleting ("Deleting…") and shows a failure in
            // place; once deleted the host reloads the server list and closes the page.
            onDelete = { onDelete(modalConfirmationSlug) }
        )
    }
}

/**
 * Web DeleteServerConfirmDialog `confirmDisabled={confirmSlug !== server.slug}`: Delete enables only
 * for someone who may delete, not while a delete is running, once the typed slug is the server's.
 * Without a known slug nothing can match, so it stays off.
 */
internal fun settingsServerDeleteEnabled(
    canDelete: Boolean,
    deleteBusy: Boolean,
    expectedServerSlug: String,
    typedSlug: String,
): Boolean {
    val expected = expectedServerSlug.trim()
    return canDelete && !deleteBusy && expected.isNotEmpty() && typedSlug.trim() == expected
}

/**
 * Whether Leave Server or Delete Server has just succeeded: the action settled with no error. Both
 * end the same way (web serverStore `leaveServer` / `deleteServer`: membership removed, another
 * server selected), so the page reloads the server list and closes for either.
 */
internal fun settingsServerLeftOrDeleted(actionState: SharedSettingsActionState?): Boolean =
    actionState != null &&
        (actionState.action == SERVER_ACTION_LEAVE || actionState.action == SERVER_ACTION_DELETE) &&
        !actionState.inProgress &&
        !actionState.hasUserFacingError()

/** What Leave server's confirmation needs to read the Computers blocking or affected by leaving. */
internal data class SettingsServerLeaveImpactBinding(
    val repository: MemberRemovalImpactRepository,
    val serverId: String?,
    val currentUserId: String?,
    /** Opens a blocking Computer's detail page so the member can delete it before leaving. */
    val onOpenComputer: ((machineId: String) -> Unit)? = null,
)

/** What Delete Server's confirmation needs to check whether deleting ends a paid Pro plan (slock #19201). */
internal data class SettingsServerDeleteBillingBinding(
    val serverId: String?,
    /** Server flag `server_delete_refund`: the card's unused whole days are refunded (web `refundOn`). */
    val refundEnabled: Boolean = false,
    val loadSummary: suspend (serverId: String) -> SettingsBillingSubscriptionSnapshot?,
)

/**
 * Paid Pro plan ended by deleting this server (web `DeleteServerConfirmDialog.tsx`
 * `paidPlanEndedByDelete`, slock #19201 / #proj-commercial:#44).
 */
internal enum class SettingsServerDeletePaidLoss {
    /** Active card subscription (including cancelling at period end or AppSumo + Stripe). */
    Subscription,
    /** Prepaid Pro time not yet in grace days. */
    Prepaid,
}

/**
 * What paid Pro deleting the server ends: an active card subscription, whatever the plan's source
 * (cancelling at period end included; an AppSumo server with a Stripe subscription too), or
 * prepaid time not yet used up (grace days are not paid time). Returns null for Free, AppSumo
 * alone, an internal/founder plan, a past-due or ended subscription, prepaid grace days, or
 * billing not read yet.
 */
internal fun settingsServerDeletePaidLoss(
    billing: SettingsBillingSubscriptionSnapshot?,
): SettingsServerDeletePaidLoss? =
    when {
        billing?.status == "active" -> SettingsServerDeletePaidLoss.Subscription
        billing?.prepaid?.inGrace == false -> SettingsServerDeletePaidLoss.Prepaid
        else -> null
    }

internal const val SETTINGS_SERVER_LEAVE_DIALOG_TAG = "server-leave-dialog"
internal const val SETTINGS_SERVER_LEAVE_CONFIRM_TAG = "server-leave-confirm-button"
internal const val SETTINGS_SERVER_DELETE_OPEN_TAG = "server-delete-open-button"
internal const val SETTINGS_SERVER_DELETE_PAID_HINT_TAG = "server-delete-paid-hint"

/**
 * Web `LeaveServerConfirmDialog` (DangerZoneSection, slock #13547, #16386, #16435): "Leave server",
 * what leaving loses, then any blocking Computers (with "Delete computer" and Leave disabled), or
 * legacy machines going offline, plus any handed-over Computers sign-in reminder. The confirm waits
 * for the read (10 s timeout), stays disabled while blocking Computers exist, and stays available
 * when the read fails (server still refuses 409 `member_has_computer`, which re-reads the list).
 */
@Composable
internal fun SettingsServerLeaveConfirmationDialog(
    serverName: String,
    impact: MemberRemovalImpactState,
    leaveBusy: Boolean,
    errorMessage: String?,
    onDeleteComputer: ((machineId: String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onLeave: () -> Unit
) {
    val leaveDisabled = impact.holdsLeaveConfirm
    RaftDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_server_leave_dialog_title),
        modifier = Modifier.testTag(SETTINGS_SERVER_LEAVE_DIALOG_TAG),
        description = stringResource(Res.string.settings_server_leave_dialog_message, serverName),
        dismissOnClickOutside = !leaveBusy,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !leaveBusy
            )
            RaftButton(
                text = stringResource(Res.string.settings_server_leave_dialog_confirm),
                onClick = { if (!leaveBusy && !leaveDisabled) onLeave() },
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                enabled = !leaveDisabled,
                loading = leaveBusy,
                loadingLabel = stringResource(Res.string.settings_server_leave_dialog_leaving),
                modifier = Modifier.testTag(SETTINGS_SERVER_LEAVE_CONFIRM_TAG)
            )
        }
    ) {
        if (impact != MemberRemovalImpactState.None || errorMessage != null) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MemberRemovalImpactNote(
                    state = impact,
                    banner = true,
                    onDeleteComputer = onDeleteComputer,
                )
                HandedOverComputersNote(state = impact)
                errorMessage?.let { message ->
                    RaftBanner(description = message, status = RaftBannerStatus.Destructive)
                }
            }
        }
    }
}

/**
 * Web `DangerActionRow` (DangerZoneSection): a plain settings row (`body` semibold title,
 * `callout` muted description) in its own inset [RaftListRowGroup], with the action button at the
 * row's end on wide layouts and wrapped below on phones (< [SettingsAppearanceInlineControlBreakpoint]).
 */
@Composable
private fun SettingsDangerActionCard(
    title: String,
    detail: String,
    buttonLabel: String,
    buttonIcon: RaftLucideIconName,
    buttonVariant: RaftButtonVariant = RaftButtonVariant.Danger,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    buttonTestTag: String? = null,
    footnoteNote: String? = null,
    onClick: () -> Unit
) {
    RaftListRowGroup(modifier = modifier.fillMaxWidth()) {
        RaftListRow(
            title = title,
            variant = RaftListRowVariant.Plain,
            description = detail,
            wrapDescription = true,
            wrapTrailingBelowWidth = SettingsAppearanceInlineControlBreakpoint,
            trailing = {
                RaftButton(
                    text = buttonLabel,
                    onClick = onClick,
                    modifier = if (buttonTestTag != null) Modifier.testTag(buttonTestTag) else Modifier,
                    enabled = enabled,
                    variant = buttonVariant,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftSlotIcon(buttonIcon) }
                )
            }
        )
        if (!footnoteNote.isNullOrBlank()) {
            RaftText(
                text = footnoteNote,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                style = RaftTheme.typography.caption,
                color = RaftTheme.colors.foregroundMuted,
            )
        }
    }
}

@Composable
internal fun SettingsServerDeleteConfirmationDialog(
    serverName: String,
    expectedServerSlug: String,
    confirmationSlug: String,
    deleteBusy: Boolean,
    deleteEnabled: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirmationSlugChange: (String) -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    paidLoss: SettingsServerDeletePaidLoss? = null,
    /** `server_delete_refund` is on for the server; only the card subscription line changes. */
    refundEnabled: Boolean = false,
) {
    val resolvedName = serverName.ifBlank { stringResource(Res.string.settings_server_this_server) }
    val resolvedSlug = expectedServerSlug.ifBlank { "server-slug" }
    val topInset = raftWindowTopSafeAreaPadding()
    val bottomSafeArea = raftBottomSafeAreaPadding()
    Modal(onWillDismiss = { if (!deleteBusy) onDismiss() }) {
        var keyboardHeightDp by remember { mutableStateOf(0f) }
        val effectiveBottom =
            raftUnifiedDialogEffectiveBottomInset(
                hostBottomInset = bottomSafeArea,
                keyboardHeightDp = keyboardHeightDp,
                keyboardAvoidanceEnabled = true,
            )
        val outerClearance =
            raftUnifiedDialogOuterClearance(
                outerPadding = 18.dp,
                topInset = topInset,
                bottomInset = effectiveBottom,
            )
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .keyboardHeightChange { keyboardHeightDp = it.height.coerceAtLeast(0f) },
            contentAlignment = Alignment.Center
        ) {
            RaftModalDismissBarrier(
                overlayAlpha = 0.58f,
                onDismiss = onDismiss,
                // Destructive confirm (web ConfirmDialog): no scrim dismiss; Back, × and Cancel close it.
                dismissEnabled = false
            )
            Box(
                modifier =
                    Modifier
                        .padding(
                            start = outerClearance.start,
                            top = outerClearance.top,
                            end = outerClearance.end,
                            bottom = outerClearance.bottom,
                        )
                        .widthIn(max = 384.dp)
                        .raftFloatingContentClickTarget()
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .raftLookOverlaySurface(RaftAppRadius.Dialog)
                            .verticalScroll(rememberScrollState()),
                ) {
                    // web ConfirmDialog: DialogHeader (`px-5 pt-5`, the 17/22 title, the ghost × pulled
                    // into the corner so it doesn't make the row taller), then the body 6dp under it.
                    RaftDialogHeader(
                        title = stringResource(Res.string.settings_server_action_delete),
                        onClose = onDismiss,
                        closeLabel = stringResource(Res.string.common_close),
                        closeEnabled = !deleteBusy,
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // web DeleteServerConfirmDialog: the paid-plan line (if any) and confirmation
                        // sit inside the destructive message, under the warning (`stack-y-4`, `mb-2`).
                        SettingsServerDeleteWarningBanner(serverName = resolvedName) {
                            paidLoss?.let { loss ->
                                RaftText(
                                    text =
                                        stringResource(
                                            when (loss) {
                                                SettingsServerDeletePaidLoss.Subscription ->
                                                    if (refundEnabled) {
                                                        Res.string.settings_server_delete_paid_subscription_refund_hint
                                                    } else {
                                                        Res.string.settings_server_delete_paid_subscription_hint
                                                    }
                                                SettingsServerDeletePaidLoss.Prepaid -> Res.string.settings_server_delete_paid_prepaid_hint
                                            }
                                        ),
                                    modifier = Modifier.padding(bottom = 16.dp).testTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG),
                                    style = RaftTheme.typography.callout,
                                    color = RaftTheme.colors.foreground,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    stringResource(Res.string.settings_server_delete_type_prefix) + " ",
                                    // Web DeleteServerConfirmDialog: text-footnote font-semibold (13/18 600),
                                    // the slug in <code> font-mono text-mono-code (13/20).
                                    style = RaftType.Footnote.withRaftFontWeight(FontWeight.SemiBold).copy(color = RaftColor.TextBlack),
                                    color = RaftColor.TextBlack
                                )
                                Text(
                                    resolvedSlug,
                                    // The slug to type: a long press copies it (not the "server-slug" stand-in).
                                    // `<code class="rounded-sticker bg-fill-muted px-1">`.
                                    modifier =
                                        Modifier
                                            .raftCopyable(expectedServerSlug)
                                            .background(RaftColor.FillMuted, RoundedCornerShape(RaftAppRadius.Sticker))
                                            .padding(horizontal = 4.dp),
                                    style = RaftTheme.typography.monoCode.copy(color = RaftColor.TextBlack),
                                    color = RaftColor.TextBlack,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    stringResource(Res.string.settings_server_delete_confirm_suffix),
                                    style = RaftType.Footnote.withRaftFontWeight(FontWeight.SemiBold).copy(color = RaftColor.TextBlack),
                                    color = RaftColor.TextBlack
                                )
                            }
                            SettingsServerSlugInput(
                                value = confirmationSlug,
                                placeholder = resolvedSlug,
                                enabled = !deleteBusy,
                                onValueChange = onConfirmationSlugChange,
                                onDone = {
                                    focusManager.clearFocus(force = true)
                                    keyboardController?.hide()
                                    if (deleteEnabled) onDelete()
                                },
                            )
                        }
                        errorMessage?.takeIf { it.isNotBlank() }?.let {
                            SettingsServerDeleteWarningBanner(serverName = null, text = it)
                        }
                    }
                    // web ConfirmDialog footer: `px-5 pb-5`, `lg` (44dp) buttons like every app dialog.
                    RaftDialogFooter(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
                        RaftButton(
                            text = stringResource(Res.string.common_cancel),
                            onClick = onCancel,
                            enabled = !deleteBusy,
                            modifier = Modifier.widthIn(min = 72.dp),
                            variant = RaftButtonVariant.Ghost,
                            size = RaftButtonSize.Lg
                        )
                        RaftButton(
                            text = if (deleteBusy) stringResource(Res.string.settings_server_action_deleting) else stringResource(Res.string.settings_server_action_delete),
                            onClick = onDelete,
                            enabled = deleteEnabled,
                            modifier = Modifier.widthIn(min = 112.dp),
                            variant = RaftButtonVariant.Danger,
                            size = RaftButtonSize.Lg
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsServerDeleteWarningBanner(
    serverName: String?,
    text: String? = null,
    content: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = null
) {
    val fallbackName = stringResource(Res.string.settings_server_this_server)
    val prefix = stringResource(Res.string.settings_server_delete_warning_prefix)
    val suffix = stringResource(Res.string.settings_server_delete_warning_suffix)
    val message = remember(serverName, text, fallbackName, prefix, suffix) {
        settingsServerDeleteWarningBannerText(
            serverName = serverName,
            text = text,
            fallbackName = fallbackName,
            prefix = prefix,
            suffix = suffix
        )
    }
    // raft-ui Banner `destructive`: deleting the server cannot be undone.
    RaftBanner(
        description = message,
        status = RaftBannerStatus.Destructive,
        modifier = Modifier.fillMaxWidth(),
        content = content
    )
}

internal fun settingsServerDeleteWarningBannerText(
    serverName: String?,
    text: String? = null,
    fallbackName: String = "this server",
    prefix: String = "This will permanently delete ",
    suffix: String = " and all its data (agents, channels, messages). This cannot be undone."
): AnnotatedString {
    if (text != null) return AnnotatedString(text)
    val resolvedName = serverName ?: fallbackName
    return buildAnnotatedString {
        append(prefix)
        append(resolvedName)
        append(suffix)
        if (serverName != null) {
            addStyle(
                raftSpanStyleForWeight(FontWeight.Bold),
                start = prefix.length,
                end = prefix.length + resolvedName.length
            )
        }
    }
}

@Composable
private fun SettingsServerSlugInput(
    value: String,
    placeholder: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit = {},
) {
    // Caller-local TextFieldValue owns the confirmation-slug editor for this
    // modal's mount; the durable store keeps the String projection (task #130
    // Phase D). The slug path applies no per-keystroke filtering or truncation
    // (the only normalisation is a .trim() at submit), so there is nothing to
    // coerce the selection against here — the editor value is forwarded verbatim.
    var slugValue by remember { mutableStateOf(textFieldValueAtEnd(value)) }
    val slugEditor =
        rememberRaftDesignSystemEditor(
            keyboardOptions = RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions.copy(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            keyboardHeightChange = {},
            focusRequester = remember { FocusRequester() },
            autoFocus = false,
            onFocus = {},
            onBlur = {},
        )
    // Web `SlugInput`: InputGroup with a container `/` addon.
    RaftTextField(
        value = slugValue,
        onValueChange = {
            slugValue = it
            onValueChange(it.text)
        },
        modifier = Modifier.fillMaxWidth().then(slugEditor.modifier),
        placeholder = placeholder.ifEmpty { null },
        enabled = enabled,
        prefix = "/",
        addonVariant = RaftTextFieldAddonVariant.Container,
        keyboardOptions = slugEditor.keyboardOptions,
        keyboardActions = slugEditor.keyboardActions,
    )
}

/**
 * Owner-only "Public access" section (web SettingsPanel.tsx PublicVisibilitySection,
 * botiverse/slock@9df0d1b3f lines 2160-2436). State and every write go through
 * [ServerPublicVisibilityStore]; this composable only renders state and emits intents.
 * [webBaseUrl] is the active Developer environment web URL and is used for both display and copy.
 */
@Composable
private fun SettingsServerPublicAccessCard(
    state: ServerPublicVisibilityState,
    webBaseUrl: String,
    onIntent: (ServerPublicVisibilityIntent) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    if (!state.sectionVisible) return
    val publicUrl = state.publicUrl(webBaseUrl)
    val channels = state.readback?.exposedChannels.orEmpty()
    SettingsFormSectionCard(
        iconName = RaftLucideIconName.Globe,
        title = stringResource(Res.string.settings_public_visibility_section_label)
    ) {
        SettingsPublicAccessSwitchRow(
            title = stringResource(Res.string.settings_public_visibility_title),
            detail = stringResource(Res.string.settings_public_visibility_description),
            checked = state.visibilityChecked,
            enabled = state.visibilitySwitchEnabled,
            onToggle = { onIntent(ServerPublicVisibilityIntent.VisibilityToggled(!state.visibilityChecked)) }
        )
        if (publicUrl != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(Res.string.settings_public_visibility_public_url),
                    style = RaftType.Caption.withRaftFontWeight(FontWeight.Bold),
                    color = RaftColor.TextMutedGray
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RaftReadOnlyField(
                        text = publicUrl,
                        modifier = Modifier.weight(1f)
                    )
                    RaftButton(
                        text = stringResource(Res.string.settings_public_visibility_copy_url),
                        onClick = { onCopyUrl(publicUrl) },
                        size = RaftButtonSize.Lg,
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.Copy) }
                    )
                }
            }
        }
        RaftSeparator()
        Text(
            stringResource(Res.string.settings_public_visibility_channel_list_label),
            style = RaftType.Button.copy(color = RaftColor.TextBlack),
            color = RaftColor.TextBlack
        )
        if (state.loading) {
            RaftSkeleton(Modifier.fillMaxWidth().height(64.dp))
        } else {
            SettingsPublicAccessChannelList(channels)
        }
        state.error?.let { error ->
            SettingsFormErrorText(error.serverMessage ?: stringResource(error.kind.fallbackMessage()))
        }
    }
    if (state.confirmOpen) {
        RaftUnifiedDialog(
            title = stringResource(Res.string.settings_public_visibility_confirm_title),
            onDismiss = { onIntent(ServerPublicVisibilityIntent.DismissConfirm) },
            dismissEnabled = !state.saving,
            uppercaseTitle = false
        ) {
            Text(
                stringResource(Res.string.settings_public_visibility_confirm_description),
                style = RaftType.Body,
                color = RaftColor.TextBlack
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                item { SettingsPublicAccessChannelList(channels) }
            }
            SettingsFormDetailText(stringResource(Res.string.settings_public_visibility_confirm_audience_change))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = { onIntent(ServerPublicVisibilityIntent.DismissConfirm) },
                    enabled = !state.saving,
                    size = RaftButtonSize.Lg
                )
                RaftButton(
                    text = if (state.saving) {
                            stringResource(Res.string.settings_public_visibility_confirm_saving)
                        } else {
                            stringResource(Res.string.settings_public_visibility_confirm_action)
                        },
                    onClick = { onIntent(ServerPublicVisibilityIntent.ConfirmMakePublic) },
                    enabled = !state.saving,
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Lg
                )
            }
        }
    }
}

private fun ServerPublicVisibilityErrorKind.fallbackMessage(): StringResource =
    when (this) {
        ServerPublicVisibilityErrorKind.Load -> Res.string.settings_public_visibility_failed_load
        ServerPublicVisibilityErrorKind.Update -> Res.string.settings_public_visibility_failed_update
    }

@Composable
private fun SettingsPublicAccessSwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(value = checked, enabled = enabled, role = Role.Switch) { onToggle() }
                .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = RaftType.Button.copy(color = RaftColor.TextBlack), color = RaftColor.TextBlack)
            SettingsFormDetailText(detail)
        }
        RaftSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SettingsPublicAccessChannelList(channels: List<ServerPublicExposedChannel>) {
    if (channels.isEmpty()) {
        RaftCard(modifier = Modifier.fillMaxWidth()) {
            RaftText(
                stringResource(Res.string.settings_public_visibility_empty_channels),
                modifier = Modifier.fillMaxWidth(),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundMuted,
                textAlign = TextAlign.Center
            )
        }
        return
    }
    RaftListRowGroup(modifier = Modifier.fillMaxWidth()) {
        channels.forEachIndexed { index, channel ->
            if (index > 0) {
                RaftSeparator()
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RaftIconTile(size = RaftIconTileSize.Sm) {
                    RaftLucideIcon(
                        RaftLucideIconName.Hash,
                        modifier = Modifier.size(RaftIconTileSize.Sm.icon),
                        color = raftArgbHex(RaftColor.TextMuted)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        channel.name,
                        style = RaftType.Button.copy(color = RaftColor.TextBlack),
                        color = RaftColor.TextBlack,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    channel.description?.let {
                        Text(
                            it,
                            style = RaftType.Caption.copy(color = RaftColor.TextMutedGray),
                            color = RaftColor.TextMutedGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ScreenLoadState<SettingsServerSnapshot>.toServerPayload(
    session: StoredAuthSession?,
    refreshing: Boolean,
    actionState: build.raft.app.data.SharedSettingsActionState?,
    timeContext: RaftTimeContext?
): RaftSharedSettingsPayload {
    val server = session?.currentServerSummary()
    val snapshot = (this as? ScreenLoadState.Content<SettingsServerSnapshot>)?.data
    val role = server?.role?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() } ?: "Member"
    val detail =
        when (this) {
            ScreenLoadState.Loading -> if (refreshing) "Refreshing workspace settings..." else "Loading workspace settings..."
            is ScreenLoadState.Error -> "Workspace settings failed to load: ${error.localizedUserFacingMessage()}"
            is ScreenLoadState.NoPermission -> "Workspace settings unavailable: ${blocker.localizedUserFacingMessage()}"
            is ScreenLoadState.Empty -> "Workspace settings unavailable: ${reason.localizedUserFacingMessage()}"
            is ScreenLoadState.Content -> "Manage this workspace's profile. Admin actions live under Administration."
        }
    return RaftSharedSettingsPayload(
        instanceId = "shared-shell-settings-server",
        title = "Server Profile",
        heroIconName = RaftLucideIconName.Building2,
        heroLabel = snapshot?.profile?.name ?: server?.name ?: "Workspace settings",
        detail = detail,
        sections =
            listOf(
                RaftSharedSettingsSection(
                    title = "Profile",
                    rows =
                        listOf(
                            RaftSharedSettingsRow("serverName", RaftLucideIconName.BadgeInfo, "Workspace name", "Current selected workspace profile.", status = snapshot?.profile?.name ?: server?.name ?: "Unknown"),
                            RaftSharedSettingsRow(
                                SERVER_ACTION_PROFILE_SAVE,
                                RaftLucideIconName.Save,
                                "Save workspace profile",
                                "Save changes to the workspace name.",
                                status = actionState.serverStatusFor(SERVER_ACTION_PROFILE_SAVE, if (snapshot?.profile?.canSave == true) "Ready" else "Read only"),
                                enabled = snapshot?.profile?.canSave == true && actionState?.inProgress != true
                            ),
                            RaftSharedSettingsRow("serverSlug", RaftLucideIconName.Link, "Slug", snapshot?.profile?.slug?.let { "/$it" } ?: server?.slug?.let { "/$it" } ?: "Not provided", status = if (snapshot?.profile?.canSave == true) "Editable" else "Read only"),
                            RaftSharedSettingsRow("serverRole", RaftLucideIconName.ShieldCheck, "Your role", "Permission scope for workspace settings.", status = role),
                            RaftSharedSettingsRow(
                                "openAdministration",
                                RaftLucideIconName.Shield,
                                "Administration",
                                if (snapshot?.translation?.translationAvailable == true) {
                                    "Manage admins, invites, join links, pre-join agreement, onboarding, member permissions, translation, and sidebar order."
                                } else {
                                    "Manage admins, invites, join links, pre-join agreement, onboarding, member permissions, and sidebar order."
                                },
                                status = "Open",
                                enabled = true
                            )
                        )
                )
            )
    )
}

private fun build.raft.app.data.SharedSettingsActionState?.serverStatusFor(
    action: String,
    fallback: String,
    itemId: String? = null
): String =
    when {
        isServerConfirmation(action, itemId) -> "Confirm"
        this == null || this.action != action -> fallback
        itemId != null && this.itemId != itemId -> fallback
        inProgress -> "Loading"
        hasUserFacingError() -> "Error"
        else -> "Saved"
    }

@Composable
private fun build.raft.app.data.SharedSettingsActionState?.serverLocalizedStatusFor(
    action: String,
    fallback: String,
    itemId: String? = null
): String =
    when {
        isServerConfirmation(action, itemId) -> stringResource(Res.string.settings_state_confirm)
        this == null || this.action != action -> fallback
        itemId != null && this.itemId != itemId -> fallback
        inProgress -> stringResource(Res.string.settings_state_loading)
        hasUserFacingError() -> stringResource(Res.string.settings_state_error)
        else -> stringResource(Res.string.settings_state_saved)
    }

private fun build.raft.app.data.SharedSettingsActionState?.isServerConfirmation(
    action: String,
    itemId: String? = null
): Boolean =
    this?.action == SERVER_ACTION_CONFIRM &&
        this.itemId == serverConfirmationItemId(action, itemId)
