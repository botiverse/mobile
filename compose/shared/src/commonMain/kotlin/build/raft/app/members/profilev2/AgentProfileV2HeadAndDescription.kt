package build.raft.app.members.profilev2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentProfileUpdateRequest
import build.raft.app.data.DataResult
import build.raft.app.data.PROFILE_DESCRIPTION_MAX_LENGTH
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedAgentDetailActions
import build.raft.app.data.observeRuntimeCatalogIsDeprecated
import build.raft.app.data.profileDescriptionTooLong
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.MEMBERS_PROFILE_RUNTIME_DEPRECATED_INFO_TAG
import build.raft.app.members.MemberKindBadge
import build.raft.app.members.MembersAgentAvatarEditTrigger
import build.raft.app.members.MembersDeprecatedRuntimeInfo
import build.raft.app.members.MembersProfilePencilButton
import build.raft.app.members.MembersRaftAvatar
import build.raft.app.members.ProfileAvatarViewTrigger
import build.raft.app.members.RaftAppBotBadge
import build.raft.app.members.RaftAppBotFromAppLine
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.appBotIdentityOrNull
import build.raft.app.members.detailHandle
import build.raft.app.members.membersFormattedPermissionError
import build.raft.app.members.membersFormattedScreenError
import build.raft.app.members.membersStringTemplate
import build.raft.app.members.rememberProfileAvatarApiBaseUrl
import build.raft.app.members.rememberRaftMemberAvatarWireValue
import build.raft.app.members.resolveProfileAvatarImageCandidates
import build.raft.app.model.MemberProfile
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.model.isRuntimeRetired
import build.raft.app.raftAvatarKind
import build.raft.app.resources.*
import build.raft.app.runtimeLabelWithStatus
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftRuntimeChip
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextarea
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val DELETED_AVATAR_ALPHA: Float = 0.55f

/**
 * `Modifier.alpha` cuts its content off at the layout bounds, and the hard shadow (4dp) and the
 * die-cut edge (1.5dp) are drawn outside them: fade a layer that is large enough to hold both.
 */
private fun Modifier.dimmedWithShadow(alpha: Float): Modifier =
    drawWithContent {
        val room = 8.dp.toPx()
        drawContext.canvas.saveLayer(
            Rect(-room, -room, size.width + room, size.height + room),
            Paint().apply { this.alpha = alpha },
        )
        drawContent()
        drawContext.canvas.restore()
    }

/** Description folds past this many lines (web `AgentProfileDescription.tsx`, slock #19358). */
internal const val AGENT_PROFILE_V2_DESCRIPTION_FOLD_LINES: Int = 4

/**
 * Grouped profile head block (web `AgentProfileHead.tsx`, slock #19341/#19358):
 * - Avatar at `Lg` with the hard sticker shadow (web `HEAD_AVATAR_CLASS`;
 *   preserving manager tap-to-view lightbox + Change from #6991).
 * - Beside it, two lines: display name (+ Edit profile pencil for managers), then `@handle`,
 *   Agent / App badge, and runtime chip.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentProfileV2Head(
    member: MemberProfile,
    summary: AgentDetailSummary?,
    deleted: Boolean,
    showRuntime: Boolean,
    canManage: Boolean,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    onChangeAvatar: () -> Unit,
    onEditProfile: (() -> Unit)?,
    onOpenManagedApp: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val appBot = member.appBotIdentityOrNull()
    val appManaged = appBot != null || !member.managedByAppInstallId.isNullOrBlank() || !summary?.managedByAppInstallId.isNullOrBlank()
    val runtimeId = summary?.runtime?.takeIf { it.isNotBlank() }
    val resolvedAvatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, member.id.value)
    val effectiveAvatarWireValue =
        resolvedAvatarWireValue ?: remember(member.avatar, member.gravatarHash, member.kind, member.id) {
            member.avatarWireValueForAvatarSlot()
        }
    val apiBaseUrl = rememberProfileAvatarApiBaseUrl()
    val viewableAvatarUrls =
        remember(member.kind, effectiveAvatarWireValue, apiBaseUrl) {
            if (deleted) {
                emptyList()
            } else {
                resolveProfileAvatarImageCandidates(
                    kind = raftAvatarKind(member.kind),
                    avatarWireValue = effectiveAvatarWireValue,
                    apiBaseUrl = apiBaseUrl,
                )
            }
        }
    val canEditAvatar = canManage && !deleted && !appManaged

    Row(
        modifier = modifier.fillMaxWidth().testTag("agent-profile-head"),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = if (deleted) Modifier.dimmedWithShadow(DELETED_AVATAR_ALPHA) else Modifier) {
            if (viewableAvatarUrls.isNotEmpty() && !appManaged) {
                ProfileAvatarViewTrigger(
                    memberId = member.id.value,
                    displayName = member.displayName.ifBlank { member.handle },
                    imageUrls = viewableAvatarUrls,
                    onChangeAvatar = if (canEditAvatar) onChangeAvatar else null,
                ) {
                    MembersRaftAvatar(
                        member = member,
                        size = RaftAvatarSize.Lg,
                        hardShadow = true,
                        memberAvatarResolver = memberAvatarResolver,
                    )
                }
            } else if (canEditAvatar) {
                MembersAgentAvatarEditTrigger(
                    enabled = true,
                    onClick = onChangeAvatar,
                ) {
                    MembersRaftAvatar(
                        member = member,
                        size = RaftAvatarSize.Lg,
                        hardShadow = true,
                        memberAvatarResolver = memberAvatarResolver,
                    )
                }
            } else {
                MembersRaftAvatar(
                    member = member,
                    size = RaftAvatarSize.Lg,
                    hardShadow = true,
                    memberAvatarResolver = memberAvatarResolver,
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().testTag("agent-profile-head-name"),
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    text = member.displayName,
                    style = typography.headline,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .semantics { heading() }
                            .raftCopyable(member.displayName),
                )
                if (onEditProfile != null && !deleted && !appManaged) {
                    MembersProfilePencilButton(
                        onClick = onEditProfile,
                        contentDescription = stringResource(Res.string.agent_profile_v2_edit_profile),
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag("agent-profile-head-meta"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    text = member.detailHandle,
                    style = typography.monoMeta,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.raftCopyable(member.detailHandle),
                )
                if (appBot != null) {
                    RaftAppBotBadge(identity = appBot, botName = appBot.appName)
                    appBot.appName?.let { appName ->
                        RaftAppBotFromAppLine(
                            appName = appName,
                            logoUrl = appBot.appLogoUrl ?: summary?.managedByAppLogoUrl,
                            onOpenManagedApp = onOpenManagedApp,
                        )
                    }
                } else {
                    MemberKindBadge(member.kind)
                }
                if (showRuntime && runtimeId != null && !appManaged) {
                    val runtimeLabel = runtimeLabelWithStatus(runtimeId, member.serverId?.value)
                    val runtimeDeprecated = observeRuntimeCatalogIsDeprecated(runtimeId, member.serverId?.value)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftRuntimeChip(
                            text = runtimeLabel,
                            modifier = Modifier.raftCopyable(runtimeLabel).testTag("agent-profile-runtime-chip"),
                            leadingGlyph = RaftGlyph.SquareTerminal,
                        )
                        if (runtimeDeprecated && !isRuntimeRetired(runtimeId)) {
                            MembersDeprecatedRuntimeInfo(
                                runtimeId = runtimeId,
                                testTag = MEMBERS_PROFILE_RUNTIME_DEPRECATED_INFO_TAG,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Inline description directly under the head block as plain text (web `AgentProfileDescription.tsx`,
 * slock #19358):
 * - When empty: `"Add a description"` text link for managers who can edit; nothing for others.
 * - When non-empty: plain subhead text folding at 4 lines with `"Show more"` / `"Collapse"` toggle.
 */
@Composable
internal fun AgentProfileV2Description(
    text: String?,
    onAdd: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val description = text?.trim().orEmpty()
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography

    if (description.isEmpty()) {
        if (onAdd != null) {
            Box(modifier = modifier.fillMaxWidth()) {
                RaftTextLink(
                    text = stringResource(Res.string.agent_profile_v2_add_description),
                    onClick = onAdd,
                    style = typography.subhead,
                    modifier = Modifier.testTag("agent-profile-add-description"),
                )
            }
        }
        return
    }

    var expanded by remember(description) { mutableStateOf(false) }
    var measuredOverflows by remember(description) { mutableStateOf(false) }
    val explicitLineBreaks = remember(description) { description.count { it == '\n' } + 1 }
    val folds = measuredOverflows || explicitLineBreaks > AGENT_PROFILE_V2_DESCRIPTION_FOLD_LINES

    Column(
        modifier = modifier.fillMaxWidth().testTag("agent-profile-description"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RaftText(
            text = description,
            style = typography.subhead,
            color = colors.foreground,
            maxLines = if (folds && !expanded) AGENT_PROFILE_V2_DESCRIPTION_FOLD_LINES else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (!expanded) {
                    val overflows = result.hasVisualOverflow || result.lineCount > AGENT_PROFILE_V2_DESCRIPTION_FOLD_LINES
                    if (overflows && !measuredOverflows) {
                        measuredOverflows = true
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("agent-profile-description-text"),
        )
        if (folds) {
            RaftTextLink(
                text =
                    stringResource(
                        if (expanded) Res.string.thread_long_message_collapse else Res.string.thread_long_message_show_more,
                    ),
                onClick = { expanded = !expanded },
                style = typography.caption,
                modifier = Modifier.testTag("agent-profile-description-toggle"),
            )
        }
    }
}

/**
 * Combined Edit Profile dialog for grouped Agent Profile v2 (slock #19358): edits display name
 * and description together in one save request (`AgentProfileUpdateRequest`).
 */
@Composable
internal fun AgentProfileV2EditDialog(
    member: MemberProfile,
    storedDescription: String?,
    agentDetailActions: SharedAgentDetailActions?,
    onUpdateAgentProfile: (suspend (AgentProfileUpdateRequest) -> DataResult<MemberProfile>)?,
    onApplyAgentProfileResult: (MemberProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val errorStrings = localizedErrorPresentationStrings()
    val displayNameRequired = stringResource(Res.string.member_error_display_name_required)
    val descriptionTooLongMessage =
        stringResource(Res.string.agent_create_error_description_length, PROFILE_DESCRIPTION_MAX_LENGTH)
    val permissionErrorTemplate = membersStringTemplate(Res.string.member_error_permission)
    val saveErrorTemplate = membersStringTemplate(Res.string.member_error_save)

    var draftName by remember(member.id.value) { mutableStateOf(member.displayName) }
    var draftDescription by remember(member.id.value) { mutableStateOf(storedDescription.orEmpty()) }
    var saving by remember(member.id.value) { mutableStateOf(false) }
    var nameError by remember(member.id.value) { mutableStateOf<String?>(null) }
    var saveError by remember(member.id.value) { mutableStateOf<String?>(null) }
    var saveErrorTraceId by remember(member.id.value) { mutableStateOf<String?>(null) }

    val trimmedName = draftName.trim()
    val trimmedDesc = draftDescription.trim()
    val descTooLong = profileDescriptionTooLong(trimmedDesc, storedDescription)
    val changed = trimmedName != member.displayName || trimmedDesc != storedDescription.orEmpty().trim()
    val canSave = !saving && changed && trimmedName.isNotEmpty() && !descTooLong

    fun save() {
        if (saving) return
        if (trimmedName.isEmpty()) {
            nameError = displayNameRequired
            return
        }
        if (descTooLong) return
        val actions = agentDetailActions
        val callback = onUpdateAgentProfile
        if (actions == null && callback == null) {
            onDismiss()
            return
        }
        saving = true
        nameError = null
        saveError = null
        saveErrorTraceId = null
        scope.launch {
            val request =
                AgentProfileUpdateRequest(
                    agentId = member.id,
                    displayName = trimmedName,
                    description = trimmedDesc.takeIf { it.isNotEmpty() },
                )
            val result =
                try {
                    if (actions != null) actions.updateAgentProfile(request) else requireNotNull(callback).invoke(request)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError("agent_profile_save_failed"))
                }
            saving = false
            when (result) {
                is DataResult.Content -> {
                    onApplyAgentProfileResult(result.data)
                    onDismiss()
                }
                is DataResult.Empty -> onDismiss()
                is DataResult.NoPermission -> {
                    saveError = membersFormattedPermissionError(permissionErrorTemplate, result.blocker, errorStrings)
                    saveErrorTraceId = result.blocker.traceId
                }
                is DataResult.Error -> {
                    saveError = membersFormattedScreenError(saveErrorTemplate, result.error, errorStrings)
                    saveErrorTraceId = result.error.traceId
                }
            }
        }
    }

    RaftDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(Res.string.agent_profile_v2_edit_profile),
        size = RaftDialogSize.Md,
        modifier = Modifier.testTag("agent-profile-v2-edit-dialog"),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = { if (!saving) onDismiss() },
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                enabled = !saving,
            )
            RaftButton(
                text = stringResource(Res.string.common_save),
                onClick = { save() },
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Md,
                enabled = canSave,
                loading = saving,
                modifier = Modifier.testTag("agent-profile-v2-edit-save"),
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            RaftField(
                label = stringResource(Res.string.member_label_display_name),
                error = nameError,
                required = true,
            ) {
                RaftTextField(
                    value = draftName,
                    onValueChange = {
                        draftName = it
                        if (nameError != null) nameError = null
                    },
                    enabled = !saving,
                    modifier = Modifier.testTag("agent-profile-v2-edit-name-input"),
                )
            }
            RaftField(
                label = stringResource(Res.string.member_section_description),
                error = if (descTooLong) descriptionTooLongMessage else saveError,
            ) {
                RaftTextarea(
                    value = draftDescription,
                    onValueChange = {
                        draftDescription = it
                        if (saveError != null) saveError = null
                    },
                    enabled = !saving,
                    limit = PROFILE_DESCRIPTION_MAX_LENGTH,
                    modifier = Modifier.testTag("agent-profile-v2-edit-description-input"),
                )
            }
            saveErrorTraceId?.let { traceId ->
                RaftTraceIdNote(traceId = traceId, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}
