package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.SettingsComputerRevocationSnapshot
import build.raft.app.data.SettingsComputerRevokedVia
import build.raft.app.members.MembersAgentComputerOfflineStepRow
import build.raft.app.members.membersLocalizedCreatedDateOrNull
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * Revoked Computer copy and detail notice (botiverse/slock #16468 / #603:
 * features/computer/computerRevocationCopy.ts and ComputerRevokedNotice.tsx; the numbered steps
 * from slock #19754).
 * Used on both the Computer detail page and the Agent detail page's revoked note.
 */

internal object RaftComputerRevocationTestTags {
    const val Root = "computer-revoked"
    const val Banner = "computer-revoked-banner"
    const val Recovery = "computer-revoked-recovery"
    const val SetupCommand = "computer-revoked-setup-command"
    const val StepTerminal = "computer-revoked-step-terminal"
    const val StepRun = "computer-revoked-step-run"
    const val StepApprove = "computer-revoked-step-approve"
    const val InstallToggle = "computer-revoked-install-toggle"
    const val InstallCommand = "computer-revoked-install-command"
}

/** Which terminal the first step says how to open (web `openTerminalMessageId`). */
internal enum class RaftComputerRevokedTerminal { Mac, Windows, Other }

/** From the platform the computer reports ("darwin arm64", "win32 x64", "linux x64"). */
internal fun raftComputerRevokedTerminal(platform: String?): RaftComputerRevokedTerminal {
    val os = platform?.trim()?.lowercase().orEmpty()
    return when {
        os.startsWith("darwin") || os.startsWith("macos") -> RaftComputerRevokedTerminal.Mac
        os.startsWith("win") -> RaftComputerRevokedTerminal.Windows
        else -> RaftComputerRevokedTerminal.Other
    }
}

/** Web `computerRevokedTitle`: "Disconnected on Nov 20, 2026". */
@Composable
internal fun raftComputerRevokedTitle(
    revocation: SettingsComputerRevocationSnapshot,
    timeContext: RaftTimeContext? = null,
): String {
    val effective = currentRaftEffectiveDateTimeContext(timeContext)
    val date = revocation.at.membersLocalizedCreatedDateOrNull(effective) ?: revocation.at
    return stringResource(Res.string.settings_computers_revoked_title, date)
}

/** Web `computerRevokedCause`: why its key was revoked, one sentence. */
@Composable
internal fun raftComputerRevokedCause(revocation: SettingsComputerRevocationSnapshot): String {
    val name = revocation.subjectUserName?.trim()?.takeIf { it.isNotBlank() }
    val by = revocation.byUserName?.trim()?.takeIf { it.isNotBlank() }
    return when (revocation.via) {
        SettingsComputerRevokedVia.MemberLeft ->
            if (name != null) {
                stringResource(Res.string.settings_computers_revoked_cause_member_left, name)
            } else {
                stringResource(Res.string.settings_computers_revoked_cause_member_left_unnamed)
            }
        SettingsComputerRevokedVia.MemberRemoved ->
            when {
                name != null && by != null ->
                    stringResource(Res.string.settings_computers_revoked_cause_member_removed_by, by, name)
                name != null ->
                    stringResource(Res.string.settings_computers_revoked_cause_member_removed, name)
                else ->
                    stringResource(Res.string.settings_computers_revoked_cause_member_removed_unnamed)
            }
        SettingsComputerRevokedVia.AccountDeleted ->
            if (name != null) {
                stringResource(Res.string.settings_computers_revoked_cause_account_deleted, name)
            } else {
                stringResource(Res.string.settings_computers_revoked_cause_account_deleted_unnamed)
            }
        SettingsComputerRevokedVia.KeyRevokedManually ->
            if (by != null) {
                stringResource(Res.string.settings_computers_revoked_cause_revoked_by, by)
            } else {
                stringResource(Res.string.settings_computers_revoked_cause_revoked_manually)
            }
        SettingsComputerRevokedVia.RevokeLink ->
            stringResource(Res.string.settings_computers_revoked_cause_revoke_link)
        SettingsComputerRevokedVia.ComputerDetached ->
            stringResource(Res.string.settings_computers_revoked_cause_detached)
        SettingsComputerRevokedVia.SessionRevoked ->
            stringResource(Res.string.settings_computers_revoked_cause_session_revoked)
        SettingsComputerRevokedVia.ApproverSessionRevoked ->
            stringResource(Res.string.settings_computers_revoked_cause_approver_session_revoked)
        SettingsComputerRevokedVia.SetupReset ->
            stringResource(Res.string.settings_computers_revoked_cause_setup_reset)
        null ->
            stringResource(Res.string.settings_computers_revoked_cause_unknown)
    }
}

/** Web `machine.revoked.agentsOffline`: omitted when zero agents are on this Computer. */
@Composable
internal fun raftComputerRevokedAgentsOffline(agentCount: Int): String? =
    when {
        agentCount <= 0 -> null
        agentCount == 1 -> stringResource(Res.string.settings_computers_revoked_agents_offline_one, agentCount)
        else -> stringResource(Res.string.settings_computers_revoked_agents_offline_other, agentCount)
    }

/**
 * Web `ComputerRevokedNotice` (slock #16468, #19754): replaces the legacy-daemon migrate block for a
 * machine whose Computers are all revoked — warning banner with when, why, and offline agent count,
 * followed by "Bring it back": three numbered steps (open a terminal on that computer, paste the
 * `--machine <id>` setup command, approve in the browser), the install command behind a link for
 * when `raft-computer` isn't found, and the move-agents option.
 */
@Composable
internal fun RaftComputerRevokedNotice(
    revocation: SettingsComputerRevocationSnapshot,
    computerName: String,
    platform: String?,
    agentCount: Int,
    commands: RaftComputerCommandSet?,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
) {
    val title = raftComputerRevokedTitle(revocation, timeContext)
    val cause = raftComputerRevokedCause(revocation)
    val agentsOffline = raftComputerRevokedAgentsOffline(agentCount)
    val description = if (agentsOffline != null) "$cause $agentsOffline" else cause
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(
        modifier = modifier.fillMaxWidth().testTag(RaftComputerRevocationTestTags.Root),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RaftBanner(
            description = description,
            status = RaftBannerStatus.Warning,
            title = title,
            modifier = Modifier.testTag(RaftComputerRevocationTestTags.Banner),
        )
        Column(
            modifier = Modifier.fillMaxWidth().testTag(RaftComputerRevocationTestTags.Recovery),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RaftSectionEyebrow(text = stringResource(Res.string.settings_computers_revoked_recover_title))
            val setup = commands?.setup?.takeIf { it.isNotBlank() }
            if (commands != null && setup != null) {
                val terminalStep =
                    when (raftComputerRevokedTerminal(platform)) {
                        RaftComputerRevokedTerminal.Mac -> Res.string.settings_computers_revoked_step_terminal_mac
                        RaftComputerRevokedTerminal.Windows -> Res.string.settings_computers_revoked_step_terminal_windows
                        RaftComputerRevokedTerminal.Other -> Res.string.settings_computers_revoked_step_terminal
                    }
                MembersAgentComputerOfflineStepRow(
                    number = 1,
                    modifier = Modifier.testTag(RaftComputerRevocationTestTags.StepTerminal),
                ) {
                    RaftText(stringResource(terminalStep, computerName), style = typography.subhead, color = colors.foreground)
                }
                MembersAgentComputerOfflineStepRow(
                    number = 2,
                    modifier = Modifier.testTag(RaftComputerRevocationTestTags.StepRun),
                ) {
                    RaftText(
                        stringResource(Res.string.settings_computers_revoked_step_run),
                        style = typography.subhead,
                        color = colors.foreground,
                    )
                    Spacer(Modifier.height(6.dp))
                    RaftComputerCommandLine(
                        command = setup,
                        onCopy = onCopy,
                        modifier = Modifier.testTag(RaftComputerRevocationTestTags.SetupCommand),
                    )
                    val install = commands.install.takeIf { it.isNotBlank() }
                    if (install != null) {
                        var showInstall by rememberSaveable { mutableStateOf(false) }
                        Spacer(Modifier.height(6.dp))
                        RaftTextLink(
                            text = stringResource(Res.string.settings_computers_revoked_not_found),
                            onClick = { showInstall = !showInstall },
                            style = typography.footnote,
                            modifier = Modifier.testTag(RaftComputerRevocationTestTags.InstallToggle),
                        )
                        if (showInstall) {
                            Spacer(Modifier.height(6.dp))
                            RaftText(
                                stringResource(Res.string.settings_computers_revoked_install_first),
                                style = typography.subhead,
                                color = colors.foreground,
                            )
                            Spacer(Modifier.height(6.dp))
                            RaftComputerCommandLine(
                                command = install,
                                onCopy = onCopy,
                                copyLabel = stringResource(Res.string.settings_computers_copy_install_command),
                                modifier = Modifier.testTag(RaftComputerRevocationTestTags.InstallCommand),
                            )
                        }
                    }
                }
                MembersAgentComputerOfflineStepRow(
                    number = 3,
                    modifier = Modifier.testTag(RaftComputerRevocationTestTags.StepApprove),
                ) {
                    RaftText(
                        stringResource(Res.string.settings_computers_revoked_step_approve),
                        style = typography.subhead,
                        color = colors.foreground,
                    )
                }
                RaftText(
                    text = stringResource(Res.string.settings_computers_revoked_recovered),
                    style = typography.subhead,
                    color = colors.foreground,
                )
            }
            RaftText(
                text = stringResource(Res.string.settings_computers_revoked_move_agents),
                style = typography.subhead,
                color = colors.foreground,
            )
        }
    }
}
