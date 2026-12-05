package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.model.AgentReadiness
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.light
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.appendRaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * Parity with `botiverse/slock` `#18264` (`AgentComputerFeatureStatus.tsx` +
 * `RuntimeFormV2ComputerUpgradeLine.tsx`):
 * - Blocked `computer_feature_too_old` status badge with strictly 1 row action (`Upgrade computer`
 *   when one-click + control + target >= min, else `Change model`), clickable chip for `OpenComputer`,
 *   detail sentence below, and shared upgrade confirm dialog.
 * - Advisory `computer_feature_too_old` status wrapper & inline model-picker notice.
 */

internal object AgentComputerFeatureTestTags {
    const val UpgradeComputer = "agent-status-upgrade-computer"
    const val AdvisoryUpgradeComputer = "agent-advisory-upgrade-computer"
    const val OpenComputerChip = "agent-status-computer-feature-too-old"
    const val AdvisoryOpenComputerLink = "agent-advisory-open-computer"
    const val PickerNotice = "runtime-form-v2-computer-version-notice"
    const val PickerUpgradeAction = "runtime-form-v2-computer-upgrade"
    const val PickerUpgradingStatus = "runtime-form-v2-computer-upgrading"
}

/**
 * Blocked `computer_feature_too_old` agent profile status row + detail sentence + confirm dialog.
 * Strictly 1 button in the status row (`Upgrade computer` or `Change model`).
 */
@Composable
internal fun AgentComputerFeatureBlockedSection(
    readiness: AgentReadiness,
    runtimeId: String?,
    machineId: String?,
    showDetail: Boolean,
    onChangeModel: (() -> Unit)?,
    onOpenComputer: (() -> Unit)?,
    timeContext: RaftTimeContext? = null,
    itemTop: Dp = 6.dp,
    partGap: Dp = itemTop,
) {
    val primary = readiness.primary ?: return
    val params = parseComputerFeatureTooOldParams(primary, runtimeId)
    val access = LocalMembersRuntimeAccountUsageAccess.current
    val upgradeState =
        rememberComputerFeatureUpgradeUiState(
            access = access,
            serverId = access?.serverId,
            machineId = machineId,
            minVersion = params.minVersion,
            currentVersionHint = params.currentVersion,
            managedByDesktopHint = params.managedByDesktop,
            fallbackOwnerName = readiness.actorName,
            timeContext = timeContext,
        )
    val resolution = upgradeState.resolution
    val light = readiness.light()
    val title = stringResource(Res.string.agent_readiness_computer_feature_too_old_title)
    val detail =
        localizedComputerFeatureTooOldDetail(
            behaviour = ComputerFeatureTooOldBehaviour.Blocked,
            params = params,
            computerName = upgradeState.computerName,
            resolution = resolution,
        )
    val showUpgrade =
        showDetail &&
            resolutionShowsUpgradeButton(resolution) &&
            (resolution is ComputerFeatureUpgradeResolution.Upgrading || upgradeState.onStartUpgrade != null)
    val showChangeModel =
        !showUpgrade &&
            resolution !is ComputerFeatureUpgradeResolution.Reading &&
            showDetail &&
            onChangeModel != null

    val chipClickable = resolution is ComputerFeatureUpgradeResolution.OpenComputer && onOpenComputer != null
    val baseChipModifier =
        Modifier
            .testTag(if (chipClickable) AgentComputerFeatureTestTags.OpenComputerChip else AgentReadinessTestTags.ProfileChip)
            .semantics { contentDescription = detail }
    // A badge rendered as a button (raft-ui `render={<button />}`, web AgentStatusBadge): the
    // chip's own radius on press and a 44dp touch target round it.
    val chipOnClick = onOpenComputer?.takeIf { chipClickable }

    Row(
        modifier =
            Modifier
                .padding(top = itemTop)
                .fillMaxWidth()
                .testTag(AgentStatusRetryTestTags.Row),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftBadge(
            text = title,
            appearance = RaftBadgeAppearance.Soft,
            variant = light.badgeVariant(),
            modifier = Modifier.weight(1f, fill = false).then(baseChipModifier),
            icon = { RaftStatusIndicator(color = light.dotColor()) },
            onClick = chipOnClick,
            onClickLabel = chipOnClick?.let { stringResource(Res.string.agent_status_open_computer) },
        )
        if (showUpgrade) {
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.agent_status_upgrade_computer),
                onClick = { upgradeState.onStartUpgrade?.invoke() },
                loading = resolution is ComputerFeatureUpgradeResolution.Upgrading,
                loadingLabel = stringResource(Res.string.settings_computers_runtime_upgrade_running),
                modifier = Modifier.testTag(AgentComputerFeatureTestTags.UpgradeComputer),
            )
        } else if (showChangeModel && onChangeModel != null) {
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.agent_status_change_model),
                onClick = onChangeModel,
                modifier = Modifier.testTag(AgentSpawnFailureStatusTestTags.ChangeModel),
            )
        }
    }
    if (showDetail) {
        AgentReadinessStatusNotice(
            text = detail,
            // Web `text-foreground-secondary`: not a raft-ui token, so the sentence keeps the
            // inherited ink.
            color = RaftTheme.colors.foreground,
            modifier = Modifier.padding(top = partGap),
        )
    }
    val confirmVersion = upgradeState.pendingConfirmTargetVersion
    if (confirmVersion != null) {
        val computerLabel = upgradeState.computerName ?: stringResource(Res.string.settings_computers_runtime_auth_this_computer)
        ComputerFeatureUpgradeConfirmDialog(
            computerName = computerLabel,
            targetVersion = confirmVersion,
            agentCount = upgradeState.agentCount,
            onDismiss = upgradeState.onDismissConfirm,
            onConfirm = upgradeState.onConfirmUpgrade,
        )
    }
}

/**
 * Advisory `computer_feature_too_old` agent profile notice below the status chip, with an inline
 * interactive link to open the Computer (when `resolution is OpenComputer && onOpenComputer != null`)
 * and an `Upgrade computer` action (placed either in the status row by the caller when no other row
 * action exists, or beside this advisory notice when a higher-priority row action is present).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentComputerFeatureAdvisoryNotice(
    readiness: AgentReadiness,
    runtimeId: String?,
    upgradeState: ComputerFeatureUpgradeUiState,
    showUpgradeBesideNotice: Boolean,
    onOpenComputer: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val primary = readiness.primary ?: return
    val params = parseComputerFeatureTooOldParams(primary, runtimeId)
    val resolution = upgradeState.resolution
    val hasInteractiveOpenComputerLink =
        resolution is ComputerFeatureUpgradeResolution.OpenComputer && onOpenComputer != null
    val leadDetail =
        localizedComputerFeatureTooOldDetail(
            behaviour = ComputerFeatureTooOldBehaviour.Advisory,
            params = params,
            computerName = upgradeState.computerName,
            resolution = resolution,
            omitOpenComputerEnding = hasInteractiveOpenComputerLink,
        )
    val computerLabel = upgradeState.computerName ?: stringResource(Res.string.settings_computers_runtime_auth_this_computer)
    val showUpgradeButton =
        showUpgradeBesideNotice &&
            resolutionShowsUpgradeButton(resolution) &&
            (resolution is ComputerFeatureUpgradeResolution.Upgrading || upgradeState.onStartUpgrade != null)

    FlowRow(
        modifier = modifier.fillMaxWidth().testTag(AgentReadinessTestTags.ProfileAdvisory),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasInteractiveOpenComputerLink && onOpenComputer != null) {
            val linkLabel = stringResource(Res.string.agent_readiness_computer_feature_too_old_computer_page_link, computerLabel)
            val sentinel = "\uE00F"
            val endingTemplate = stringResource(Res.string.agent_readiness_computer_feature_too_old_ending_open_computer, sentinel)
            val prefix = endingTemplate.substringBefore(sentinel)
            val suffix = endingTemplate.substringAfter(sentinel, "")
            val fullTemplate =
                stringResource(Res.string.agent_readiness_computer_feature_too_old_detail_with_suffix, "\uE001", "\uE002")
            val joinGap = fullTemplate.substringAfter("\uE001", "").substringBefore("\uE002", " ")
            val annotated =
                buildAnnotatedString {
                    append(leadDetail)
                    append(joinGap)
                    append(prefix)
                    appendRaftTextLink(
                        text = linkLabel,
                        onClick = onOpenComputer,
                        // raft-ui TextLink's default (web `agent-advisory-open-computer`).
                        variant = RaftTextLinkVariant.Muted,
                    )
                    append(suffix)
                }
            RaftText(
                text = annotated,
                style = RaftTheme.typography.callout,
                // Web `text-foreground-secondary`: not a raft-ui token, so the sentence keeps the ink.
                color = RaftTheme.colors.foreground,
                modifier = Modifier.testTag(AgentComputerFeatureTestTags.AdvisoryOpenComputerLink),
            )
        } else {
            RaftText(
                text = leadDetail,
                style = RaftTheme.typography.callout,
                // Web `text-foreground-secondary`: not a raft-ui token, so the sentence keeps the ink.
                color = RaftTheme.colors.foreground,
                modifier = Modifier.semantics { contentDescription = leadDetail },
            )
        }
        if (showUpgradeButton) {
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.agent_status_upgrade_computer),
                onClick = { upgradeState.onStartUpgrade?.invoke() },
                loading = resolution is ComputerFeatureUpgradeResolution.Upgrading,
                loadingLabel = stringResource(Res.string.settings_computers_runtime_upgrade_running),
                modifier = Modifier.testTag(AgentComputerFeatureTestTags.AdvisoryUpgradeComputer),
            )
        }
    }
    val confirmVersion = upgradeState.pendingConfirmTargetVersion
    if (confirmVersion != null) {
        ComputerFeatureUpgradeConfirmDialog(
            computerName = computerLabel,
            targetVersion = confirmVersion,
            agentCount = upgradeState.agentCount,
            onDismiss = upgradeState.onDismissConfirm,
            onConfirm = upgradeState.onConfirmUpgrade,
        )
    }
}

internal data class ModelPickerComputerFeatureGap(
    val behaviour: ComputerFeatureTooOldBehaviour,
    val runtime: String,
    val model: String,
    val minVersion: String?,
    val currentVersion: String?,
)

/**
 * Inline Computer-version notice rendered below the RuntimeFormV2 model picker (`slock#18264`,
 * `RuntimeFormV2ComputerUpgradeLine.tsx`).
 */
@Composable
internal fun RuntimeFormV2ComputerUpgradeLine(
    serverId: String?,
    machineId: String?,
    gap: ModelPickerComputerFeatureGap,
    timeContext: RaftTimeContext? = null,
    modifier: Modifier = Modifier,
) {
    val access = LocalMembersRuntimeAccountUsageAccess.current
    val upgradeState =
        if (!machineId.isNullOrBlank()) {
            rememberComputerFeatureUpgradeUiState(
                access = access,
                serverId = serverId ?: access?.serverId,
                machineId = machineId,
                minVersion = gap.minVersion,
                currentVersionHint = gap.currentVersion,
                timeContext = timeContext,
            )
        } else {
            null
        }
    val resolution = upgradeState?.resolution ?: ComputerFeatureUpgradeResolution.Reading
    val sentence =
        localizedComputerFeaturePickerSentence(
            behaviour = gap.behaviour,
            runtime = gap.runtime,
            model = gap.model,
            minVersion = gap.minVersion,
            currentVersion = gap.currentVersion,
            computerName = upgradeState?.computerName,
            resolution = resolution,
        )
    val toneColor =
        if (gap.behaviour == ComputerFeatureTooOldBehaviour.Blocked) {
            RaftTheme.colors.dangerStrong
        } else {
            // Web `text-foreground-secondary`: not a raft-ui token, so the line keeps the
            // inherited ink.
            RaftTheme.colors.foreground
        }
    val startUpgrade = upgradeState?.onStartUpgrade
    if (resolution is ComputerFeatureUpgradeResolution.OneClick && startUpgrade != null) {
        val actionLabel = stringResource(Res.string.agent_status_upgrade_computer)
        val line =
            buildAnnotatedString {
                append(sentence)
                append(inlineActionGap(sentence))
                appendRaftTextLink(actionLabel, onClick = startUpgrade)
            }
        RaftText(
            text = line,
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag(AgentComputerFeatureTestTags.PickerUpgradeAction),
            style = RaftTheme.typography.caption,
            color = toneColor,
        )
    } else if (resolution is ComputerFeatureUpgradeResolution.Upgrading) {
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag(AgentComputerFeatureTestTags.PickerUpgradingStatus),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftText(
                text = sentence,
                modifier = Modifier.weight(1f, fill = false),
                style = RaftTheme.typography.caption,
                color = toneColor,
            )
            RaftSpinner(size = RaftSpinnerSize.Xs, color = toneColor, contentDescription = "")
            RaftText(
                text = stringResource(Res.string.settings_computers_runtime_upgrade_running),
                style = RaftTheme.typography.caption,
                color = toneColor,
            )
        }
    } else {
        RaftText(
            text = sentence,
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag(AgentComputerFeatureTestTags.PickerNotice),
            style = RaftTheme.typography.caption,
            color = toneColor,
        )
    }
    val confirmVersion = upgradeState?.pendingConfirmTargetVersion
    if (confirmVersion != null && upgradeState != null) {
        val computerLabel = upgradeState.computerName ?: stringResource(Res.string.settings_computers_runtime_auth_this_computer)
        ComputerFeatureUpgradeConfirmDialog(
            computerName = computerLabel,
            targetVersion = confirmVersion,
            agentCount = upgradeState.agentCount,
            onDismiss = upgradeState.onDismissConfirm,
            onConfirm = upgradeState.onConfirmUpgrade,
        )
    }
}
