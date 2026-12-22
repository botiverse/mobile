package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.appendRaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

// Web AgentToolStuckComputerHint (botiverse/slock #19739, #19746): under the stuck line, a
// Computer below 1.77.0 says its Stop may not end the command and offers Upgrade computer.

/**
 * The first Raft Computer whose Stop current turn can end a stuck command (slock#19467 and
 * slock#19613, both first in computer-v1.77.0, so every 1.77.0-* build has them). A hint on the
 * stuck line, not a readiness floor: nothing is blocked by it.
 */
internal const val STOP_HUNG_COMMAND_MIN_COMPUTER_VERSION = "1.77.0"

/**
 * Whether the stuck line says the agent's Computer is too old to stop the command reliably: a
 * Computer whose reported version is below [STOP_HUNG_COMMAND_MIN_COMPUTER_VERSION] (release core,
 * so `1.77.0-rc.1` counts as 1.77.0). An unknown or unparseable version, no machine row or a raw
 * daemon (`isComputer` not true) says nothing (web `stuckStopNeedsNewerComputer`).
 */
internal fun stuckStopNeedsNewerComputer(isComputer: Boolean?, computerVersion: String?): Boolean =
    isComputer == true && computerVersionBelowMin(computerVersion, STOP_HUNG_COMMAND_MIN_COMPUTER_VERSION)

/** The version as the gate read it: trimmed, without build metadata (a prerelease stays). */
internal fun stuckHintComputerVersion(computerVersion: String?): String =
    computerVersion.orEmpty().trim().substringBefore('+')

/**
 * Never a second Upgrade computer on one profile: [advisoryResolution] is the Computer feature
 * advisory's resolution when that advisory is on screen, and it already offers the button.
 */
internal fun stuckHintUpgradeButtonAllowed(advisoryResolution: ComputerFeatureUpgradeResolution?): Boolean =
    advisoryResolution == null || !resolutionShowsUpgradeButton(advisoryResolution)

/**
 * The hint under the stuck notice: one muted line saying Stop may not end the command on this
 * Computer, with the existing Upgrade computer button (same confirm and request as the Computer
 * page) for whoever may upgrade it, otherwise the existing ending sentence. Nothing for an
 * unknown version, a raw daemon or 1.77.0 and later. Stop stays as it is.
 */
@Composable
internal fun AgentToolStuckComputerHint(
    machineId: String?,
    onOpenComputer: (() -> Unit)?,
    upgradeButtonAllowed: Boolean = true,
    timeContext: RaftTimeContext? = null,
    modifier: Modifier = Modifier,
) {
    if (machineId.isNullOrBlank()) return
    val access = LocalMembersRuntimeAccountUsageAccess.current
    val upgradeState =
        rememberComputerFeatureUpgradeUiState(
            access = access,
            serverId = access?.serverId,
            machineId = machineId,
            minVersion = STOP_HUNG_COMMAND_MIN_COMPUTER_VERSION,
            currentVersionHint = null,
            timeContext = timeContext,
        )
    if (!stuckStopNeedsNewerComputer(upgradeState.isComputer, upgradeState.computerVersion)) return

    val resolution = upgradeState.resolution
    val computer = upgradeState.computerName ?: stringResource(Res.string.settings_computers_runtime_auth_this_computer)
    val lead =
        stringResource(
            Res.string.agent_status_tool_stuck_old_computer,
            STOP_HUNG_COMMAND_MIN_COMPUTER_VERSION,
            computer,
            stuckHintComputerVersion(upgradeState.computerVersion),
        )
    val linkToComputer = resolution is ComputerFeatureUpgradeResolution.OpenComputer && onOpenComputer != null
    val copy = rememberLocalizedComputerFeatureTooOldCopy()
    val ending = formatEndingSentence(copy, resolution, computer, includeOpenComputer = !linkToComputer)
    val style = RaftTheme.typography.footnote
    val color = RaftTheme.colors.foregroundMuted
    val textModifier = Modifier.testTag(AgentToolStuckComputerHintTestTags.Text)
    val showUpgrade =
        upgradeButtonAllowed &&
            resolutionShowsUpgradeButton(resolution) &&
            (resolution is ComputerFeatureUpgradeResolution.Upgrading || upgradeState.onStartUpgrade != null)

    Row(
        modifier = modifier.fillMaxWidth().testTag(AgentToolStuckComputerHintTestTags.Hint),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val rowTextModifier = Modifier.weight(1f, fill = false)
        if (linkToComputer && onOpenComputer != null) {
            val linkLabel = stringResource(Res.string.agent_readiness_computer_feature_too_old_computer_page_link, computer)
            val sentinel = ""
            val endingTemplate = stringResource(Res.string.agent_readiness_computer_feature_too_old_ending_open_computer, sentinel)
            val fullTemplate =
                stringResource(Res.string.agent_readiness_computer_feature_too_old_detail_with_suffix, "", "")
            val joinGap = fullTemplate.substringAfter("", "").substringBefore("", " ")
            val annotated =
                buildAnnotatedString {
                    append(lead)
                    append(joinGap)
                    append(endingTemplate.substringBefore(sentinel))
                    appendRaftTextLink(text = linkLabel, onClick = onOpenComputer, variant = RaftTextLinkVariant.Muted)
                    append(endingTemplate.substringAfter(sentinel, ""))
                }
            RaftText(text = annotated, style = style, color = color, modifier = rowTextModifier.then(textModifier))
        } else {
            RaftText(
                text = if (ending != null) joinLocalizedSentences(lead, ending) else lead,
                style = style,
                color = color,
                modifier = rowTextModifier.then(textModifier),
            )
        }
        if (showUpgrade) {
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.agent_status_upgrade_computer),
                onClick = { upgradeState.onStartUpgrade?.invoke() },
                loading = resolution is ComputerFeatureUpgradeResolution.Upgrading,
                loadingLabel = stringResource(Res.string.settings_computers_runtime_upgrade_running),
                modifier = Modifier.testTag(AgentToolStuckComputerHintTestTags.UpgradeComputer),
            )
        }
    }
    val confirmVersion = upgradeState.pendingConfirmTargetVersion
    if (confirmVersion != null) {
        ComputerFeatureUpgradeConfirmDialog(
            computerName = computer,
            targetVersion = confirmVersion,
            agentCount = upgradeState.agentCount,
            onDismiss = upgradeState.onDismissConfirm,
            onConfirm = upgradeState.onConfirmUpgrade,
        )
    }
}

internal object AgentToolStuckComputerHintTestTags {
    const val Hint = "agent-tool-stuck-computer-hint"
    const val Text = "agent-tool-stuck-computer-hint-text"
    const val UpgradeComputer = "agent-tool-stuck-upgrade-computer"
}
