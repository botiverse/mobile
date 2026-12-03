package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.RuntimeInstallResult
import build.raft.app.data.ServerRuntimeCatalog
import build.raft.app.data.observeRuntimeCatalogDisplayName
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCodeBlock
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftPreviewCard
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.rememberRaftPreviewCardState
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/*
 * Upgrade on a runtime's card and Install on a not-installed runtime chip (web RuntimeUpgradeButton,
 * RuntimeUpgradeOutcome, MachineRuntimeChips' InstallCard, RuntimeInstallDialog, RuntimeInstallOutcome
 * at botiverse/slock #15117 / #15214), and the card's update-check line (#15429 RuntimeUsageSurface).
 * State and copy: ComputerRuntimeOperations.kt.
 */

/**
 * [copy] with each version in mono. Each version stands in as its own private-use character while the
 * sentence is formatted, so a translation may place them in any order.
 */
@Composable
internal fun computerRuntimeUpdateCheckText(copy: ComputerRuntimeUpdateCheckCopy): AnnotatedString {
    val slots = copy.args.indices.map { (ComputerRuntimeVersionSlot + it).toString() }
    val sentence = stringResource(copy.message, *slots.toTypedArray())
    val mono = RaftTheme.typography.monoMeta.toSpanStyle()
    return remember(sentence, copy.args, mono) {
        buildAnnotatedString {
            sentence.forEach { char ->
                val index = char - ComputerRuntimeVersionSlot
                if (index in copy.args.indices) withStyle(mono) { append(copy.args[index]) } else append(char)
            }
        }
    }
}

/** U+E000, the first private-use character: the first version's stand-in while the sentence is formatted. */
private const val ComputerRuntimeVersionSlot = '\uE000'

/**
 * What the last Upgrade or Install learned, one plain sentence (web `RuntimeUpgradeOutcome` /
 * `RuntimeInstallOutcome`); nothing when there is no [copy]. Ink once it helped, orange-strong when
 * the person has something to do; a failed request's trace id under it.
 */
@Composable
internal fun ComputerRuntimeOperationOutcome(copy: ComputerRuntimeOperationCopy?, runtimeName: String, modifier: Modifier = Modifier) {
    if (copy == null) return
    Column(modifier.fillMaxWidth().testTag(COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RaftText(
            copy.serverMessage ?: stringResource(copy.message, runtimeName, *copy.args.toTypedArray()),
            style = RaftTheme.typography.caption,
            color = if (copy.success) RaftTheme.colors.foreground else RaftTheme.colors.warningStrong,
        )
        if (copy.traceId != null) RaftTraceIdNote(copy.traceId)
    }
}

/**
 * Install on one Computer for the Computer page's runtime chips (web MachineRuntimeChips): reads the
 * Computer's runtime-auth view only when [readNow] (the not-installed chips are shown, to a person
 * who may see its runtimes). Null when the page has no store, owner or server.
 */
@Composable
internal fun rememberComputerRuntimeInstallController(
    access: MembersRuntimeAccountUsageAccess?,
    machineId: String,
    readNow: Boolean,
): ComputerRuntimeInstallController? {
    val owner = access?.owner
    val serverId = access?.serverId?.trim()?.takeIf { it.isNotEmpty() }
    // Only where the page acts on the Computer's runtimes (its sign-in host): the Computer page.
    val host = access?.auth
    val scope = rememberCoroutineScope()
    val controller =
        remember(owner, serverId, machineId, access?.store, host) {
            if (owner == null || serverId == null || host == null || machineId.isBlank()) {
                null
            } else {
                ComputerRuntimeInstallController(
                    ops = StoreComputerRuntimeInstallOps(access.store, owner, serverId, machineId),
                    scope = scope,
                    log = access.log,
                    onIdentityChanged = access.onIdentityChanged,
                )
            }
        }
    LaunchedEffect(controller, readNow) { if (readNow) controller?.read() }
    return controller
}

/**
 * A not-installed runtime the Computer can install from here (web `InstallCard` in a muted chip's
 * popover): the chip is a button (web `PopoverTrigger openOnHover`) that opens a small card that
 * says so and offers Install, which first shows what would run. A mouse resting on it opens the card
 * too and clicking pins it; a finger's tap opens a bottom sheet (`RaftSheet`). No long-press copy:
 * the chip's one gesture is to open the card or sheet (web: the chip copies nothing). The action is
 * an ink-border button, busy while the plan is read or the installer runs; another runtime's chip
 * is disabled meanwhile.
 */
@Composable
internal fun ComputerRuntimeInstallChip(
    label: String,
    raftRuntimeId: String,
    runtimeName: String,
    installAs: RuntimeAuthRuntime,
    controller: ComputerRuntimeInstallController,
) {
    val state = controller.state
    val mine = state is ComputerRuntimeInstallState.ForRuntime && state.runtime == installAs
    val busy = controller.busy
    val running = mine && state is ComputerRuntimeInstallState.Running
    val buttonLabel = stringResource(if (running) Res.string.settings_computers_runtime_install_running else Res.string.settings_computers_runtime_install_action)
    val cardState = rememberRaftPreviewCardState()
    var sheetOpen by remember(controller, installAs) { mutableStateOf(false) }
    LaunchedEffect(mine, state) {
        if (mine && (state is ComputerRuntimeInstallState.Confirm || state is ComputerRuntimeInstallState.Manual)) {
            sheetOpen = false
        }
    }
    val mouseFirst = RaftTheme.pointerInput == RaftPointerInput.Fine
    RaftPreviewCard(
        card = {
            Column(Modifier.padding(16.dp).width(268.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RaftText(
                    stringResource(Res.string.settings_computers_runtime_install_not_installed, runtimeName),
                    style = RaftTheme.typography.callout,
                    color = RaftTheme.colors.foregroundMuted,
                )
                RaftButton(
                    text = buttonLabel,
                    onClick = {
                        cardState.dismiss()
                        controller.start(installAs, raftRuntimeId, runtimeName)
                    },
                    modifier = Modifier.testTag("$COMPUTER_RUNTIME_INSTALL_TAG-$raftRuntimeId"),
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    enabled = !busy || mine,
                    loading = busy && mine,
                    loadingLabel = buttonLabel,
                )
            }
        },
        state = cardState,
        pinOnClick = true,
        trigger = {
            RaftBadge(
                text = label,
                modifier = Modifier.testTag("$COMPUTER_RUNTIME_INSTALL_CHIP_TAG-$raftRuntimeId"),
                appearance = RaftBadgeAppearance.Soft,
                variant = RaftBadgeVariant.Muted,
                onClick = {
                    if (cardState.isMouseClick(noPointer = mouseFirst)) {
                        cardState.pin()
                    } else {
                        cardState.dismiss()
                        sheetOpen = true
                    }
                },
            )
        },
    )
    if (sheetOpen) {
        val closeSheet = { sheetOpen = false }
        RaftSheet(
            onDismissRequest = closeSheet,
            title = runtimeName,
            modifier = Modifier.testTag("$COMPUTER_RUNTIME_INSTALL_SHEET_TAG-$raftRuntimeId"),
            actions = {
                RaftButton(
                    text = buttonLabel,
                    onClick = {
                        closeSheet()
                        controller.start(installAs, raftRuntimeId, runtimeName)
                    },
                    modifier = Modifier.fillMaxWidth().testTag("$COMPUTER_RUNTIME_INSTALL_TAG-$raftRuntimeId"),
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Lg,
                    enabled = !busy || mine,
                    loading = busy && mine,
                    loadingLabel = buttonLabel,
                )
                RaftButton(
                    text = stringResource(Res.string.common_close),
                    onClick = closeSheet,
                    modifier = Modifier.fillMaxWidth(),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                )
            },
            content = {
                RaftText(
                    stringResource(Res.string.settings_computers_runtime_install_not_installed, runtimeName),
                    style = RaftTheme.typography.callout,
                    color = RaftTheme.colors.foregroundMuted,
                )
            },
        )
    }
}

/**
 * Under the runtime chips: "Installing … This can take a few minutes." while the installer runs, then
 * the outcome (web `RuntimeInstallOutcome`); and the confirm or manual steps while one is open.
 */
@Composable
internal fun ComputerRuntimeInstallStatus(controller: ComputerRuntimeInstallController, computerName: String?, openUrl: (String) -> Unit) {
    val resolvedComputerName = computerName?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.settings_computers_runtime_auth_this_computer)
    when (val state = controller.state) {
        is ComputerRuntimeInstallState.Running ->
            RaftText(
                stringResource(Res.string.settings_computers_runtime_install_running_status, state.runtimeName),
                modifier = Modifier.fillMaxWidth().testTag(COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG),
                style = RaftTheme.typography.caption,
                color = RaftTheme.colors.foreground,
            )
        is ComputerRuntimeInstallState.Confirm, is ComputerRuntimeInstallState.Manual ->
            ComputerRuntimeInstallDialog(
                state = state as ComputerRuntimeInstallState.ForRuntime,
                computerName = resolvedComputerName,
                onConfirm = controller::confirm,
                onClose = controller::cancel,
                openUrl = openUrl,
            )
        is ComputerRuntimeInstallState.ForRuntime ->
            ComputerRuntimeInstallOutcome(
                state = state,
                computerName = resolvedComputerName,
                openUrl = openUrl,
            )
        ComputerRuntimeInstallState.Idle -> Unit
    }
}

/**
 * Web `MachineRuntimeChips`'s broken-upgrade warnings (botiverse/slock #18017): keeps showing
 * reinstall guidance under the Computer's runtime chips when a post-failure rescan removes a
 * broken runtime from [detectedRuntimeIds] and unmounts its hover card / sheet. Clears
 * automatically once the runtime returns in [detectedRuntimeIds] or recovers in the store.
 */
@Composable
internal fun ComputerRuntimeBrokenUpgradeOutcomes(
    access: MembersRuntimeAccountUsageAccess?,
    machineId: String,
    detectedRuntimeIds: List<String>,
    runtimeCatalog: ServerRuntimeCatalog = BundledRuntimeCatalog,
    modifier: Modifier = Modifier,
) {
    val owner = access?.owner ?: return
    val serverId = access.serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
    if (machineId.isBlank()) return
    val brokenUpgrades by
        remember(access.store, owner, serverId, machineId) {
            access.store.observeBrokenUpgrades(owner, serverId, machineId)
        }.collectAsState(initial = access.store.brokenUpgradesOf(owner, serverId, machineId))
    val missingBroken =
        missingBrokenRuntimeUpgrades(
            brokenUpgrades = brokenUpgrades,
            detectedRuntimeIds = detectedRuntimeIds,
        )
    if (missingBroken.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        missingBroken.forEach { entry ->
            val raftRuntimeId = entry.runtime.defaultRaftRuntimeId
            val runtimeName =
                runtimeCatalog.entry(raftRuntimeId)?.displayName
                    ?: observeRuntimeCatalogDisplayName(raftRuntimeId, serverId)
            ComputerRuntimeOperationOutcome(
                copy = computerRuntimeUpgradeCopy(ComputerRuntimeUpgradeState.Done(entry.result)),
                runtimeName = runtimeName,
            )
        }
    }
}

/**
 * Web `RuntimeInstallOutcome`: one plain sentence per outcome; for a failed install, shows the
 * installer's redacted last lines (`outputTail`, botiverse/slock #17305) when sent, followed by
 * the confirmed plan's manual install steps and vendor documentation link (botiverse/slock #17185).
 */
@Composable
internal fun ComputerRuntimeInstallOutcome(
    state: ComputerRuntimeInstallState.ForRuntime,
    modifier: Modifier = Modifier,
    computerName: String = stringResource(Res.string.settings_computers_runtime_auth_this_computer),
    openUrl: (String) -> Unit = {},
) {
    val copy = computerRuntimeInstallCopy(state) ?: return
    val done = state as? ComputerRuntimeInstallState.Done
    val failed = done?.result as? RuntimeInstallResult.Failed
    val outputTail = failed?.outputTail?.trim()?.takeIf { it.isNotEmpty() }
    val manual = if (failed != null) done?.plan?.takeIf { it.steps.isNotEmpty() } else null
    if (outputTail == null && manual == null) {
        ComputerRuntimeOperationOutcome(copy, runtimeName = state.runtimeName, modifier = modifier)
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ComputerRuntimeOperationOutcome(copy, runtimeName = state.runtimeName)
        if (outputTail != null) {
            ComputerRuntimeInstallOutputTail(outputTail)
        }
        if (manual != null) {
            ComputerRuntimeInstallFailedManualSteps(
                computerName = computerName,
                steps = manual.steps,
                source = manual.source,
                openUrl = openUrl,
            )
        }
    }
}

/**
 * Redacted last lines of a failed runtime install (web `RuntimeInstallOutcome`
 * `runtime-install-failed-output`, botiverse/slock #17305): localized label above a bounded
 * vertically-scrollable monospace code block.
 */
@Composable
internal fun ComputerRuntimeInstallOutputTail(
    outputTail: String,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Control)
    Column(
        modifier.fillMaxWidth().testTag(COMPUTER_RUNTIME_INSTALL_OUTPUT_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftText(
            stringResource(Res.string.settings_computers_runtime_install_failed_output_tail),
            style = RaftTheme.typography.caption,
            color = colors.foreground,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .clip(shape)
                    .background(colors.layerCode, shape)
                    .border(RaftStroke.Hairline, colors.lineHairline, shape)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            RaftText(
                text = outputTail,
                modifier = Modifier.fillMaxWidth().testTag(COMPUTER_RUNTIME_INSTALL_OUTPUT_TAIL_TAG),
                style = RaftTheme.typography.monoCode.copy(lineBreak = LineBreak.Simple),
                color = colors.foreground,
            )
        }
    }
}

/**
 * Manual install steps shown under a failed runtime install (web `RuntimeInstallOutcome`
 * `runtime-install-failed-manual`, botiverse/slock #17185): localized guidance naming the Computer,
 * the confirmed plan's commands in a monospace code block, and the vendor documentation link.
 */
@Composable
internal fun ComputerRuntimeInstallFailedManualSteps(
    computerName: String,
    steps: List<String>,
    source: String?,
    openUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().testTag(COMPUTER_RUNTIME_INSTALL_MANUAL_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftText(
            stringResource(Res.string.settings_computers_runtime_install_failed_manual, computerName),
            style = RaftTheme.typography.caption,
            color = RaftTheme.colors.foreground,
        )
        ComputerRuntimeInstallSteps(
            steps = steps,
            source = source,
            openUrl = openUrl,
            stepsTestTag = COMPUTER_RUNTIME_INSTALL_FAILED_STEPS_TAG,
            sourceTestTag = COMPUTER_RUNTIME_INSTALL_FAILED_SOURCE_TAG,
        )
    }
}

/**
 * Web `RuntimeInstallSteps` (botiverse/slock #17185): the plan's commands in [RaftCodeBlock] and
 * the vendor's documentation link, shared by the confirm/manual dialog and a failed install's
 * manual steps.
 */
@Composable
private fun ComputerRuntimeInstallSteps(
    steps: List<String>,
    source: String?,
    openUrl: (String) -> Unit,
    stepsTestTag: String,
    sourceTestTag: String,
) {
    RaftCodeBlock(text = steps.joinToString("\n"), modifier = Modifier.testTag(stepsTestTag))
    val link = source?.takeIf { it.isNotBlank() }
    if (link != null) {
        RaftTextLink(
            text = stringResource(Res.string.settings_computers_runtime_install_source),
            onClick = { openUrl(link) },
            modifier = Modifier.testTag(sourceTestTag),
            variant = RaftTextLinkVariant.Strong,
            style = RaftTheme.typography.footnote,
            leavesRaft = true,
        )
    }
}

/**
 * Web `RuntimeInstallDialog`: before anything runs, the person reads the exact commands the Computer
 * would run (OAR's plan, as the vendor documents them) and the vendor's page, then presses Install
 * (pink: it does a thing) or Cancel. Where OAR will not run them here, the same steps are shown for
 * the person to run on the Computer themselves, with Close only.
 */
@Composable
internal fun ComputerRuntimeInstallDialog(
    state: ComputerRuntimeInstallState.ForRuntime,
    computerName: String,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
    /** Opens the vendor's page in the browser. */
    openUrl: (String) -> Unit,
) {
    val manual = state as? ComputerRuntimeInstallState.Manual
    val plan = (state as? ComputerRuntimeInstallState.Confirm)?.plan
    val steps = manual?.plan?.steps ?: plan?.steps ?: return
    val source = manual?.plan?.source ?: plan?.source
    val runtime = state.runtimeName
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    RaftComputersTheme {
        RaftDialog(
            onDismissRequest = onClose,
            title =
                stringResource(
                    if (manual != null) Res.string.settings_computers_runtime_install_manual_title else Res.string.settings_computers_runtime_install_confirm_title,
                    runtime,
                ),
            modifier = Modifier.testTag(COMPUTER_RUNTIME_INSTALL_DIALOG_TAG),
            size = RaftDialogSize.Sm,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                if (manual != null) {
                    RaftButton(
                        stringResource(Res.string.settings_computers_runtime_install_manual_close),
                        onClick = onClose,
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Lg,
                    )
                } else {
                    RaftButton(stringResource(Res.string.common_cancel), onClick = onClose, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Lg)
                    RaftButton(
                        stringResource(Res.string.settings_computers_runtime_install_action),
                        onClick = onConfirm,
                        modifier = Modifier.testTag(COMPUTER_RUNTIME_INSTALL_CONFIRM_TAG),
                        variant = RaftButtonVariant.Primary,
                        size = RaftButtonSize.Lg,
                    )
                }
            },
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RaftText(
                    if (manual != null) {
                        stringResource(computerRuntimeInstallUnsupportedCopy(manual.plan.reason), runtime)
                    } else {
                        stringResource(Res.string.settings_computers_runtime_install_confirm_description, runtime, computerName)
                    },
                    style = typography.subhead,
                    color = colors.foregroundMuted,
                )
                manual?.plan?.detail?.let { RaftText(it, style = typography.subhead, color = colors.foregroundMuted) }
                if (manual != null) {
                    RaftText(
                        stringResource(Res.string.settings_computers_runtime_install_manual_steps, computerName),
                        style = typography.subhead,
                        color = colors.foreground,
                    )
                }
                ComputerRuntimeInstallSteps(
                    steps = steps,
                    source = source,
                    openUrl = openUrl,
                    stepsTestTag = COMPUTER_RUNTIME_INSTALL_STEPS_TAG,
                    sourceTestTag = COMPUTER_RUNTIME_INSTALL_SOURCE_TAG,
                )
            }
        }
    }
}

internal const val COMPUTER_RUNTIME_UPGRADE_TAG = "runtime-upgrade-action"
internal const val COMPUTER_RUNTIME_UPDATE_CHECK_TAG = "runtime-update-check"
internal const val COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG = "runtime-operation-outcome"
internal const val COMPUTER_RUNTIME_INSTALL_TAG = "machine-runtime-install"
internal const val COMPUTER_RUNTIME_INSTALL_CHIP_TAG = "machine-runtime-install-chip"
internal const val COMPUTER_RUNTIME_INSTALL_SHEET_TAG = "machine-runtime-install-sheet"
internal const val COMPUTER_RUNTIME_INSTALL_DIALOG_TAG = "runtime-install-dialog"
internal const val COMPUTER_RUNTIME_INSTALL_CONFIRM_TAG = "runtime-install-confirm"
internal const val COMPUTER_RUNTIME_INSTALL_STEPS_TAG = "runtime-install-steps"
internal const val COMPUTER_RUNTIME_INSTALL_SOURCE_TAG = "runtime-install-source"
internal const val COMPUTER_RUNTIME_INSTALL_OUTPUT_TAG = "runtime-install-failed-output"
internal const val COMPUTER_RUNTIME_INSTALL_OUTPUT_TAIL_TAG = "runtime-install-failed-output-tail"
internal const val COMPUTER_RUNTIME_INSTALL_MANUAL_TAG = "runtime-install-failed-manual"
internal const val COMPUTER_RUNTIME_INSTALL_FAILED_STEPS_TAG = "runtime-install-failed-steps"
internal const val COMPUTER_RUNTIME_INSTALL_FAILED_SOURCE_TAG = "runtime-install-failed-source"
