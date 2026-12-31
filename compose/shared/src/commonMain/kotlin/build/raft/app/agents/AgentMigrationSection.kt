package build.raft.app

import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.raftMineFirst
import build.raft.app.resources.*
import build.raft.app.settings.settingsBillingOffersUpgrade
import build.raft.app.thread.icon
import build.raft.app.format.RaftFormat
import build.raft.app.format.RaftFormatLocale
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.key
import build.raft.designsystem.components.RaftDescriptionListDirection
import build.raft.designsystem.components.RaftListRowGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.components.RaftProBadge
import build.raft.app.components.RaftProUpgradeDialog
import build.raft.app.components.raftProMigrationGateCopy
import build.raft.app.data.AGENT_MIGRATION_STEP_COUNT
import build.raft.app.data.AgentMigrationActionError
import build.raft.app.data.AgentMigrationEffect
import build.raft.app.data.AgentMigrationEnding
import build.raft.app.data.AgentMigrationErrorCodes
import build.raft.app.data.AgentMigrationHostedImportSummary
import build.raft.app.data.AgentMigrationIntent
import build.raft.app.data.AgentMigrationLeaveOutCandidate
import build.raft.app.data.AgentMigrationNotice
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.AgentMigrationTarget
import build.raft.app.data.AgentMigrationTargetSort
import build.raft.app.data.ComputerSizeStatus
import build.raft.app.data.HOSTED_ARRIVAL_ATTENTION_REASONS
import build.raft.app.data.KeyValueAgentMigrationTargetPreferenceRepository
import build.raft.app.data.MigrationErrorContext
import build.raft.app.data.MigrationFailureComputers
import build.raft.app.data.migrationFailurePresentation
import build.raft.app.data.migrationLeaveOutCandidates
import build.raft.app.data.RaftProGateDecision
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.canCancel
import build.raft.app.data.cannotRespondReason
import build.raft.app.data.endedComputerMigration
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.isAborted
import build.raft.app.data.isActive
import build.raft.app.data.isCancelRequested
import build.raft.app.data.isCanceled
import build.raft.app.data.isCompleted
import build.raft.app.data.isDismissed
import build.raft.app.data.isFailed
import build.raft.app.data.isHosted
import build.raft.app.data.isHostedReviewPending
import build.raft.app.data.needsAttention
import build.raft.app.data.progressStep
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftDescriptionList
import build.raft.designsystem.components.RaftDescriptionListScope
import build.raft.designsystem.components.RaftDescriptionValue
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftStep
import build.raft.designsystem.components.RaftStepStatus
import build.raft.designsystem.components.RaftSteps
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.delay
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier

/** Everything the section needs besides the store state; built by the detail page. */
internal class AgentMigrationSectionInputs(
    val sourceMachineId: String?,
    val computers: List<AgentMigrationComputer>,
    /** The server's `agent_migration_hosted_v0` gate: offer the cloud as a target. */
    val hostedAvailable: Boolean,
    val proGate: RaftProGateDecision,
    /** Billing is still loading: the entry waits instead of guessing (web `billingChecking`). */
    val proGateChecking: Boolean,
    val onIntent: (AgentMigrationIntent) -> Unit,
    val onOpenBilling: () -> Unit,
    val onCopy: (String) -> Unit,
    val formatTimestamp: (String) -> String?,
    /** A watched move ended with the agent elsewhere: reload the agent (web re-reads agents). */
    val onAgentPlacementChanged: () -> Unit,
    /** The agent's runtime: each target's quota line reads that runtime's account there. */
    val agentRuntime: String? = null,
    /**
     * Web AgentMigrationSection `placesWithoutSource` (botiverse/slock #13575): the agent's Computer
     * lost its access (`blockedReason` `computer_access_revoked`), so nothing can be brought over.
     * The same Move places it on the target: no Pro gate, no cloud, a fresh session there.
     */
    val placesWithoutSource: Boolean = false,
    /** The agent as its page names it (web `agent.displayName || agent.name`), for the drain and retry lines. */
    val agentName: String = "",
    /** The viewer, to say a retry was started "on your behalf" (web `useAuthStore` user id). */
    val viewerUserId: String? = null,
    /** The viewer's clock for a wire time (web `formatClock`); null when it cannot be read. */
    val formatClock: (String) -> String? = { null },
    val nowMillis: () -> Long = ::defaultNowMillis,
    /** The agents on each target, for its details' Agents section; null shows only how many. */
    val computerAgents: AgentMigrationComputerAgents? = null,
    /** The server's migration log, opened on this agent (owners and admins); null shows no link. */
    val onOpenMigrationLog: (() -> Unit)? = null,
    /** Info toast for non-blocking notices such as an unverified target preflight (slock #16567). */
    val onInfoToast: ((String) -> Unit)? = null,
    /** Opens a target computer's detail page from the Move dialog's info card title link; null renders plain text. */
    val onOpenComputer: ((String) -> Unit)? = null,
    /** Host page visibility resume tick so returning from a Computer detail page reopens the Move dialog. */
    val pageVisibleTick: Int = 0,
) {
    /** Web `hostedAvailable && !placesWithoutSource`: a move to the cloud uploads from a source. */
    val offersHosted: Boolean
        get() = hostedAvailable && !placesWithoutSource
}

internal object AgentMigrationSectionTestTags {
    /** Web `agent-migration-place-note`. */
    const val PlaceNote = "agent-migration-place-note"

    /** Web `agent-migration-log-link`. */
    const val LogLink = "agent-migration-log-link"

    /** Web `agent-last-migration-dismiss`. */
    const val Dismiss = "agent-last-migration-dismiss"

    /** Warning banner when a completed move's agent cannot respond on the target (slock #16567). */
    const val CannotRespondBanner = "agent-migration-cannot-respond-banner"

    /** Warning banner naming running Workers in the Move dialog (slock #17536, web `agent-migration-running-workers`). */
    const val RunningWorkersBanner = "agent-migration-running-workers"

    /** Inline progress beside the running step title (`43%` or `1.2 GiB`, slock #19914, web `agent-migration-step-progress`). */
    const val StepProgress = "agent-migration-step-progress"
}

/** The target option for the cloud; never a machine id (web `HOSTED_TARGET_CHOICE`). */
internal const val HOSTED_TARGET_CHOICE = "__cloud__"

/**
 * Tracks a Move Agent dialog that stepped aside while the user opened a target Computer's detail
 * page from the info card's title link (slock#19332): returning to the active profile reopens the
 * dialog with [pendingTarget] still selected and clears the pending return so a subsequent revisit
 * never reopens it.
 */
internal data class AgentMigrationComputerReturnState(
    val pendingTarget: String? = null,
    val pending: Boolean = false,
    val sawInactiveSinceOpen: Boolean = false,
    val openPageVisibleTick: Int = 0,
) {
    fun onOpenComputer(selectedTarget: String?, pageVisibleTick: Int): AgentMigrationComputerReturnState =
        AgentMigrationComputerReturnState(
            pendingTarget = selectedTarget,
            pending = true,
            sawInactiveSinceOpen = false,
            openPageVisibleTick = pageVisibleTick,
        )

    fun onHostState(
        pageActive: Boolean,
        pageVisibleTick: Int,
    ): Pair<AgentMigrationComputerReturnState, Boolean> {
        if (!pending) return this to false
        if (!pageActive) {
            val updated = if (sawInactiveSinceOpen) this else copy(sawInactiveSinceOpen = true)
            return updated to false
        }
        val returned = sawInactiveSinceOpen || pageVisibleTick > openPageVisibleTick
        return if (returned) AgentMigrationComputerReturnState() to true else this to false
    }
}

/** Web profile section: `Separator`, then `px-5 py-4`. */
private val AgentMigrationSectionPaddingX = 20.dp
private val AgentMigrationSectionPaddingY = 16.dp

/** Web `mt-3` between the section's blocks, `gap-3` inside the progress panel. */
private val AgentMigrationBlockGap = 12.dp

/**
 * Handle allowing the grouped Agent Profile v2 Actions group (`Move to another computer`) to open
 * the same migration dialog owned by [AgentMigrationSection] inside the Computer accordion panel
 * (web `AgentMigrationSectionHandle`, slock #19389). Returns false when the section cannot offer
 * Move right now (move in flight or billing still loading), so the caller expands Computer instead.
 */
internal class AgentMigrationSectionController {
    internal var openHandler: (() -> Boolean)? = null

    fun open(): Boolean = openHandler?.invoke() ?: false
}

/**
 * Web `AgentMigrationSection`: move the agent to another computer or to the
 * cloud, follow the move, cancel it, and confirm the cloud review. A Pro
 * feature: the title carries the Pro tag and, on a plan without it, the
 * entry opens the upgrade sheet instead of the start dialog. Draws its own
 * full-width separator above, as every profile section.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentMigrationSection(
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    modifier: Modifier = Modifier,
    /** The section's own `py-4` bottom; a host list that already spaces its items passes 0. */
    bottomPadding: Dp = AgentMigrationSectionPaddingY,
    /** True inside the grouped profile's expanding Computer panel (slock #19389/#19395): no heading, inset small Move button. */
    inPanel: Boolean = false,
    /** False when kept mounted under a collapsed Computer panel so its dialogs and [controller] stay alive. */
    visible: Boolean = true,
    /** Optional handle for triggering the start dialog from the grouped profile's Actions row. */
    controller: AgentMigrationSectionController? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val notice = state.notice?.takeUnless { it.isDismissed() }
    val ended = notice?.endedComputerMigration()
    val active = notice?.isActive == true
    val retryOnTarget = ended == AgentMigrationEnding.Failed && notice.flippedAt == null
    var startDialogTarget by remember(state.agentId) { mutableStateOf<String?>(null) }
    var showStartDialog by remember(state.agentId) { mutableStateOf(false) }
    var computerReturn by remember(state.agentId) { mutableStateOf(AgentMigrationComputerReturnState()) }
    var showUpgrade by remember { mutableStateOf(false) }
    var showCancel by remember { mutableStateOf(false) }
    val pageActive = LocalRaftPageActive.current

    // Where the app offers upgrades the upgrade dialog says it all (web AgentMigrationSection opens
    // UpgradeDialog `agent_migration`); iOS keeps the plain prompt with "View your plan".
    fun askToUpgrade() {
        if (settingsBillingOffersUpgrade()) inputs.onOpenBilling() else showUpgrade = true
    }

    fun openStart(target: String?) {
        // Web `requiresUpgrade = !placesWithoutSource && ...`: placing is not a Pro migration.
        if (!inputs.placesWithoutSource && inputs.proGate == RaftProGateDecision.UpgradeRequired) {
            askToUpgrade()
            return
        }
        inputs.onIntent(AgentMigrationIntent.ClearStartError)
        startDialogTarget = target
        showStartDialog = true
    }

    if (controller != null) {
        val canOpenNow = !active && state.loaded && (inputs.placesWithoutSource || !inputs.proGateChecking)
        controller.openHandler = {
            if (canOpenNow) {
                openStart(null)
                true
            } else {
                false
            }
        }
    }

    LaunchedEffect(computerReturn.pending, pageActive, inputs.pageVisibleTick, active) {
        val (next, shouldReopen) =
            computerReturn.onHostState(
                pageActive = pageActive,
                pageVisibleTick = inputs.pageVisibleTick,
            )
        if (next != computerReturn) {
            val target = computerReturn.pendingTarget
            computerReturn = next
            if (shouldReopen && !active && !showStartDialog) {
                openStart(target)
            }
        }
    }

    if (visible) {
        val showCancelDialog = {
            inputs.onIntent(AgentMigrationIntent.ClearCancelError)
            showCancel = true
        }
        Column(modifier = modifier.fillMaxWidth()) {
            if (!inPanel) {
                RaftSeparator()
            }
            Column(
                modifier =
                    if (inPanel) {
                        Modifier.fillMaxWidth().padding(top = AgentMigrationBlockGap)
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = AgentMigrationSectionPaddingX,
                                end = AgentMigrationSectionPaddingX,
                                top = AgentMigrationSectionPaddingY,
                                bottom = bottomPadding
                            )
                    }
            ) {
                if (!inPanel) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RaftSectionEyebrow(text = stringResource(Res.string.agent_migration_section_title))
                        if (!inputs.placesWithoutSource) RaftProBadge()
                    }
                }
                // An ended move between computers (other than a cancel) folds into one line (web
                // LastMigration, botiverse/slock #10951); a new migration starts folded again.
                if (notice != null && (ended == AgentMigrationEnding.Completed || ended == AgentMigrationEnding.Failed)) {
                    key(notice.migrationRef) {
                        AgentLastMigration(
                            notice = notice,
                            state = state,
                            inputs = inputs,
                            onShowCancel = showCancelDialog,
                            modifier = Modifier.padding(top = if (inPanel) 0.dp else AgentMigrationBlockGap)
                        )
                    }
                    val cannotRespond = if (ended == AgentMigrationEnding.Completed && !notice.isHosted) notice.cannotRespondReason else null
                    if (cannotRespond != null) {
                        val target = agentMigrationTargetLabel(inputs, notice)
                        RaftBanner(
                            title = stringResource(Res.string.agent_migration_cannot_respond_title),
                            description = agentMigrationCannotRespondMessage(cannotRespond, target),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            modifier = Modifier.padding(top = AgentMigrationBlockGap).testTag(AgentMigrationSectionTestTags.CannotRespondBanner)
                        )
                    }
                }
                // Running moves, moves to the cloud and unsettled cancels keep the progress block.
                if (notice != null && ended == null) {
                    AgentMigrationProgressPanel(
                        notice = notice,
                        state = state,
                        inputs = inputs,
                        onShowCancel = showCancelDialog,
                        modifier = Modifier.padding(top = if (inPanel) 0.dp else AgentMigrationBlockGap)
                    )
                }
                state.statusError?.let { error ->
                    AgentMigrationActionErrorBanner(
                        error = error,
                        context = MigrationErrorContext.Status,
                        title = stringResource(Res.string.agent_migration_detail_migration_status_unavailable),
                        modifier = Modifier.padding(top = AgentMigrationBlockGap)
                    )
                }
                // While a migration runs, the progress block owns the only action (Cancel).
                if (!active && state.loaded) {
                    if (inPanel) {
                        // Web #19395: inside the Computer panel, the log link sits on its own line
                        // above a small start-aligned Move button at the panel inset.
                        val hasPreviousBlock = notice != null || state.statusError != null
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = if (hasPreviousBlock) AgentMigrationBlockGap else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            inputs.onOpenMigrationLog?.let { openLog ->
                                RaftTextLink(
                                    text = stringResource(Res.string.agent_migration_log_view_log),
                                    onClick = openLog,
                                    modifier = Modifier.testTag(AgentMigrationSectionTestTags.LogLink),
                                    style = typography.caption
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (retryOnTarget) {
                                    RaftButton(
                                        text = stringResource(Res.string.agent_migration_detail_try_migration_again),
                                        onClick = { openStart(notice?.targetMachineId) },
                                        variant = RaftButtonVariant.Default,
                                        size = RaftButtonSize.Md,
                                        enabled = !inputs.proGateChecking
                                    )
                                }
                                RaftButton(
                                    text =
                                        stringResource(
                                            when {
                                                retryOnTarget -> Res.string.agent_migration_migrate_elsewhere
                                                notice?.isFailed == true && ended != AgentMigrationEnding.Failed ->
                                                    Res.string.agent_migration_detail_try_migration_again
                                                // Pinned to "Move to another computer" inside the panel even with hosted migration on (slock #19389).
                                                else -> Res.string.agent_migration_detail_start_migration
                                            }
                                        ),
                                    onClick = { openStart(null) },
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                    enabled = inputs.placesWithoutSource || !inputs.proGateChecking,
                                    modifier = Modifier.testTag("agent-profile-computer-move"),
                                )
                            }
                        }
                    } else {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().padding(top = AgentMigrationBlockGap),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            // Web `mr-auto`: at the start of the line, the buttons at its end.
                            inputs.onOpenMigrationLog?.let { openLog ->
                                Box(Modifier.weight(1f)) {
                                    RaftTextLink(
                                        text = stringResource(Res.string.agent_migration_log_view_log),
                                        onClick = openLog,
                                        modifier = Modifier.testTag(AgentMigrationSectionTestTags.LogLink),
                                        style = typography.caption
                                    )
                                }
                            }
                            if (retryOnTarget) {
                                RaftButton(
                                    text = stringResource(Res.string.agent_migration_detail_try_migration_again),
                                    onClick = { openStart(notice?.targetMachineId) },
                                    size = RaftButtonSize.Md,
                                    enabled = !inputs.proGateChecking
                                )
                            }
                            RaftButton(
                                text =
                                    stringResource(
                                        when {
                                            retryOnTarget -> Res.string.agent_migration_migrate_elsewhere
                                            // A failed move to the cloud keeps its single Try Again; a computer move
                                            // that failed after the switch starts over from where the agent now is.
                                            notice?.isFailed == true && ended != AgentMigrationEnding.Failed ->
                                                Res.string.agent_migration_detail_try_migration_again
                                            inputs.offersHosted -> Res.string.agent_migration_hosted_start_entry
                                            else -> Res.string.agent_migration_detail_start_migration
                                        }
                                    ),
                                onClick = { openStart(null) },
                                size = RaftButtonSize.Md,
                                enabled = inputs.placesWithoutSource || !inputs.proGateChecking
                            )
                        }
                    }
                }
            }
        }
    }

    val preflightUnverifiedTemplate =
        stringResource(
            Res.string.agent_migration_preflight_unverified,
            AgentMigrationPreflightRuntimeToken,
            AgentMigrationPreflightComputerToken
        )
    LaunchedEffect(state.effect) {
        when (state.effect) {
            AgentMigrationEffect.Started -> {
                showStartDialog = false
                val startResult = state.lastStartResult
                if (startResult?.preflightKind == "unverified") {
                    val targetName = inputs.computers.firstOrNull { it.id == startResult.targetMachineId }?.name
                    formatAgentMigrationPreflightUnverified(preflightUnverifiedTemplate, inputs.agentRuntime, targetName)
                        ?.let { inputs.onInfoToast?.invoke(it) }
                }
            }
            AgentMigrationEffect.ProRequired -> {
                showStartDialog = false
                askToUpgrade()
            }
            AgentMigrationEffect.AgentPlacementChanged -> {
                // An agent placed without its source (web `placed_without_source`) ends the dialog too.
                showStartDialog = false
                inputs.onAgentPlacementChanged()
            }
            null -> return@LaunchedEffect
        }
        inputs.onIntent(AgentMigrationIntent.ConsumeEffect)
    }
    val leaveOutCandidates =
        remember(notice, inputs.sourceMachineId) {
            migrationLeaveOutCandidates(notice, inputs.sourceMachineId)
        }
    if (showStartDialog) {
        AgentMigrationStartDialog(
            state = state,
            inputs = inputs,
            initialTarget = startDialogTarget,
            leaveOutCandidates = leaveOutCandidates,
            onStart = { target, preflightOverride, leaveOut ->
                inputs.onIntent(
                    AgentMigrationIntent.Start(
                        target = target,
                        preflightOverride = preflightOverride,
                        leaveOut = leaveOut,
                    ),
                )
            },
            onDismiss = { if (!state.starting) showStartDialog = false },
            onOpenComputer =
                inputs.onOpenComputer?.let { openComputer ->
                    { machineId, chosenTarget ->
                        if (!state.starting) {
                            computerReturn = computerReturn.onOpenComputer(chosenTarget, inputs.pageVisibleTick)
                            showStartDialog = false
                            openComputer(machineId)
                        }
                    }
                },
        )
    }
    if (showUpgrade) {
        val copy = raftProMigrationGateCopy()
        RaftProUpgradeDialog(
            title = stringResource(copy.title),
            description = stringResource(copy.description),
            onUpgrade = {
                showUpgrade = false
                inputs.onOpenBilling()
            },
            onDismiss = { showUpgrade = false }
        )
    }
    // Web ConfirmDialog: a cancel that went through closes the dialog; a failed one keeps it
    // open with the error. It shows only while the move can still be canceled.
    var cancelSent by remember { mutableStateOf(false) }
    LaunchedEffect(state.canceling, state.cancelError) {
        if (state.canceling) {
            cancelSent = true
        } else if (cancelSent) {
            cancelSent = false
            if (state.cancelError == null) showCancel = false
        }
    }
    if (showCancel && notice != null && (notice.canCancel() || state.canceling)) {
        AgentMigrationCancelDialog(
            notice = notice,
            state = state,
            inputs = inputs,
            onConfirm = { inputs.onIntent(AgentMigrationIntent.Cancel) },
            onDismiss = { if (!state.canceling) showCancel = false }
        )
    }
}

@Composable
private fun agentMigrationComputerLabel(inputs: AgentMigrationSectionInputs, machineId: String?): String {
    if (machineId.isNullOrBlank()) return stringResource(Res.string.agent_migration_detail_unknown_computer)
    // Web presentation.ts (slock #20326): a machine id not in this viewer's list may be a hidden
    // Computer; never fall back to a raw id prefix.
    return inputs.computers.firstOrNull { it.id == machineId }?.name
        ?: stringResource(Res.string.agent_migration_detail_unknown_computer)
}

private fun agentMigrationComputerOnline(inputs: AgentMigrationSectionInputs, machineId: String?): Boolean? {
    val computer = inputs.computers.firstOrNull { it.id == machineId } ?: return null
    return if (computer.offline) false else if (computer.online) true else null
}

@Composable
private fun agentMigrationTargetLabel(inputs: AgentMigrationSectionInputs, notice: AgentMigrationNotice): String =
    if (notice.isHosted) {
        stringResource(Res.string.agent_migration_hosted_target_name)
    } else {
        agentMigrationComputerLabel(inputs, notice.targetMachineId)
    }

/** Web `lastMigrationFacts`: where an ended move between computers went, who started it, and when it ended. */
private data class AgentLastMigrationFacts(val source: String, val target: String, val startedBy: String?, val endedAt: String?)

@Composable
private fun agentLastMigrationFacts(notice: AgentMigrationNotice, inputs: AgentMigrationSectionInputs): AgentLastMigrationFacts {
    val endedAt = (if (notice.isFailed) notice.abortedAt else notice.completedAt) ?: notice.updatedAt
    return AgentLastMigrationFacts(
        source = agentMigrationComputerLabel(inputs, notice.sourceMachineId),
        target = agentMigrationTargetLabel(inputs, notice),
        startedBy = notice.initiatedBy?.label,
        endedAt = endedAt?.let(inputs.formatTimestamp)
    )
}

/**
 * Web `LastMigration` (botiverse/slock 24873fd5be37, #10951): the last move between computers inside
 * the migration section, between its description and buttons. Folded it is one line (Last
 * migration: from → to · who · when · outcome) and the whole line toggles the details, in an inset
 * group: the facts and the migration ID for a completed move; the stopped steps, why, and the ID for
 * a failed one. A failure starts open because the user has to read why before trying again.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentLastMigration(
    notice: AgentMigrationNotice,
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    onShowCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val failed = notice.isFailed
    var open by remember { mutableStateOf(failed) }
    val facts = agentLastMigrationFacts(notice, inputs)
    val outcome = stringResource(if (failed) Res.string.agent_migration_last_failed_outcome else Res.string.agent_migration_last_completed)
    val summary =
        buildAnnotatedString {
            append(
                (listOf(stringResource(Res.string.agent_migration_last_route, facts.source, facts.target)) +
                    listOfNotNull(facts.startedBy, facts.endedAt) + "")
                    .joinToString(" · ")
            )
            // The outcome is a word, not a status dot: dots are for presence and tasks.
            if (failed) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.foreground)) { append(outcome) }
            } else {
                append(outcome)
            }
        }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AgentMigrationBlockGap)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // One row is the toggle: chevron, label, summary.
            Row(
                modifier = Modifier.weight(1f).raftClickable(onClick = { open = !open }, tier = RaftHoverTier.Subtle),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RaftLucideIcon(
                    name = if (open) RaftLucideIconName.ChevronDown else RaftLucideIconName.ChevronRight,
                    modifier = Modifier.padding(top = 2.dp).size(16.dp),
                    color = raftArgbHex(colors.foregroundMuted)
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // A small label inside the migration section, not a second section heading.
                    RaftText(
                        text = stringResource(Res.string.agent_migration_last_title),
                        style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foregroundMuted
                    )
                    RaftText(text = summary, style = typography.caption, color = colors.foregroundMuted)
                }
            }
            // A failure can be closed: the section then reads as if there were no last migration.
            if (failed && notice.dismissedAt == null) {
                // Web `icon-sm -my-1 -me-1`: 28dp that takes 20 x 24 of the row.
                Box(Modifier.size(width = 24.dp, height = 20.dp), contentAlignment = Alignment.Center) {
                    RaftIconButton(
                        onClick = { inputs.onIntent(AgentMigrationIntent.Dismiss) },
                        tooltip = stringResource(Res.string.agent_migration_dismiss_failed),
                        modifier = Modifier.requiredSize(28.dp).testTag(AgentMigrationSectionTestTags.Dismiss),
                        variant = RaftButtonVariant.Ghost,
                        size = RaftIconButtonSize.Sm,
                        enabled = !state.dismissing
                    ) { RaftSlotIcon(RaftLucideIconName.X) }
                }
            }
        }
        state.dismissError?.let { error ->
            AgentMigrationActionErrorBanner(error = error, context = MigrationErrorContext.Status)
        }
        if (open) {
            // The DS inset group holds the details, so the steps and banner read as this row's.
            RaftListRowGroup(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    if (failed) {
                        AgentMigrationProgressPanel(notice = notice, state = state, inputs = inputs, onShowCancel = onShowCancel)
                    } else {
                        // The retry block: its line directly above the size rows, which lead the details.
                        if (notice.isAgentRetry) AgentMigrationRetryNote(notice, inputs, Modifier.padding(bottom = 12.dp))
                        val retryRows = agentMigrationRetryRows(notice)
                        RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                            AgentMigrationRetryItems(retryRows)
                            Item(term = stringResource(Res.string.agent_migration_last_source), value = facts.source)
                            Item(term = stringResource(Res.string.agent_migration_detail_target_computer), value = facts.target)
                            facts.startedBy?.let { Item(term = stringResource(Res.string.agent_migration_last_started_by), value = it) }
                            facts.endedAt?.let { Item(term = stringResource(Res.string.agent_migration_last_finished_at), value = it) }
                            Item(term = stringResource(Res.string.agent_migration_reference_label)) {
                                AgentMigrationReferenceValue(notice, inputs)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Web `migrationNoticePresentation`: a title (when the state has one) and the line under it. */
private data class AgentMigrationNoticeCopy(
    val title: String?,
    val placement: String?,
    val message: String,
    /** Safe error code for the collapsed "Technical details"; null hides it. */
    val technicalCode: String? = null
)

@Composable
private fun agentMigrationNoticeCopy(notice: AgentMigrationNotice, inputs: AgentMigrationSectionInputs): AgentMigrationNoticeCopy {
    val source = agentMigrationComputerLabel(inputs, notice.sourceMachineId)
    val target = agentMigrationTargetLabel(inputs, notice)
    fun status(message: String) = AgentMigrationNoticeCopy(null, null, message)
    val hostedAttention =
        notice.isHosted && (notice.state == "arriving" || notice.state == "starting") &&
            notice.failureReason in HOSTED_ARRIVAL_ATTENTION_REASONS
    if (hostedAttention) {
        return AgentMigrationNoticeCopy(
            stringResource(Res.string.agent_migration_hosted_header_needs_attention),
            null,
            stringResource(Res.string.agent_migration_hosted_failed_after_move)
        )
    }
    if (notice.isHosted) {
        when (notice.state) {
            "ready" -> return status(stringResource(Res.string.agent_migration_hosted_checking_files))
            "in_transit" ->
                return status(
                    if (notice.isHostedReviewPending()) {
                        stringResource(Res.string.agent_migration_hosted_waiting_for_review, source)
                    } else {
                        stringResource(Res.string.agent_migration_hosted_checking_files)
                    }
                )
            "arriving", "starting" -> return status(stringResource(Res.string.agent_migration_hosted_switching))
        }
    }
    if (notice.isFailed) {
        val title =
            stringResource(
                if (notice.isAborted) Res.string.agent_migration_detail_migration_aborted else Res.string.agent_migration_detail_migration_failed
            )
        val presentation =
            migrationFailurePresentation(
                notice,
                MigrationFailureComputers(
                    sourceName = source,
                    targetName = target,
                    sourceOnline = agentMigrationComputerOnline(inputs, notice.sourceMachineId),
                    targetOnline = agentMigrationComputerOnline(inputs, notice.targetMachineId)
                ),
                inputs.formatTimestamp
            )
        return AgentMigrationNoticeCopy(
            title,
            presentation.placement?.resolve(),
            presentation.resolvedMessage(),
            presentation.technicalCode
        )
    }
    return when (notice.state) {
        "cancel_requested_pre_flip" ->
            if (notice.cancelNeedsAttention) {
                AgentMigrationNoticeCopy(
                    stringResource(Res.string.agent_migration_cancellation_needs_attention),
                    null,
                    stringResource(Res.string.agent_migration_cancel_pre_attention_message)
                )
            } else {
                AgentMigrationNoticeCopy(
                    stringResource(Res.string.agent_migration_canceling_title),
                    null,
                    if (notice.isHosted) {
                        stringResource(Res.string.agent_migration_hosted_canceling_message, source)
                    } else {
                        stringResource(Res.string.agent_migration_cancel_pre_message)
                    }
                )
            }
        "cancel_requested_post_flip" ->
            if (notice.cancelNeedsAttention) {
                AgentMigrationNoticeCopy(
                    stringResource(Res.string.agent_migration_cancellation_needs_attention),
                    null,
                    stringResource(Res.string.agent_migration_cancel_post_attention_message)
                )
            } else {
                AgentMigrationNoticeCopy(
                    stringResource(Res.string.agent_migration_stopping_migrated_agent_title),
                    null,
                    stringResource(Res.string.agent_migration_cancel_post_message)
                )
            }
        "canceled_pre_flip" ->
            AgentMigrationNoticeCopy(
                stringResource(Res.string.agent_migration_canceled_title),
                null,
                if (notice.isHosted) {
                    stringResource(Res.string.agent_migration_hosted_canceled_message, source)
                } else {
                    stringResource(Res.string.agent_migration_canceled_pre_message)
                }
            )
        "canceled_post_flip" ->
            AgentMigrationNoticeCopy(
                stringResource(Res.string.agent_migration_canceled_title),
                null,
                stringResource(Res.string.agent_migration_canceled_post_message)
            )
        "provisioning" ->
            status(
                when {
                    notice.transportControlRegisteredAt != null ->
                        if (notice.isHosted) {
                            stringResource(Res.string.agent_migration_hosted_uploading, source)
                        } else {
                            stringResource(Res.string.agent_migration_detail_migration_uploading, source, target)
                        }
                    // Two-pass move (slock #17795): pass 1 runs while the agent works; the drain comes after it.
                    // Otherwise, what the source waits for before it stops the agent (#14230), when it said;
                    // else how long it may still wait (`sourceDrainUntil`).
                    notice.sourceQuiescedAt == null ->
                        if (notice.precopyCopyingAhead) {
                            stringResource(Res.string.agent_migration_detail_migration_copying_ahead, source, target)
                        } else {
                            notice.sourceDrain?.let { agentMigrationSourceDrainMessage(it, inputs) }
                                ?: agentMigrationStoppingMessage(notice, source, inputs.nowMillis())
                        }
                    // What the source has packed so far once it reported any, else how long it has packed.
                    else -> agentMigrationPackingMessage(notice, source, inputs.nowMillis())
                }
            )
        "prep" -> status(stringResource(Res.string.agent_migration_detail_migration_packing, source))
        // How much of the compressed bundle the target has downloaded, once it reported any.
        "ready" -> status(agentMigrationDownloadMessage(notice, source, target))
        "in_transit" -> status(stringResource(Res.string.agent_migration_detail_migration_unpacking, source, target))
        "arriving" -> status(stringResource(Res.string.agent_migration_detail_migration_arriving, source, target))
        "starting" ->
            if (notice.failureReason == "auto_start_failed") {
                AgentMigrationNoticeCopy(
                    stringResource(Res.string.agent_migration_detail_agent_did_not_start),
                    null,
                    stringResource(Res.string.agent_migration_detail_agent_did_not_start_message, source, target)
                )
            } else {
                status(stringResource(Res.string.agent_migration_detail_migration_starting, source, target))
            }
        "completed" -> {
            val cannotRespond = notice.cannotRespondReason
            if (cannotRespond != null && !notice.isHosted) {
                AgentMigrationNoticeCopy(
                    stringResource(Res.string.agent_migration_cannot_respond_title),
                    null,
                    agentMigrationCannotRespondMessage(cannotRespond, target)
                )
            } else {
                status(
                    if (notice.isHosted) {
                        stringResource(Res.string.agent_migration_hosted_completed)
                    } else {
                        stringResource(Res.string.agent_migration_detail_migration_completed, source, target)
                    }
                )
            }
        }
        else -> status(stringResource(Res.string.agent_migration_error_code, notice.state))
    }
}

/** Web MigrationProgressPanel `failed`: the move failed, or stalled where only a person can help. */
internal fun AgentMigrationNotice.failedLook(): Boolean =
    isFailed ||
        (state == "starting" && failureReason == "auto_start_failed") ||
        (isHosted && (state == "arriving" || state == "starting") && failureReason in HOSTED_ARRIVAL_ATTENTION_REASONS)

/** How the step at [index] (from 1) marks itself: its number, or a spinner while it runs. */
internal enum class AgentMigrationStepMarker { Number, Spinner }

/**
 * The progress Steps of [MigrationProgressPanel]: [current] (from 1) and its [status] as the web
 * passes them to raft-ui `Steps`. The step in progress spins while the move works on it; a
 * move waiting for the user's review shows its number.
 */
internal data class AgentMigrationStepsModel(val current: Int, val status: RaftStepStatus, val running: Boolean) {
    fun marker(index: Int): AgentMigrationStepMarker =
        if (running && index == current && status == RaftStepStatus.Process) AgentMigrationStepMarker.Spinner else AgentMigrationStepMarker.Number
}

internal fun agentMigrationStepsModel(notice: AgentMigrationNotice): AgentMigrationStepsModel {
    val completed = notice.isCompleted
    val status =
        when {
            completed -> RaftStepStatus.Finish
            notice.failedLook() || notice.cancelNeedsAttention -> RaftStepStatus.Error
            notice.isCanceled -> RaftStepStatus.Wait
            else -> RaftStepStatus.Process
        }
    val current = if (completed) AGENT_MIGRATION_STEP_COUNT else notice.progressStep() + 1
    return AgentMigrationStepsModel(current, status, running = notice.isActive && !notice.isHostedReviewPending())
}

@Composable
private fun AgentMigrationProgressSteps(notice: AgentMigrationNotice) {
    val model = agentMigrationStepsModel(notice)
    val stepProgress = if (model.running && model.status == RaftStepStatus.Process) notice.stepProgress() else null
    val formatLocale = RaftFormatLocale.forLanguageTag(rememberRaftUiLocaleTag())
    val labels =
        if (notice.isHosted) {
            listOf(
                Res.string.agent_migration_hosted_step_upload,
                Res.string.agent_migration_hosted_step_check_files,
                Res.string.agent_migration_hosted_step_review,
                Res.string.agent_migration_hosted_step_switch,
                Res.string.agent_migration_hosted_step_complete
            )
        } else {
            listOf(
                Res.string.agent_migration_detail_migration_step_stop_agent,
                Res.string.agent_migration_detail_migration_step_pack_workspace,
                Res.string.agent_migration_detail_migration_step_transfer,
                Res.string.agent_migration_detail_migration_step_start_on_target,
                Res.string.agent_migration_detail_migration_step_complete
            )
        }
    val spinner: @Composable () -> Unit = { RaftSpinner(size = RaftSpinnerSize.Xs) }
    val progressText =
        stepProgress?.let { progress ->
            when (progress) {
                is AgentMigrationStepProgress.Percent -> formatAgentMigrationPercent(progress.percent, formatLocale)
                is AgentMigrationStepProgress.Size -> formatAgentMigrationSize(progress.bytes)
            }
        }
    RaftSteps(
        steps =
            labels.mapIndexed { offset, label ->
                val isRunning = model.marker(offset + 1) == AgentMigrationStepMarker.Spinner
                RaftStep(
                    title = stringResource(label),
                    icon = if (isRunning) spinner else null,
                    titleTrailing =
                        if (isRunning && progressText != null) {
                            {
                                RaftText(
                                    text = progressText,
                                    modifier = Modifier.testTag(AgentMigrationSectionTestTags.StepProgress),
                                    style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Bold),
                                    color = RaftTheme.colors.foreground,
                                    maxLines = 1,
                                )
                            }
                        } else {
                            null
                        },
                )
            },
        current = model.current,
        status = model.status,
        finishLabel = stringResource(Res.string.agent_migration_step_done),
        errorLabel = stringResource(Res.string.agent_migration_step_failed)
    )
}

/** Web MigrationErrorContent: where the agent is now (bold), then why. */
private fun agentMigrationNoticeText(copy: AgentMigrationNoticeCopy, boldPlacement: Boolean): AnnotatedString =
    buildAnnotatedString {
        copy.placement?.let { placement ->
            if (boldPlacement) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(placement) } else append(placement)
            append("\n")
        }
        append(copy.message)
    }

@Composable
private fun AgentMigrationProgressPanel(
    notice: AgentMigrationNotice,
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    onShowCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val copy = agentMigrationNoticeCopy(notice, inputs)
    // A failed move between computers (the open "Last migration" row): the steps, stopped at the
    // one that failed, then why, then the reference (web MigrationProgressPanel, botiverse/slock
    // #10951). The row's summary already names the move, so the banner has no title.
    if (notice.endedComputerMigration() == AgentMigrationEnding.Failed) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AgentMigrationBlockGap)) {
            AgentMigrationProgressSteps(notice)
            // The agent had one retry and this was it: the next move is a person's (#14275).
            val retryAlsoFailed = if (notice.isAgentRetry) stringResource(Res.string.agent_migration_retry_also_failed, inputs.agentName) else null
            RaftBanner(
                description =
                    agentMigrationNoticeText(copy, boldPlacement = false).let { text ->
                        if (retryAlsoFailed == null) text else buildAnnotatedString { append(text); append("\n"); append(retryAlsoFailed) }
                    },
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm
            )
            copy.technicalCode?.let { AgentMigrationTechnicalDetails(it) }
            // The retry block: its line directly above the size rows.
            if (notice.isAgentRetry) AgentMigrationRetryNote(notice, inputs)
            val retryRows = agentMigrationRetryRows(notice)
            RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                AgentMigrationRetryItems(retryRows)
                Item(term = stringResource(Res.string.agent_migration_reference_label)) {
                    AgentMigrationReferenceValue(notice, inputs)
                }
            }
        }
        return
    }
    val failed = notice.failedLook()
    val cannotRespond = notice.isCompleted && !notice.isHosted && notice.cannotRespondReason != null
    val attention = notice.needsAttention()
    val target = agentMigrationTargetLabel(inputs, notice)
    val header =
        when {
            notice.isCompleted ->
                if (notice.isHosted) stringResource(Res.string.agent_migration_hosted_header_completed)
                else stringResource(Res.string.agent_migration_detail_moved_to_target, "", target)
            notice.isCanceled ->
                if (notice.isHosted) stringResource(Res.string.agent_migration_hosted_header_canceled)
                else stringResource(Res.string.agent_migration_detail_migration_to_target_canceled, "", target)
            attention ->
                if (notice.isHosted) stringResource(Res.string.agent_migration_hosted_header_needs_attention)
                else stringResource(Res.string.agent_migration_detail_migration_to_target_needs_attention, "", target)
            notice.isCancelRequested ->
                if (notice.isHosted) stringResource(Res.string.agent_migration_hosted_header_canceling)
                else stringResource(Res.string.agent_migration_detail_canceling_migration_to_target, "", target)
            notice.isActive ->
                if (notice.isHosted) stringResource(Res.string.agent_migration_hosted_header_active)
                else stringResource(Res.string.agent_migration_detail_moving_to_target, "", target)
            else ->
                if (notice.isHosted) stringResource(Res.string.agent_migration_hosted_header_idle)
                else stringResource(Res.string.agent_migration_detail_migration_to_target, "", target)
        }
    val reviewSummary = if (notice.isHostedReviewPending()) notice.hosted?.importSummary else null
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AgentMigrationBlockGap)) {
        RaftText(text = header, style = typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.foreground)
        AgentMigrationProgressSteps(notice)
        // Problems keep the warning banner; normal progress is plain text.
        if (attention || cannotRespond) {
            RaftBanner(
                title = copy.title.takeIf { failed || notice.isCancelRequested || cannotRespond },
                description = agentMigrationNoticeText(copy, boldPlacement = true),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm
            )
            copy.technicalCode?.takeIf { notice.isFailed }?.let { AgentMigrationTechnicalDetails(it) }
            // The reference is for support, so it only appears when something needs attention.
            if (attention) AgentMigrationReference(notice, inputs)
        } else {
            Column {
                copy.title?.takeIf { notice.isCancelRequested }?.let {
                    RaftText(text = it, style = typography.callout.copy(fontWeight = FontWeight.SemiBold), color = colors.foreground)
                }
                RaftText(text = copy.message, style = typography.callout, color = colors.foregroundMuted)
            }
        }
        // The retry block, after the status line so the Steps stay under the title (#14275).
        if (notice.isAgentRetry) {
            AgentMigrationRetryNote(notice, inputs)
            val retryRows = agentMigrationRetryRows(notice)
            if (!retryRows.isEmpty) {
                RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) { AgentMigrationRetryItems(retryRows) }
            }
        }
        if (reviewSummary != null) {
            AgentMigrationHostedReviewCard(notice, reviewSummary, state, inputs, onShowCancel)
        } else if (notice.isActive && notice.canCancel()) {
            // While the review waits, its own Cancel sits beside Confirm.
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                RaftButton(
                    text = stringResource(Res.string.agent_migration_detail_cancel),
                    onClick = onShowCancel,
                    size = RaftButtonSize.Md
                )
            }
        }
    }
}

/** Web MigrationReference: the label, then [AgentMigrationReferenceValue]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentMigrationReference(notice: AgentMigrationNotice, inputs: AgentMigrationSectionInputs) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.Center
    ) {
        RaftText(
            text = stringResource(Res.string.agent_migration_reference_label),
            modifier = Modifier.align(Alignment.CenterVertically),
            style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = RaftTheme.colors.foregroundMuted
        )
        AgentMigrationReferenceValue(notice, inputs)
    }
}

/**
 * Web MigrationReferenceValue: the ID in Space Mono and a copy button that turns into a check for
 * 2s, for a row whose label sits elsewhere.
 */
@Composable
private fun AgentMigrationReferenceValue(notice: AgentMigrationNotice, inputs: AgentMigrationSectionInputs) {
    var copied by remember(notice.migrationRef) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftText(
            text = notice.migrationRef,
            modifier = Modifier.weight(1f, fill = false),
            style = RaftTheme.typography.monoMeta,
            color = RaftTheme.colors.foreground
        )
        RaftIconButton(
            onClick = {
                inputs.onCopy(notice.migrationRef)
                copied = true
            },
            tooltip =
                stringResource(
                    if (copied) Res.string.agent_migration_reference_copied else Res.string.agent_migration_reference_copy
                ),
            variant = RaftButtonVariant.Ghost
        ) {
            RaftGlyphIcon(if (copied) RaftGlyph.Check else RaftGlyph.Copy, size = 14.dp)
        }
    }
}

/** Web HostedMigrationReview: a Card with what moves and what stays, and the final Confirm. */
@Composable
private fun AgentMigrationHostedReviewCard(
    notice: AgentMigrationNotice,
    summary: AgentMigrationHostedImportSummary,
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    onShowCancel: () -> Unit
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val source = agentMigrationComputerLabel(inputs, notice.sourceMachineId)
    val skipped = summary.skipped.filter { it.count > 0 }
    RaftCard(
        modifier = Modifier.fillMaxWidth(),
        title = stringResource(Res.string.agent_migration_hosted_review_title),
        footer = {
            Spacer(Modifier.weight(1f))
            RaftButton(
                text = stringResource(Res.string.agent_migration_detail_cancel),
                onClick = onShowCancel,
                size = RaftButtonSize.Md,
                enabled = !state.confirming && notice.canCancel()
            )
            RaftButton(
                text = stringResource(Res.string.agent_migration_hosted_confirm),
                onClick = { inputs.onIntent(AgentMigrationIntent.ConfirmHosted) },
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Md,
                loading = state.confirming,
                loadingLabel = stringResource(Res.string.agent_migration_hosted_confirming)
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(AgentMigrationBlockGap)) {
            RaftDescriptionList {
                Item(
                    term = stringResource(Res.string.agent_migration_hosted_review_imported_term),
                    value = agentMigrationFileCount(summary.importedFileCount, summary.importedBytes),
                    copyable = false
                )
                if (skipped.isEmpty()) {
                    Item(
                        term = stringResource(Res.string.agent_migration_hosted_review_skipped_none),
                        value = stringResource(Res.string.agent_migration_hosted_review_nothing_skipped),
                        copyable = false
                    )
                } else {
                    skipped.forEach { group ->
                        val shown = group.largestPaths.take(5)
                        val more = group.count - shown.size
                        Item(term = stringResource(Res.string.agent_migration_hosted_review_skipped_term, agentMigrationSkipReason(group.reason))) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                RaftDescriptionValue(agentMigrationFileCount(group.count, group.bytes), copyable = false)
                                shown.forEach { path ->
                                    RaftText(text = path, style = typography.monoMeta, color = colors.foregroundMuted)
                                }
                                if (shown.isNotEmpty() && more > 0) {
                                    RaftText(
                                        text = stringResource(Res.string.agent_migration_hosted_review_more_paths, more),
                                        style = typography.caption,
                                        color = colors.foregroundHint
                                    )
                                }
                            }
                        }
                    }
                }
            }
            RaftText(
                text = stringResource(Res.string.agent_migration_hosted_review_final, source),
                style = typography.callout,
                color = colors.foreground
            )
            notice.transferDeadlineAt?.let(inputs.formatTimestamp)?.let { deadline ->
                RaftText(
                    text = stringResource(Res.string.agent_migration_hosted_review_deadline, source, "", deadline),
                    style = typography.caption,
                    color = colors.foregroundHint
                )
            }
            state.confirmError?.let { error ->
                val sourceName = inputs.computers.firstOrNull { it.id == notice.sourceMachineId }?.name
                AgentMigrationActionErrorBanner(error, MigrationErrorContext.Start, sourceComputerName = sourceName)
            }
        }
    }
}

@Composable
private fun agentMigrationFileCount(files: Int, bytes: Long): String {
    val size = RaftFormat.bytes(bytes)
    return if (files == 1) {
        stringResource(Res.string.agent_migration_hosted_review_file_count_one, files, size)
    } else {
        stringResource(Res.string.agent_migration_hosted_review_file_count_other, files, size)
    }
}

@Composable
private fun agentMigrationSkipReason(reason: String): String =
    stringResource(
        when (reason) {
            "symlink" -> Res.string.agent_migration_hosted_skip_symlink
            "git" -> Res.string.agent_migration_hosted_skip_git
            "raft_state" -> Res.string.agent_migration_hosted_skip_raft_state
            "path_rule" -> Res.string.agent_migration_hosted_skip_path_rule
            "reserved" -> Res.string.agent_migration_hosted_skip_reserved
            "file_too_large" -> Res.string.agent_migration_hosted_skip_file_too_large
            "not_text" -> Res.string.agent_migration_hosted_skip_not_text
            "over_budget" -> Res.string.agent_migration_hosted_skip_over_budget
            "provider_rejected" -> Res.string.agent_migration_hosted_skip_provider_rejected
            else -> Res.string.agent_migration_hosted_skip_other
        }
    )

/** The computers a move can go to: attached computers other than the agent's own. */
internal fun agentMigrationTargets(inputs: AgentMigrationSectionInputs): List<AgentMigrationComputer> =
    inputs.computers
        .filter { it.isComputer && it.id != inputs.sourceMachineId }
        // The order of every computer list (`inComputerListOrder`, web `orderSidebarMachineIds`):
        // the viewer's own computers (attached or owned) first, each group keeping the server's
        // order (artin 10-27, #triage:#332).
        .raftMineFirst { it.mine }

/**
 * Web AgentMigrationDialog's pick: the [choice] if it is offered, else the first computer; the
 * cloud when it is chosen or is the only place to go. Null: nowhere to go.
 */
internal fun agentMigrationResolvedTarget(
    choice: String?,
    targets: List<AgentMigrationComputer>,
    hostedAvailable: Boolean
): String? =
    // Web `selectableTargetComputers`: only an online computer that lets this viewer place agents
    // can be chosen (the server refuses an offline or disallowed target); otherwise fall back.
    targets.filter { it.online && it.canPlaceAgents }.let { selectable ->
        when {
            hostedAvailable && (choice == HOSTED_TARGET_CHOICE || selectable.isEmpty()) -> HOSTED_TARGET_CHOICE
            selectable.any { it.id == choice } -> choice
            else -> selectable.firstOrNull()?.id
        }
    }

/**
 * Web AgentMigrationDialog (`narrow="sheet"`): on a phone a 90% sheet with × at the start and
 * the one commit button at the end of its head; on a tablet the centred dialog.
 */
@Composable
internal fun AgentMigrationStartDialog(
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    initialTarget: String?,
    onStart: (AgentMigrationTarget, Boolean, List<String>) -> Unit,
    onDismiss: () -> Unit,
    leaveOutCandidates: List<AgentMigrationLeaveOutCandidate>? = null,
    sortPreferences: KeyValueAgentMigrationTargetPreferenceRepository? = null,
    onOpenComputer: ((machineId: String, selectedTarget: String?) -> Unit)? = null,
) {
    val targets = remember(inputs.computers, inputs.sourceMachineId) { agentMigrationTargets(inputs) }
    val statusRefreshKey =
        remember(targets) {
            targets.joinToString(",") { "${it.id}:${if (it.online) "online" else "offline"}:${it.canPlaceAgents}" }
        }
    LaunchedEffect(state.agentId, inputs.placesWithoutSource) {
        if (state.agentId != null && !inputs.placesWithoutSource) {
            inputs.onIntent(AgentMigrationIntent.LoadRunningWorkers)
        }
    }

    val resolvedPrefs =
        sortPreferences
            ?: remember {
                runCatching { KeyValueAgentMigrationTargetPreferenceRepository(raftSharedPreferenceStore()) }.getOrNull()
            }
    var sort by remember(resolvedPrefs) { mutableStateOf(resolvedPrefs?.readSort() ?: AgentMigrationTargetSort.Default) }
    // The runtime filter ("Only computers with"), off by default: every computer is listed, one
    // without the agent's runtime unchoosable with its reason (slock#19230 / #proj-raft-computer:#216).
    var runtimeFilter by remember(inputs.agentRuntime) { mutableStateOf<List<String>>(emptyList()) }

    // Read here: the sheet's content is hosted outside the page, where the local does not reach.
    val usage = LocalMembersRuntimeAccountUsageAccess.current
    val hostedOption = if (inputs.offersHosted) stringResource(Res.string.agent_migration_hosted_option) else null
    val timeContext = currentRaftTimeContextProvider?.current
    val nowMillis = timeContext?.nowEpochMillis ?: inputs.nowMillis()
    val picker =
        rememberAgentMigrationTargetPickerModel(
            targets = targets,
            hostedOption = hostedOption,
            agentRuntime = inputs.agentRuntime,
            usage = usage,
            eligibility = state.targetEligibility,
            sort = sort,
            runtimeFilter = runtimeFilter,
            nowMillis = nowMillis,
        )
    // Read again when a target comes or goes online, and when a newer usage reading lands (a
    // card's open-time GET or manual Refresh usage): the row's usage line and a used-up verdict
    // come from this answer (web AgentMigrationDialog, botiverse/slock #19332).
    LaunchedEffect(state.agentId, statusRefreshKey, picker.quota.newerReadings) {
        if (state.agentId != null) inputs.onIntent(AgentMigrationIntent.LoadTargetEligibility)
    }
    val chosenRuntimes = picker.chosenRuntimes

    var targetComputer by remember(initialTarget) { mutableStateOf(initialTarget) }
    var leaveOut by remember(leaveOutCandidates) { mutableStateOf<List<String>>(emptyList()) }
    var typedLeaveOut by remember(leaveOutCandidates) { mutableStateOf<List<String>>(emptyList()) }

    val hostedSelected =
        picker.cloudListed &&
            (targetComputer == HOSTED_TARGET_CHOICE || picker.selectableTargetComputers.isEmpty())
    val selected =
        when {
            hostedSelected -> HOSTED_TARGET_CHOICE
            targetComputer != null && targetComputer in picker.selectableTargetComputers -> targetComputer
            else -> picker.defaultTargetComputer
        }
    val listSettled = state.targetEligibilityLoaded && picker.usageSettled
    val choiceHeld =
        if (targetComputer == HOSTED_TARGET_CHOICE) {
            hostedSelected
        } else {
            targetComputer != null && targetComputer in picker.selectableTargetComputers
        }
    LaunchedEffect(listSettled, selected, choiceHeld) {
        if (listSettled && selected != null && !choiceHeld && targetComputer != selected) {
            targetComputer = selected
        }
    }

    fun keepChoice() {
        if (selected != null) targetComputer = selected
    }

    // #proj-raft-computer:#135 (slock #16567): the refused target offers "Move anyway" and sends
    // `preflightOverride: true`; switching to another target resets the button and asks fresh.
    val moveAnyway = selected != null && selected != HOSTED_TARGET_CHOICE && state.notReadyTargetId == selected
    val offersLeaveOut =
        leaveOutCandidates != null && selected != HOSTED_TARGET_CHOICE && !inputs.placesWithoutSource
    RaftDialogSheet(
        onDismissRequest = { if (!state.starting) onDismiss() },
        title = agentMigrationStartDialogTitle(inputs),
        commitLabel = agentMigrationStartCommitLabel(state, inputs, selected, moveAnyway = moveAnyway),
        onCommit = {
            keepChoice()
            val target = selected ?: return@RaftDialogSheet
            onStart(
                if (target == HOSTED_TARGET_CHOICE) AgentMigrationTarget.Cloud else AgentMigrationTarget.Computer(target),
                moveAnyway,
                if (offersLeaveOut) leaveOut else emptyList(),
            )
        },
        commitEnabled = !state.starting && selected != null,
        // Migrating pauses the agent but can be undone (migrate back): raft-ui button.md
        // "Which color" puts interrupting, reversible actions on warning (orange).
        commitVariant = RaftButtonVariant.Warning,
        closeLabel = stringResource(Res.string.common_close),
        cancelLabel = stringResource(Res.string.agent_migration_detail_cancel)
    ) {
        AgentMigrationStartForm(
            state = state,
            inputs = inputs,
            targets = targets,
            selected = selected,
            onSelect = { targetComputer = it },
            usage = usage,
            leaveOutCandidates = leaveOutCandidates,
            leaveOut = leaveOut,
            onLeaveOutChange = { leaveOut = it },
            typedLeaveOut = typedLeaveOut,
            onTypedLeaveOutChange = { typedLeaveOut = it },
            sort = sort,
            onSortChange = { next ->
                keepChoice()
                sort = next
                resolvedPrefs?.writeSort(next)
            },
            runtimeFilter = chosenRuntimes,
            onToggleRuntime = { runtime ->
                keepChoice()
                val nextSet =
                    if (runtime in chosenRuntimes) {
                        chosenRuntimes - runtime
                    } else {
                        chosenRuntimes + runtime
                    }.toSet()
                runtimeFilter = picker.runtimeChoices.map { it.runtime }.filter { it in nextSet }
            },
            onResetRuntimes = {
                keepChoice()
                runtimeFilter = emptyList()
            },
            pickerModelOverride = picker,
            listSettled = listSettled,
            onOpenComputer =
                onOpenComputer?.takeIf { !state.starting }?.let { open ->
                    { machineId -> open(machineId, selected) }
                },
        )
    }
}

@Composable
internal fun agentMigrationStartDialogTitle(inputs: AgentMigrationSectionInputs): String =
    stringResource(
        if (inputs.offersHosted) Res.string.agent_migration_hosted_dialog_title
        else Res.string.agent_migration_detail_move_to_another_computer
    )

@Composable
internal fun agentMigrationStartCommitLabel(
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    selected: String?,
    moveAnyway: Boolean = false
): String =
    stringResource(
        when {
            state.starting -> Res.string.agent_migration_detail_starting
            moveAnyway -> Res.string.agent_migration_move_anyway
            selected == HOSTED_TARGET_CHOICE -> Res.string.agent_migration_hosted_start
            // Title "Move Agent" offers both destinations, so the button keeps one.
            inputs.offersHosted -> Res.string.agent_migration_detail_start_migration
            else -> Res.string.agent_migration_move_confirm
        }
    )

/**
 * The dialog's body: the target picked from an always-open list ([AgentMigrationTargetList]),
 * then what happens next. [initialQuery] is for fixtures.
 */
@Composable
internal fun ColumnScope.AgentMigrationStartForm(
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    targets: List<AgentMigrationComputer>,
    selected: String?,
    onSelect: (String) -> Unit,
    usage: MembersRuntimeAccountUsageAccess? = null,
    initialQuery: String = "",
    leaveOutCandidates: List<AgentMigrationLeaveOutCandidate>? = null,
    leaveOut: List<String> = emptyList(),
    onLeaveOutChange: (List<String>) -> Unit = {},
    typedLeaveOut: List<String> = emptyList(),
    onTypedLeaveOutChange: ((List<String>) -> Unit)? = null,
    sort: AgentMigrationTargetSort = AgentMigrationTargetSort.Default,
    onSortChange: (AgentMigrationTargetSort) -> Unit = {},
    runtimeFilter: List<String> = emptyList(),
    onToggleRuntime: (String) -> Unit = {},
    onResetRuntimes: () -> Unit = {},
    pickerModelOverride: AgentMigrationTargetPickerModel? = null,
    listSettled: Boolean = true,
    onOpenComputer: ((String) -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val hostedSelected = selected == HOSTED_TARGET_CHOICE
    val offersLeaveOut = leaveOutCandidates != null && !hostedSelected && !inputs.placesWithoutSource
    val source = agentMigrationComputerLabel(inputs, inputs.sourceMachineId)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        RaftText(
            text =
                stringResource(
                    if (inputs.offersHosted) Res.string.agent_migration_hosted_target_label
                    else Res.string.agent_migration_detail_target_computer
                ),
            style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foreground
        )
        // Choosing is the dialog's job: an always-open list at any count (raft-design #767).
        AgentMigrationTargetList(
            targets = targets,
            hostedOption = if (inputs.offersHosted) stringResource(Res.string.agent_migration_hosted_option) else null,
            selected = selected,
            enabled = !state.starting,
            agentRuntime = inputs.agentRuntime,
            usage = usage,
            onSelect = onSelect,
            initialQuery = initialQuery,
            computerAgents = inputs.computerAgents,
            agentName = inputs.agentName,
            eligibility = state.targetEligibility,
            sort = sort,
            onSortChange = onSortChange,
            runtimeFilter = runtimeFilter,
            onToggleRuntime = onToggleRuntime,
            onResetRuntimes = onResetRuntimes,
            pickerModelOverride = pickerModelOverride,
            listSettled = listSettled,
            onOpenComputer = onOpenComputer,
        )
        if (offersLeaveOut) {
            AgentMigrationLeaveOutPicker(
                candidates = leaveOutCandidates,
                sourceName = source,
                value = leaveOut,
                onValueChange = onLeaveOutChange,
                disabled = state.starting,
                typed = typedLeaveOut,
                onTypedChange = onTypedLeaveOutChange,
            )
        }
        // The one choice first; what happens next follows as the dialog's body text.
        if (hostedSelected) {
            // Said before starting: the move to the cloud is final once confirmed.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    stringResource(Res.string.agent_migration_hosted_note_stopped, source),
                    stringResource(Res.string.agent_migration_hosted_note_files, source),
                    stringResource(Res.string.agent_migration_hosted_note_session),
                    stringResource(Res.string.agent_migration_hosted_note_github),
                    stringResource(Res.string.agent_migration_hosted_note_final)
                ).forEach { note ->
                    Row {
                        RaftText(text = "•", modifier = Modifier.width(20.dp), style = typography.subhead, color = colors.foreground)
                        RaftText(text = note, modifier = Modifier.weight(1f), style = typography.subhead, color = colors.foreground)
                    }
                }
            }
        } else if (inputs.placesWithoutSource) {
            // Web `agent-migration-place-note` for a source whose access was revoked.
            RaftText(
                text = stringResource(Res.string.agent_migration_place_from_revoked_computer_note),
                modifier = Modifier.testTag(AgentMigrationSectionTestTags.PlaceNote),
                style = typography.subhead,
                color = colors.foreground
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftText(
                    text = stringResource(Res.string.agent_migration_detail_migration_mode_stop_before_export),
                    style = typography.subhead,
                    color = colors.foreground
                )
                RaftText(
                    text = stringResource(Res.string.agent_migration_detail_migration_session_reset_detailed),
                    style = typography.subhead,
                    color = colors.foreground
                )
            }
        }
        val runningWorkersLine = state.runningWorkersLine?.takeIf { !inputs.placesWithoutSource && it.isNotBlank() }
        if (runningWorkersLine != null) {
            RaftBanner(
                description = runningWorkersLine,
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                modifier = Modifier.testTag(AgentMigrationSectionTestTags.RunningWorkersBanner),
            )
        }
        state.startError?.let { error ->
            val targetName = targets.firstOrNull { it.id == (error.targetMachineId ?: selected) }?.name
            val sourceName = inputs.computers.firstOrNull { it.id == inputs.sourceMachineId }?.name
            AgentMigrationActionErrorBanner(
                error = error,
                context = MigrationErrorContext.Start,
                targetComputerName = targetName,
                sourceComputerName = sourceName,
            )
        }
    }
}

/** Web AgentMigrationCancelDialog (a ConfirmDialog, `max-w-md`, orange confirm). */
@Composable
private fun AgentMigrationCancelDialog(
    notice: AgentMigrationNotice,
    state: AgentMigrationState,
    inputs: AgentMigrationSectionInputs,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val source = agentMigrationComputerLabel(inputs, notice.sourceMachineId)
    val target = agentMigrationComputerLabel(inputs, notice.targetMachineId)
    RaftDialog(
        onDismissRequest = { if (!state.canceling) onDismiss() },
        title = stringResource(Res.string.agent_migration_cancel_dialog_title),
        size = RaftDialogSize.Md,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.agent_migration_cancel_dialog_keep_action),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !state.canceling
            )
            RaftButton(
                text = stringResource(Res.string.agent_migration_cancel_dialog_confirm),
                onClick = onConfirm,
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                enabled = notice.canCancel(),
                loading = state.canceling,
                loadingLabel = stringResource(Res.string.agent_migration_cancel_dialog_requesting)
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(AgentMigrationBlockGap)) {
            Column {
                RaftText(
                    text = stringResource(Res.string.agent_migration_cancel_dialog_safety_title),
                    style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground
                )
                RaftText(
                    text =
                        if (notice.isHosted) {
                            stringResource(Res.string.agent_migration_hosted_cancel_dialog_safe_message, source)
                        } else {
                            stringResource(Res.string.agent_migration_cancel_dialog_safe_message, source, target)
                        },
                    style = typography.subhead,
                    color = colors.foreground
                )
            }
            AgentMigrationReference(notice, inputs)
            RaftText(
                text =
                    if (notice.isHosted) {
                        stringResource(Res.string.agent_migration_hosted_cancel_dialog_explanation, source)
                    } else {
                        stringResource(Res.string.agent_migration_cancel_dialog_explanation)
                    },
                style = typography.callout,
                color = colors.foreground
            )
            // A problem is orange (warning); the dialog stays open on it.
            state.cancelError?.let { error ->
                RaftBanner(
                    description =
                        stringResource(
                            if (error.code == AgentMigrationErrorCodes.RevisionStale || error.code == AgentMigrationErrorCodes.ConcurrentUpdate) {
                                Res.string.agent_migration_cancel_dialog_stale_error
                            } else {
                                Res.string.agent_migration_cancel_dialog_generic_error
                            }
                        ) + " (" + error.code + ")",
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Md
                )
            }
        }
    }
}

/** Web `MigrationRetryComparisonItems`: the size rows, as items of the card's DescriptionList. */
@Composable
private fun RaftDescriptionListScope.AgentMigrationRetryItems(rows: AgentMigrationRetryRows) {
    rows.failedAttempt?.let { Item(term = stringResource(Res.string.agent_migration_retry_failed_attempt), value = it, copyable = false) }
    rows.thisAttempt?.let { Item(term = stringResource(Res.string.agent_migration_retry_this_attempt), value = it, copyable = false) }
}
