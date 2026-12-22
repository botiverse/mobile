package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.data.ComputerVersionNoticeAction
import build.raft.app.data.ComputerVersionNoticeContext
import build.raft.app.data.RaftComputerVersionNoticeTrace
import build.raft.app.data.SettingsComputerCommandContext
import build.raft.app.data.SettingsComputerReleaseNotesSnapshot
import build.raft.app.data.SettingsComputerRestartProgress
import build.raft.app.data.SettingsComputerRevocationSnapshot
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputerUpgradeDiskFullSnapshot
import build.raft.app.data.COMPUTER_RESTART_TIMED_OUT
import build.raft.app.format.RaftFormat
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftCodeBlock
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * The Computer controls of the computer detail page, after web MachineDetailPanel.tsx (botiverse/slock
 * staging 6b367a0cd40adf0532ae0fe226091a8dbd395140, lines ~1380-2390): the version notice, the
 * offline "bring this computer back online" card, the legacy daemon's migrate block, the Computer
 * card (restart, upgrade, terminal verification) and the recovery guide. The decisions live in
 * RaftComputerUpgradeModel.kt; the commands in RaftComputerCommands.kt.
 */

/** Everything the controls need besides the computer row, resolved once by the detail body. */
internal class RaftComputerControlsContext(
    val computer: SettingsComputerSnapshot,
    val upgrade: RaftComputerUpgradeModel,
    val restart: SettingsComputerRestartProgress?,
    val canManage: Boolean,
    val commandContext: SettingsComputerCommandContext?,
    val onRestart: () -> Unit,
    val onUpgrade: (String) -> Unit,
    val onCopy: (String) -> Unit,
    val onOpenInstallGuide: () -> Unit,
    val assignedAgentCount: Int = computer.agentCount,
    val serverId: String? = null,
    val onCopyResult: (String) -> Boolean = { command ->
        val trimmed = command.trim()
        if (trimmed.isEmpty()) {
            false
        } else {
            runCatching {
                onCopy(trimmed)
                true
            }.getOrDefault(false)
        }
    },
) {
    val platform: RaftComputerCommandPlatform = raftComputerCommandPlatform(computer.platform)

    /**
     * Web `revocation` (slock #16468): set only when all Computers of this machine were revoked
     * (`isComputer == false` and `computer.revocation != null`). A live Computer is never revoked.
     */
    val revocation: SettingsComputerRevocationSnapshot? =
        computer.revocation.takeUnless { computer.isComputer }

    /**
     * The machine's own commands (web `machineComputerCommands`, which equal its
     * `computerFreshInstallCommands`: no version pin, the installer resolves the latest release).
     * Legacy daemon rows and revoked Computers adopt themselves with `--machine <id>`.
     */
    val commands: RaftComputerCommandSet? =
        raftComputerCommands(commandContext, platform, machineId = computer.id.takeUnless { computer.isComputer })
}

// region Shared parts

/** Explanatory copy above a control or a command (web `DETAIL_HELP_CLASS_NAME`). */
@Composable
private fun RaftComputerHelp(text: String, modifier: Modifier = Modifier) {
    RaftText(text, modifier = modifier, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
}

/** Something that went wrong but can be fixed (web `DETAIL_PROBLEM_CLASS_NAME`). */
@Composable
private fun RaftComputerProblem(text: String, modifier: Modifier = Modifier) {
    RaftText(text, modifier = modifier, style = RaftTheme.typography.footnote, color = RaftTheme.colors.warningStrong)
}

/** Out-of-space failure sentence (slock #16536, web `ComputerServiceActionsCard.tsx`). */
@Composable
internal fun raftComputerUpgradeDiskFullText(diskFull: SettingsComputerUpgradeDiskFullSnapshot): String {
    val needed = diskFull.neededBytes
    val free = diskFull.freeBytes
    return if (needed != null && free != null) {
        stringResource(
            Res.string.settings_computers_upgrade_status_disk_full,
            RaftFormat.diskBytes(needed),
            RaftFormat.diskBytes(free),
        )
    } else {
        stringResource(Res.string.settings_computers_upgrade_status_disk_full_unsized)
    }
}

/** The label of one step (web `DETAIL_STEP_LABEL_CLASS_NAME`). */
@Composable
private fun RaftComputerStepLabel(text: String) {
    RaftText(text, style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold), color = RaftTheme.colors.foreground)
}

/** A heading inside a card or a section: a 16dp icon and the eyebrow (web `SectionEyebrow`). */
@Composable
private fun RaftComputerEyebrow(text: String, icon: RaftLucideIconName? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) RaftComputersIcon(icon)
        RaftText(text, style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold), color = RaftTheme.colors.foregroundHint)
    }
}

/** One command line with its copy button (web `CommandCopyRoot` + `CopyableCode`). */
@Composable
internal fun RaftComputerCommandLine(
    command: String,
    onCopy: (String) -> Unit,
    label: String? = null,
    copyLabel: String = stringResource(Res.string.settings_computers_copy_command),
    modifier: Modifier = Modifier,
    copyButtonTestTag: String? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) RaftComputerStepLabel(label)
        RaftCodeBlock(
            text = command,
            action = {
                RaftIconButton(
                    onClick = { onCopy(command) },
                    tooltip = copyLabel,
                    modifier = if (copyButtonTestTag != null) Modifier.testTag(copyButtonTestTag) else Modifier,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Md,
                ) {
                    RaftComputersIcon(RaftLucideIconName.Copy)
                }
            },
        )
    }
}

/**
 * Web `ComputerManualInstall`: the Add Computer command(s) for this machine's platform (one line on
 * mac/Linux production, the two steps otherwise), then the install guide.
 */
@Composable
private fun RaftComputerManualInstall(context: RaftComputerControlsContext) {
    RaftComputerManualInstallCommands(context.commands, context.platform, context.onCopy, context.onOpenInstallGuide)
}

/** [RaftComputerManualInstall] from its parts, for the Computers cards' manual upgrade and hints. */
@Composable
internal fun RaftComputerManualInstallCommands(
    commands: RaftComputerCommandSet?,
    platform: RaftComputerCommandPlatform,
    onCopy: (String) -> Unit,
    onOpenInstallGuide: () -> Unit,
    modifier: Modifier = Modifier,
    copyButtonTestTag: String? = null,
    docsTestTag: String? = null,
) {
    Column(modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (commands != null) {
            val oneLine = commands.installAndSetup.takeIf { platform == RaftComputerCommandPlatform.MacLinux }
            if (oneLine != null) {
                RaftComputerCommandLine(oneLine, onCopy, copyButtonTestTag = copyButtonTestTag)
            } else {
                RaftComputerCommandLine(
                    commands.install,
                    onCopy,
                    label = stringResource(Res.string.settings_computers_install_step),
                    copyButtonTestTag = copyButtonTestTag?.let { "$it-install" },
                )
                RaftComputerCommandLine(
                    commands.setup,
                    onCopy,
                    label = stringResource(Res.string.settings_computers_setup_step),
                    copyButtonTestTag = copyButtonTestTag?.let { "$it-setup" },
                )
            }
        }
        RaftTextLink(
            text = stringResource(Res.string.settings_computers_install_guide),
            onClick = onOpenInstallGuide,
            modifier = if (docsTestTag != null) Modifier.testTag(docsTestTag) else Modifier,
            variant = RaftTextLinkVariant.Strong,
            style = RaftTheme.typography.footnote,
        )
    }
}

/** Web `ComputerReleaseNotesAffordance`: a "What's new" link opening the notes in the UI language. */
@Composable
internal fun RaftComputerReleaseNotesLink(notes: SettingsComputerReleaseNotesSnapshot) {
    val languageTag = remember { build.raft.app.data.runtimeFormRequestLanguageTag() }
    val text = raftComputerReleaseNotesText(notes, languageTag) ?: return
    var open by remember(notes.version) { mutableStateOf(false) }
    RaftTextLink(
        text = stringResource(Res.string.settings_computers_release_notes_open),
        onClick = { open = true },
        variant = RaftTextLinkVariant.Strong,
        style = RaftTheme.typography.footnote,
    )
    if (open) {
        RaftDialog(
            onDismissRequest = { open = false },
            title = stringResource(Res.string.settings_computers_release_notes_title, notes.version),
            closeLabel = stringResource(Res.string.common_close),
        ) {
            RaftMarkdownBody(body = text, modifier = Modifier.fillMaxWidth())
        }
    }
}

// endregion

// region Version notice

/**
 * Web `ComputerVersionNotice`: the always-on warning when the Computer is below the version floor,
 * with the card's one-click upgrade (only when the card offers it) or the manual install.
 *
 * The reinstall notice reports itself (`slock.computer.version_notice`, `#proj-raft-computer:#148`,
 * web `slock #18135`): `shown` once per session per Computer, and each successful copy of its
 * install command or open of its install guide.
 */
@Composable
internal fun RaftComputerVersionNotice(context: RaftComputerControlsContext) {
    val tier = context.upgrade.tier as? RaftComputerVersionTier.Notice ?: return
    val computerVersion = raftNoticeComputerVersion(context.computer, tier)
    val reinstall = tier.reinstall
    val reason = tier.reason
    val traceContext =
        remember(context.computer.id, computerVersion, reason, context.canManage) {
            ComputerVersionNoticeContext(
                machineId = context.computer.id,
                computerVersion = computerVersion,
                reason = reason,
                canManage = context.canManage,
            )
        }
    LaunchedEffect(reinstall, context.serverId, traceContext) {
        if (!reinstall) return@LaunchedEffect
        RaftComputerVersionNoticeTrace.reportShown(context.serverId, traceContext)
    }
    val date = tier.enforcedAt?.let { raftRelativeTimestampLabel(it) }?.takeIf { it.isNotBlank() }
    val unknown = tier.reason == "computer_version_unknown"
    val title =
        when {
            tier.enforced && unknown -> stringResource(Res.string.settings_computers_version_notice_enforced_title_unknown)
            tier.enforced -> stringResource(Res.string.settings_computers_version_notice_enforced_title)
            !tier.reinstall && date != null -> stringResource(Res.string.settings_computers_version_notice_upgrade_title_scheduled, date)
            !tier.reinstall -> stringResource(Res.string.settings_computers_version_notice_upgrade_title)
            date != null -> stringResource(Res.string.settings_computers_version_notice_reinstall_title_scheduled, date)
            unknown -> stringResource(Res.string.settings_computers_version_notice_unknown_title)
            else -> stringResource(Res.string.settings_computers_version_notice_reinstall_title)
        }
    val body =
        when {
            !tier.reinstall ->
                stringResource(Res.string.settings_computers_version_notice_upgrade_body, computerVersion.orEmpty(), tier.minVersion)
            unknown || computerVersion == null -> stringResource(Res.string.settings_computers_version_notice_unknown_body)
            else -> stringResource(Res.string.settings_computers_version_notice_reinstall_body, computerVersion)
        }
    val askAdmin =
        if (context.canManage) {
            null
        } else if (tier.reinstall) {
            stringResource(Res.string.settings_computers_version_notice_ask_admin_reinstall)
        } else {
            stringResource(Res.string.settings_computers_version_notice_ask_admin_upgrade)
        }
    val packageManagerFirst =
        if (context.canManage && tier.reinstall) {
            stringResource(Res.string.settings_computers_version_notice_package_manager_first)
        } else {
            null
        }
    val oneClick = (context.upgrade.card as? RaftComputerCardState.OneClick)?.version?.takeIf { !tier.reinstall && context.canManage }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("computer-version-notice"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftBanner(
            description = listOfNotNull(body, askAdmin, packageManagerFirst).joinToString("\n"),
            status = RaftBannerStatus.Warning,
            title = title,
            action =
                oneClick?.let { version ->
                    {
                        RaftButton(
                            text = stringResource(Res.string.settings_computers_upgrade_to_version, version),
                            onClick = { context.onUpgrade(version) },
                        )
                    }
                },
        )
        if (context.canManage && (tier.reinstall || context.upgrade.card is RaftComputerCardState.ManualUpgrade)) {
            RaftComputerManualInstallCommands(
                commands = context.commands,
                platform = context.platform,
                onCopy = { command ->
                    val copied = context.onCopyResult(command)
                    if (reinstall && copied) {
                        RaftComputerVersionNoticeTrace.reportAction(
                            context.serverId,
                            traceContext,
                            ComputerVersionNoticeAction.CopyCommand,
                        )
                    }
                },
                onOpenInstallGuide = {
                    val opened = runCatching { context.onOpenInstallGuide() }.isSuccess
                    if (reinstall && opened) {
                        RaftComputerVersionNoticeTrace.reportAction(
                            context.serverId,
                            traceContext,
                            ComputerVersionNoticeAction.InstallGuide,
                        )
                    }
                },
                modifier = Modifier.testTag("computer-version-notice-reinstall"),
                copyButtonTestTag = "computer-version-notice-reinstall-copy",
                docsTestTag = "computer-version-notice-reinstall-docs",
            )
        }
    }
}

// endregion

/**
 * Web MachineInfoSection (slock #19674): this version makes the agents here slower the longer it
 * runs. Why the update matters, for whoever can do it ([canControl], the Update button's gate);
 * anyone else is told whom to ask.
 */
@Composable
internal fun RaftComputerUptimeSlowdownNotice(computer: SettingsComputerSnapshot, canControl: Boolean) {
    val version = raftComputerUptimeSlowdownFixVersion(computer) ?: return
    RaftComputerHelp(
        stringResource(
            if (canControl) {
                Res.string.settings_computers_uptime_slowdown_update
            } else {
                Res.string.settings_computers_uptime_slowdown_ask_to_update
            },
            version,
        ),
        modifier = Modifier.testTag(if (canControl) "computer-uptime-slowdown-update" else "computer-uptime-slowdown-ask"),
    )
}

// region Connection (offline / legacy daemon / revoked Computer)

/**
 * The connection blocks between Info and Agents (web: the revoked Computer banner & recovery block,
 * the legacy daemon's migrate block, its admin-only note, the upgrade's reconnect banner and the
 * offline recovery card). Nothing when the Computer is online and up to date.
 */
@Composable
internal fun RaftComputerConnectionSection(context: RaftComputerControlsContext) {
    val computer = context.computer
    val reconnect = context.upgrade.reconnect
    val revocation = context.revocation
    val migrate = !computer.isComputer && revocation == null && context.canManage && context.commands != null
    val daemonAdminOnly = !computer.isComputer && revocation == null && !context.canManage && !computer.online
    val bringOnline = computer.isComputer && !computer.online && !reconnect.reconnecting
    if (revocation == null && !migrate && !daemonAdminOnly && !reconnect.reconnecting && !bringOnline) return
    Column(Modifier.fillMaxWidth()) {
        RaftSeparator()
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (revocation != null) {
                RaftComputerRevokedNotice(
                    revocation = revocation,
                    computerName = computer.name.trim().ifBlank { computer.id },
                    platform = computer.platform,
                    agentCount = context.assignedAgentCount,
                    commands = context.commands,
                    onCopy = context.onCopy,
                )
            }
            if (migrate) RaftComputerMigrateBlock(context)
            if (daemonAdminOnly) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RaftComputerEyebrow(stringResource(Res.string.settings_computers_connection))
                    RaftComputerHelp(stringResource(Res.string.settings_computers_connect_commands_admin_only))
                }
            }
            if (reconnect.reconnecting) {
                val version = reconnect.inFlight?.targetVersion.orEmpty()
                val status = context.commands?.status ?: RAFT_COMPUTER_STATUS_COMMAND
                val title = stringResource(Res.string.settings_computers_upgrade_status_reconnecting, version)
                // Admins get the command to check with; everyone else the status sentence alone.
                RaftBanner(
                    description =
                        if (context.canManage) {
                            stringResource(Res.string.settings_computers_upgrade_status_reconnecting_hint, status)
                        } else {
                            title
                        },
                    status = RaftBannerStatus.Info,
                    title = title.takeIf { context.canManage },
                )
            }
            if (bringOnline) RaftComputerBringOnlineBlock(context)
        }
    }
}

@Composable
private fun RaftComputerMigrateBlock(context: RaftComputerControlsContext) {
    val commands = context.commands ?: return
    val windows = context.platform == RaftComputerCommandPlatform.Windows
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftComputerEyebrow(
            stringResource(
                Res.string.settings_computers_migrate_to_computer,
                if (windows) stringResource(Res.string.settings_computers_windows_x64_suffix) else "",
            )
        )
        RaftComputerHelp(
            stringResource(
                Res.string.settings_computers_migrate_detail,
                if (windows) {
                    stringResource(Res.string.settings_computers_windows_powershell)
                } else {
                    stringResource(Res.string.settings_computers_mac_linux)
                },
            )
        )
        RaftComputerCommandLine(commands.install, context.onCopy, label = stringResource(Res.string.settings_computers_install_step))
        RaftComputerCommandLine(commands.setup, context.onCopy, label = stringResource(Res.string.settings_computers_setup_step))
    }
}

/** Web `computer-recovery-card`: an offline managed Computer's way back, admin-only. */
@Composable
private fun RaftComputerBringOnlineBlock(context: RaftComputerControlsContext) {
    val computer = context.computer
    val upgrade = context.upgrade
    val lastSeen = computer.lastHeartbeat?.let { raftRelativeTimestampLabel(it) }?.takeIf { it.isNotBlank() }
    var showSetup by remember(computer.id) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RaftComputerEyebrow(stringResource(Res.string.settings_computers_bring_online), RaftLucideIconName.Terminal)
        if (upgrade.reconnect.overdue) {
            RaftComputerProblem(
                stringResource(Res.string.settings_computers_upgrade_status_reconnect_overdue, upgrade.reconnect.inFlight?.targetVersion.orEmpty())
            )
        }
        if (!context.canManage) {
            val parenthetical = lastSeen?.let { stringResource(Res.string.settings_computers_last_seen_parenthetical, it).trim() }.orEmpty()
            RaftComputerHelp(stringResource(Res.string.settings_computers_offline_admin_only, parenthetical))
            return@Column
        }
        val commands = context.commands
        val status = commands?.status ?: RAFT_COMPUTER_STATUS_COMMAND
        upgrade.requestOutcome?.let { outcome ->
            val diskFull = upgrade.upgradeDiskFull
            RaftComputerProblem(
                text =
                    when {
                        outcome.state == "failed" && diskFull != null -> raftComputerUpgradeDiskFullText(diskFull)
                        outcome.state == "failed" ->
                            stringResource(Res.string.settings_computers_upgrade_status_failed, computer.computerVersion.orEmpty(), status)
                        else -> stringResource(Res.string.settings_computers_upgrade_status_no_response, status)
                    },
                modifier = Modifier.testTag("computer-upgrade-request-outcome"),
            )
        }
        if ((upgrade.requestOutcome != null && upgrade.upgradeDiskFull == null) || upgrade.reconnect.overdue) {
            Column(Modifier.testTag("computer-upgrade-failure-manual")) {
                RaftComputerHelp(stringResource(Res.string.settings_computers_upgrade_status_manual_fallback))
                RaftComputerManualInstall(context)
            }
        }
        if (commands != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftComputerHelp(stringResource(Res.string.settings_computers_bring_online_restart_detail))
                RaftComputerCommandLine(commands.restart, context.onCopy)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftComputerHelp(stringResource(Res.string.settings_computers_offline_diagnostics))
                RaftComputerCommandLine(commands.status, context.onCopy)
                RaftComputerCommandLine(commands.doctor, context.onCopy)
            }
        }
        if (lastSeen != null) RaftComputerHelp(raftComputerLastSeenSentence(lastSeen))
        if (commands != null) {
            RaftSeparator()
            RaftTextLink(
                text =
                    if (showSetup) {
                        stringResource(Res.string.settings_computers_hide_install_setup)
                    } else {
                        stringResource(Res.string.settings_computers_command_not_found_setup)
                    },
                onClick = { showSetup = !showSetup },
                style = RaftTheme.typography.footnote,
            )
            if (showSetup) {
                val windows = context.platform == RaftComputerCommandPlatform.Windows
                RaftComputerHelp(
                    stringResource(Res.string.settings_computers_install_setup_detail) +
                        if (windows) " " + stringResource(Res.string.settings_computers_windows_installer_x64_only) else ""
                )
                RaftComputerCommandLine(commands.install, context.onCopy, label = stringResource(Res.string.settings_computers_install_step))
                RaftComputerCommandLine(commands.setup, context.onCopy, label = stringResource(Res.string.settings_computers_setup_step))
            }
        }
    }
}

@Composable
private fun raftComputerLastSeenSentence(lastSeen: String): String = stringResource(Res.string.settings_computers_last_seen, lastSeen)

// endregion

// region Actions: Computer card and recovery guide

/**
 * Web `computer-service-actions`: a managed, online Computer's card. One status sentence and exactly
 * one next step (Restart, Upgrade, or the commands to run), then "verify from this computer's terminal".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RaftComputerServiceCard(context: RaftComputerControlsContext) {
    val computer = context.computer
    val upgrade = context.upgrade
    val card = upgrade.card
    val commands = context.commands
    val status = commands?.status ?: RAFT_COMPUTER_STATUS_COMMAND
    RaftCard(title = stringResource(Res.string.settings_computers_detail_computer)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val restart = context.restart?.takeIf { it.machineId == computer.id }
            if (restart != null) {
                RaftComputerRestartProgressLine(restart)
            } else {
                raftComputerCardSentence(card, upgrade.tier)?.let { RaftComputerHelp(it) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (card !is RaftComputerCardState.Upgrading) {
                        RaftButton(
                            text = stringResource(Res.string.settings_computers_restart),
                            onClick = context.onRestart,
                            leadingIcon = { RaftComputersIcon(RaftLucideIconName.RotateCcw) },
                        )
                    }
                    if (card is RaftComputerCardState.OneClick) {
                        // The one pink action on this page: the upgrade the computer is waiting for.
                        RaftButton(
                            text = stringResource(Res.string.settings_computers_upgrade_to_version, card.version),
                            onClick = { context.onUpgrade(card.version) },
                            variant = RaftButtonVariant.Primary,
                            leadingIcon = { RaftComputersIcon(RaftLucideIconName.Play) },
                        )
                    }
                    if (card is RaftComputerCardState.Upgrading) {
                        RaftButton(
                            text = stringResource(Res.string.settings_computers_upgrading),
                            onClick = {},
                            loading = true,
                            loadingLabel = stringResource(Res.string.settings_computers_upgrading),
                        )
                    }
                }
                upgrade.releaseNotes?.let { RaftComputerReleaseNotesLink(it) }
                val unknownUpgradeRefusal = card is RaftComputerCardState.OneClick && upgrade.refusal == RaftComputerUpgradeRefusal.Unknown
                val diskFull = upgrade.upgradeDiskFull
                val outcome =
                    when {
                        unknownUpgradeRefusal ->
                            upgrade.refusalMessage ?: stringResource(Res.string.settings_computers_upgrade_status_refused_unknown)
                        card !is RaftComputerCardState.Upgrading && card !is RaftComputerCardState.UpToDate && upgrade.requestOutcome != null ->
                            when {
                                upgrade.requestOutcome?.state == "failed" && diskFull != null ->
                                    raftComputerUpgradeDiskFullText(diskFull)
                                upgrade.requestOutcome?.state == "failed" ->
                                    stringResource(Res.string.settings_computers_upgrade_status_failed, computer.computerVersion.orEmpty(), status)
                                else ->
                                    stringResource(Res.string.settings_computers_upgrade_status_no_response, status)
                            }
                        else -> null
                    }
                if (outcome != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RaftComputerProblem(outcome, modifier = Modifier.testTag("computer-upgrade-request-outcome"))
                        if (unknownUpgradeRefusal && upgrade.refusalTraceId != null) {
                            RaftTraceIdNote(upgrade.refusalTraceId)
                        }
                    }
                }
                // Out of disk space (slock #16536): freeing space is the way past it; the install command would fail the same way.
                if (outcome != null && card is RaftComputerCardState.OneClick && diskFull == null) {
                    Column(Modifier.testTag("computer-upgrade-failure-manual")) {
                        RaftComputerHelp(stringResource(Res.string.settings_computers_upgrade_status_manual_fallback))
                        RaftComputerManualInstall(context)
                    }
                }
                if (card is RaftComputerCardState.ManualUpgrade && upgrade.tier is RaftComputerVersionTier.None) {
                    RaftComputerManualInstall(context)
                }
                // A system service: the install command, run between stopping and starting it (web #15243).
                if (card is RaftComputerCardState.SystemService) {
                    RaftComputerManualInstall(context)
                }
                val fresh = context.commands
                if (card is RaftComputerCardState.Commands && fresh != null) {
                    RaftComputerCommandLine(fresh.install, context.onCopy, label = stringResource(Res.string.settings_computers_upgrade_install_step))
                    RaftComputerCommandLine(
                        fresh.restartService,
                        context.onCopy,
                        label = stringResource(Res.string.settings_computers_upgrade_restart_step),
                    )
                }
            }
            if (commands != null) {
                RaftSeparator()
                RaftComputerEyebrow(stringResource(Res.string.settings_computers_verify_title), RaftLucideIconName.Terminal)
                RaftComputerHelp(stringResource(Res.string.settings_computers_verify_detail))
                RaftComputerCommandLine(commands.status, context.onCopy)
                RaftComputerCommandLine(commands.doctor, context.onCopy)
                RaftComputerHelp(stringResource(Res.string.settings_computers_web_buttons_not_responding))
                RaftComputerCommandLine(commands.restart, context.onCopy)
            }
        }
    }
}

/** The card's status sentence for [card] (web `statusSentence`); none when it is up to date (a normal state gets no label). */
@Composable
private fun raftComputerCardSentence(card: RaftComputerCardState, tier: RaftComputerVersionTier): String? =
    when (card) {
        RaftComputerCardState.Reinstall -> stringResource(Res.string.settings_computers_upgrade_status_reinstall)
        RaftComputerCardState.Reading -> stringResource(Res.string.settings_computers_upgrade_status_reading)
        RaftComputerCardState.CannotCheck -> stringResource(Res.string.settings_computers_upgrade_status_cannot_check)
        RaftComputerCardState.UpToDate -> null
        is RaftComputerCardState.Upgrading ->
            when {
                // Reconciler step 13 (slock #13506): the Computer first waits for this server's agents.
                card.waitingAgents == 1 -> stringResource(Res.string.settings_computers_upgrade_status_draining_one, card.waitingAgents, card.version)
                card.waitingAgents > 1 -> stringResource(Res.string.settings_computers_upgrade_status_draining_other, card.waitingAgents, card.version)
                else -> stringResource(Res.string.settings_computers_upgrade_status_in_progress, card.version)
            }
        is RaftComputerCardState.OneClick -> stringResource(Res.string.settings_computers_upgrade_status_available, card.version)
        is RaftComputerCardState.ManualUpgrade ->
            if (tier is RaftComputerVersionTier.None) {
                stringResource(Res.string.settings_computers_upgrade_status_manual, card.version)
            } else {
                // With the version notice up, its copy of the command is the one to use.
                stringResource(Res.string.settings_computers_upgrade_status_manual_above, card.version)
            }
        is RaftComputerCardState.SystemService -> stringResource(Res.string.settings_computers_upgrade_status_system_service, card.version)
        RaftComputerCardState.ManagedByDesktop -> stringResource(Res.string.settings_computers_upgrade_status_managed_by_desktop)
        is RaftComputerCardState.Commands ->
            if (card.refusedNotAllowed) {
                stringResource(Res.string.settings_computers_upgrade_status_refused_not_allowed)
            } else {
                stringResource(Res.string.settings_computers_upgrade_status_run_commands, card.version)
            }
    }

/** A restart in flight (spinner) or just finished (restarted / why it failed). */
@Composable
internal fun RaftComputerRestartProgressLine(restart: SettingsComputerRestartProgress) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!restart.done) {
                RaftSpinner(size = RaftSpinnerSize.Sm)
                RaftText(
                    stringResource(Res.string.settings_computers_restarting),
                    style = RaftTheme.typography.monoMeta,
                    color = RaftTheme.colors.foregroundMuted,
                )
            } else {
                val error = restart.errorCode
                RaftComputersIcon(if (error != null) RaftLucideIconName.TriangleAlert else RaftLucideIconName.CircleCheck, size = 14.dp)
                RaftText(
                    if (error == null) stringResource(Res.string.settings_computers_restarted) else raftComputerRestartErrorText(restart),
                    style = RaftTheme.typography.monoMeta,
                    color = if (error != null) RaftTheme.colors.warningStrong else RaftTheme.colors.foregroundMuted,
                )
            }
        }
        if (restart.failed && restart.traceId != null) {
            RaftTraceIdNote(restart.traceId)
        }
    }
}

/**
 * Web `handleComputerRestart` / `completeComputerRestart` copy: the route's refusal (no request id
 * yet) surfaces scrubbed Tier 3 server refusal words or reads as "couldn't request", the Computer's
 * own `restart_failed` as "Restart failed", any other Computer error as it reported it.
 */
@Composable
private fun raftComputerRestartErrorText(restart: SettingsComputerRestartProgress): String =
    when (val code = restart.errorCode) {
        COMPUTER_RESTART_TIMED_OUT -> stringResource(Res.string.settings_computers_restart_timed_out)
        "computer_offline" -> stringResource(Res.string.settings_computers_restart_computer_offline)
        "restart_failed", null -> stringResource(Res.string.settings_computers_restart_failed)
        else ->
            if (restart.requestId == null) {
                computerControlRefusalServerMessageOrNull(
                    code = code,
                    serverMessage = restart.serverMessage,
                    traceId = restart.traceId,
                )
                    ?: stringResource(Res.string.settings_computers_restart_request_failed)
            } else {
                code.orEmpty()
            }
    }

/**
 * Web `computer-recovery-guide`: restart, fresh install, restart after install. Collapsed while the
 * Computer is online, open while it is offline, until the user toggles it (for this machine and state).
 */
@Composable
internal fun RaftComputerRecoveryGuideCard(context: RaftComputerControlsContext) {
    val commands = context.commands ?: return
    val fresh = context.commands ?: return
    val computer = context.computer
    var disclosure by remember(computer.id, computer.online) { mutableStateOf<Boolean?>(null) }
    val open = disclosure ?: !computer.online
    val windows = context.platform == RaftComputerCommandPlatform.Windows
    RaftCard(
        title = stringResource(Res.string.settings_computers_recovery_guide),
        leading = { RaftComputersIcon(RaftLucideIconName.Terminal) },
        trailing = {
            RaftIconButton(
                onClick = { disclosure = !open },
                tooltip =
                    if (open) {
                        stringResource(Res.string.settings_computers_recovery_guide_hide)
                    } else {
                        stringResource(Res.string.settings_computers_recovery_guide_show)
                    },
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Md,
            ) {
                RaftComputersIcon(if (open) RaftLucideIconName.ChevronDown else RaftLucideIconName.ChevronRight)
            }
        },
        content =
            if (open) {
                {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        RaftComputerHelp(stringResource(Res.string.settings_computers_recovery_guide_detail))
                        RaftComputerRecoveryStep(
                            label = stringResource(Res.string.settings_computers_recovery_restart_step),
                            detail = stringResource(Res.string.settings_computers_recovery_restart_step_detail),
                            command = commands.restart,
                            onCopy = context.onCopy,
                        )
                        RaftComputerRecoveryStep(
                            label =
                                stringResource(
                                    Res.string.settings_computers_recovery_fresh_install_step,
                                    if (windows) stringResource(Res.string.settings_computers_windows_x64_suffix) else "",
                                ),
                            detail = stringResource(Res.string.settings_computers_recovery_fresh_install_detail),
                            command = fresh.install,
                            onCopy = context.onCopy,
                        )
                        RaftComputerRecoveryStep(
                            label = stringResource(Res.string.settings_computers_recovery_restart_after_install_step),
                            detail = stringResource(Res.string.settings_computers_recovery_restart_after_install_detail),
                            command = fresh.restartService,
                            onCopy = context.onCopy,
                        )
                    }
                }
            } else {
                null
            },
    )
}

@Composable
private fun RaftComputerRecoveryStep(label: String, detail: String, command: String, onCopy: (String) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column {
            RaftComputerStepLabel(label)
            RaftComputerHelp(detail)
        }
        RaftComputerCommandLine(command, onCopy)
    }
}

// endregion
