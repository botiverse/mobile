package build.raft.app.members.profilev2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.AgentMigrationSection
import build.raft.app.AgentMigrationSectionController
import build.raft.app.AgentMigrationSectionInputs
import build.raft.app.AgentRuntimeErrorDisplay
import build.raft.app.agents.AgentRevealMoveEffect
import build.raft.app.agents.AgentRevealMoveSignals
import build.raft.app.agents.AgentServerMoveStatus
import build.raft.app.data.AgentServerMoveDataSource
import build.raft.app.data.AgentServerMoveView
import build.raft.app.data.agentServerMoveTargetUrl
import build.raft.app.data.isActiveServerMove
import build.raft.app.data.isAgentServerMoveShown
import build.raft.app.MemberDetailAccessMode
import build.raft.app.MembersAgentLifecycleAction
import build.raft.app.MembersExternalAgentConnectionCard
import build.raft.app.RaftAgentStatusIndicatorState
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftBackHandler
import build.raft.app.data.AgentRemindersLoadState
import build.raft.app.members.reminders.MembersAgentRemindersRunsInputs
import build.raft.app.members.reminders.ReminderDetailPage
import build.raft.app.assistant.AssistantProfilePausedNotice
import build.raft.app.currentRaftTimeContextProvider
import build.raft.app.data.AGENT_PROFILE_V2_FEATURE_FLAG_KEY
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentNotTakenBy
import build.raft.app.data.AgentWorkerOpenTimeline
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.AgentUsageRange
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.CloudComputerWakeAskedStore
import build.raft.app.data.ComputerStatus
import build.raft.app.data.DataResult
import build.raft.app.data.MachineCloudPause
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedAgentDetailActions
import build.raft.app.data.SharedAgentDetailStore
import build.raft.app.data.SharedCreateAgentFormStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SharedServerMembersState
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.data.agentBlockedState
import build.raft.app.data.agentComputerHold
import build.raft.app.data.agentOffersLounge
import build.raft.app.data.agentUsageRequestWindow
import build.raft.app.data.cloudPause
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.isCloudAsleepOrWaking
import build.raft.app.data.raftProGateDecision
import build.raft.app.isBillingExhausted
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.membersAgentStatusSpawnFailure
import build.raft.app.membersAgentToolStuck
import build.raft.app.members.MembersAgentActivityLoadState
import build.raft.app.members.MembersAgentActivityOverviewBinding
import build.raft.app.members.MembersAgentActivityTab
import build.raft.app.members.MembersAgentAppEventsState
import build.raft.app.members.MembersAgentAppsTab
import build.raft.app.members.MembersAgentArchiveInputs
import build.raft.app.members.MembersAgentArchiveSection
import build.raft.app.members.MembersAgentAssistantOwnerSection
import build.raft.app.members.MembersAgentCardOriginInputs
import build.raft.app.members.MembersAgentChatTab
import build.raft.app.members.MembersAgentComputerOfflineCardState
import build.raft.app.members.MembersAgentComputerRevokedNoteState
import build.raft.app.members.MembersAgentDetailCallbacks
import build.raft.app.members.MembersAgentDetailLoadState
import build.raft.app.members.MembersAgentDetailPresentation
import build.raft.app.members.MembersAgentDetailStateNotice
import build.raft.app.members.MembersAgentDetailTab
import build.raft.app.members.MembersAgentDetailVisualMode
import build.raft.app.members.MembersAgentDiagnosticActionState
import build.raft.app.members.MembersAgentHostedRuntimeSection
import build.raft.app.members.MembersAgentMigrationBinding
import build.raft.app.members.MembersAgentNotTakenNotice
import build.raft.app.members.MembersAgentOfflineComputerInputs
import build.raft.app.members.MembersAgentPanelNotice
import build.raft.app.members.MembersAgentStartErrorNotice
import build.raft.app.members.MembersAgentProfileEditAuthority
import build.raft.app.members.MembersAgentProfileEditInputs
import build.raft.app.members.MembersAgentProfileInset
import build.raft.app.members.MembersAgentProfileStatus
import build.raft.app.members.MembersAgentRemindersTab
import build.raft.app.members.MembersAgentRemoteControls
import build.raft.app.members.MembersAgentRuntimeConfigSection
import build.raft.app.members.MembersAgentRuntimeErrorBanner
import build.raft.app.members.MembersAgentRuntimeModelInputs
import build.raft.app.members.MembersAgentScreenBinding
import build.raft.app.members.MembersAgentSkillsSectionHost
import build.raft.app.members.MembersAgentSubagentStop
import build.raft.app.members.MembersAgentUsageTab
import build.raft.app.members.MembersAgentUsageTabState
import build.raft.app.members.MembersAgentActiveWorkersSection
import build.raft.app.members.MembersAgentWorkersBinding
import build.raft.app.members.MembersAgentWorkersOpenRequest
import build.raft.app.members.MembersAgentWorkspaceTab
import build.raft.app.members.MembersAgentWorkspaceTreeState
import build.raft.app.members.MembersDetailActions
import build.raft.app.members.MembersDirectMessageEligibility
import build.raft.app.members.MembersExternalAgentSection
import build.raft.app.members.MembersMachineStatusRow
import build.raft.app.members.MembersPageInset
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.membersAgentDetailShowsProfileStateNotice
import build.raft.app.members.membersAgentHeldByOfflineComputer
import build.raft.app.members.membersAgentProfileIsRemote
import build.raft.app.members.membersAgentRecentActivityOtter
import build.raft.app.members.membersAgentRuntimeErrorBannerState
import build.raft.app.members.membersAgentWorkspacePath
import build.raft.app.members.membersComputerId
import build.raft.app.members.membersDirectMessageEligibility
import build.raft.app.members.membersExternalAgentSection
import build.raft.app.members.membersMigrationPlacesWithoutSource
import build.raft.app.members.membersRemoteAgentSourceServerName
import build.raft.app.members.membersResolvedPrimaryLifecycleAction
import build.raft.app.members.membersRowAgentOnline
import build.raft.app.members.membersShowsExternalAgentSetup
import build.raft.app.members.rememberAgentUsageUtcToday
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftWorkspaceNode
import build.raft.app.model.ServerId
import build.raft.app.model.formatRaftTimestampLabel
import build.raft.app.model.isExternalAgentRuntime
import build.raft.app.resources.*
import build.raft.app.shell.LocalRaftProfileAgentTabReport
import build.raft.app.thread.formatThreadTimeRevealLabel
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import kotlinx.coroutines.CancellationException

/**
 * Observes [AGENT_PROFILE_V2_FEATURE_FLAG_KEY] for [serverId] plus local diagnostics overrides
 * (ForceOn / ForceOff / Server), triggering zero extra network fetches.
 */
@Composable
internal fun rememberAgentProfileV2Flag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    environmentId: String,
    accountId: String,
    serverId: String?,
): Boolean {
    val flagRevision = serverFeatureFlags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(AGENT_PROFILE_V2_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    val normalizedServerId = serverId?.trim().orEmpty()
    LaunchedEffect(serverFeatureFlags, environmentId, accountId, normalizedServerId, flagRevision) {
        if (normalizedServerId.isNotEmpty()) {
            recordAgentProfileV2FlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
        }
    }
    return remember(serverFeatureFlags, normalizedServerId, flagRevision, overrideRevision) {
        resolveAgentProfileV2Flag(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = normalizedServerId,
        )
    }
}

/**
 * Bundled inputs for [AgentProfileV2Content], keeping composable parameter counts well under
 * Compose's 31-parameter `$changed` boundary.
 */
internal class AgentProfileV2Inputs(
    val member: MemberProfile,
    val currentUserId: String?,
    val currentServerId: String?,
    val serverMembersState: SharedServerMembersState,
    val agentDetailState: MembersAgentDetailLoadState,
    val detail: AgentDetailSnapshot?,
    val agentActivityLoadState: MembersAgentActivityLoadState,
    val activityOverview: MembersAgentActivityOverviewBinding?,
    val runtimeModels: MembersAgentRuntimeModelInputs,
    val createAgentFormStore: SharedCreateAgentFormStore?,
    val agentProfileEditAuthority: MembersAgentProfileEditAuthority?,
    val canViewPrivate: Boolean,
    val canManage: Boolean,
    val canManageArchive: Boolean = canManage,
    val runtimeEditorCanManage: Boolean,
    val deleted: Boolean,
    val isExternalAgent: Boolean,
    val isBoundedPublicProjection: Boolean,
    val managedByApp: Boolean,
    val viewerIsGuest: Boolean,
    val machineStatusRow: (machineId: String?) -> MembersMachineStatusRow,
    val offlineComputerInputs: MembersAgentOfflineComputerInputs,
    val computerOfflineCard: MembersAgentComputerOfflineCardState?,
    val computerRevokedNote: MembersAgentComputerRevokedNoteState?,
    val actions: MembersDetailActions,
    val agentDetailActions: SharedAgentDetailActions?,
    val agentCallbacks: MembersAgentDetailCallbacks,
    val timeContext: RaftTimeContext,
    val sharedAgentDetailStore: SharedAgentDetailStore?,
    val presentation: MembersAgentDetailPresentation,
    val accessMode: MemberDetailAccessMode,
    val agentStatusObservedState: RaftAgentStatusIndicatorState?,
    val agentStatusIndicatorState: RaftAgentStatusIndicatorState?,
    val memberAvatarResolver: RaftMemberAvatarResolver,
    val agentsApiClient: RaftAgentsApiClient?,
    val externalSetupServerUrl: String?,
    val remoteControls: MembersAgentRemoteControls?,
    val activitySubagentStop: MembersAgentSubagentStop?,
    val activityWorkers: MembersAgentWorkersBinding?,
    val activityScreen: MembersAgentScreenBinding?,
    val migrationVisible: Boolean,
    val migrationBinding: MembersAgentMigrationBinding?,
    val migrationState: AgentMigrationState,
    val runtimeErrorDisplay: AgentRuntimeErrorDisplay?,
    val runtimeErrorText: String?,
    val panelNotice: MembersAgentPanelNotice? = null,
    val onDismissPanelNotice: () -> Unit = {},
    val lifecycleInFlight: String?,
    val effectiveDiagnosticActionState: MembersAgentDiagnosticActionState?,
    val reportIssueOffered: Boolean,
    val canPauseAssistant: Boolean,
    val pauseAssistantInFlight: Boolean,
    val assistantPausedLocally: Boolean,
    val profileStopTurn: (() -> Unit)?,
    val stopTurnInProgress: Boolean,
    val canRetryRestart: Boolean,
    val retryRestartInProgress: Boolean,
    val onRetryRestart: () -> Unit,
    val onRunLifecycleAction: (MembersAgentLifecycleAction) -> Unit,
    val onOpenRestartReset: () -> Unit,
    val onOpenPauseAssistant: () -> Unit,
    val onCopyDiagnostics: () -> Unit,
    val onOpenReportIssue: () -> Unit,
    val onChangeAvatar: () -> Unit,
    val usageTabState: MembersAgentUsageTabState,
    val appEventsState: MembersAgentAppEventsState,
    val workspaceTreeState: MembersAgentWorkspaceTreeState,
    val expandedWorkspaceDirs: Set<String>,
    val loadedWorkspaceDirs: Map<String, List<RaftWorkspaceNode>>,
    val loadingWorkspaceDirs: Set<String>,
    val workspaceDirErrors: Map<String, String>,
    val onLoadWorkspaceRoot: () -> Unit,
    val onToggleWorkspaceDirectory: (String) -> Unit,
    val onRetryWorkspaceDirectory: (String) -> Unit,
    val onSelectWorkspaceFile: (String) -> Unit,
    val runtimeEditorOpenRequested: Boolean,
    val onRequestOpenRuntimeEditor: () -> Unit,
    val onRuntimeEditorOpenRequestHandled: () -> Unit,
    val reminderRuns: MembersAgentRemindersRunsInputs? = null,
    val serverMoveOffered: Boolean = false,
    val serverMoveEligible: Boolean = false,
    val rowMoving: Boolean = false,
    val serverMove: AgentServerMoveView? = null,
    val serverMoveDataSource: AgentServerMoveDataSource? = null,
    val onRefreshServerMove: () -> Unit = {},
    val onOpenServerMove: (() -> Unit)? = null,
    val serverMoveExpandComputerTick: Int = 0,
    val notTakenBy: List<AgentNotTakenBy> = emptyList(),
    val canEditMachines: Boolean = false,
    val canMoveNotAutomatic: (machineId: String) -> Boolean = { false },
)

/**
 * Grouped Agent Profile v2 (behind `agent_profile_v2`, matching botiverse/slock
 * `#19341`/`#19353`/`#19358`/`#19365`/`#19389`/`#19395`).
 *
 * Root page holds: header (avatar/name/@handle always, Message, Start / Stop, Restart / Reset and
 * `⋯`; slock #19555), head block + inline description, Now card, Runs on (expanding Computer & Runtime & model
 * panels), Works in, About (with in-row Role selector), Actions group, and pinned Message/Call
 * footer. Tapping a list row or the Now card pushes a sub-page reusing the existing mobile views.
 */
@Composable
internal fun AgentProfileV2Content(
    inputs: AgentProfileV2Inputs,
    modifier: Modifier = Modifier,
) {
    val member = inputs.member
    val detail = inputs.detail
    val remoteProfile = membersAgentProfileIsRemote(inputs.accessMode)
    val summary = detail?.summary?.let { if (remoteProfile) it.copy(runtime = null) else it }
    val visiblePages =
        remember(inputs.canViewPrivate, inputs.isBoundedPublicProjection, inputs.managedByApp, inputs.deleted) {
            visibleAgentProfileV2Pages(
                AgentProfileV2Access(
                    canViewPrivate = inputs.canViewPrivate,
                    bounded = inputs.isBoundedPublicProjection,
                    appManaged = inputs.managedByApp,
                    archived = inputs.deleted,
                )
            )
        }
    val reminderRunsEnabled = inputs.reminderRuns?.enabled == true
    val cleanInitialReminderId =
        inputs.presentation.initialReminderId?.trim()?.takeIf { it.isNotEmpty() }
    var pushedPage by remember(member.id.value, inputs.presentation.initialAgentTab, inputs.presentation.openRuntimeEditor) {
        mutableStateOf(
            when {
                inputs.presentation.openRuntimeEditor && AgentProfileV2Page.Runtime in visiblePages -> AgentProfileV2Page.Runtime
                else -> initialAgentProfileV2Page(inputs.presentation.initialAgentTab, visiblePages)
            }
        )
    }
    var pushedReminderId by remember(
        member.id.value,
        inputs.presentation.initialAgentTab,
        cleanInitialReminderId,
    ) {
        mutableStateOf(
            cleanInitialReminderId?.takeIf {
                reminderRunsEnabled &&
                    pushedPage == AgentProfileV2Page.Reminders
            }
        )
    }
    var pendingInitialTabConsumed by remember(
        member.id.value,
        inputs.presentation.initialAgentTab,
        inputs.presentation.openRuntimeEditor,
        cleanInitialReminderId,
    ) {
        mutableStateOf(pushedPage != null)
    }
    var pendingInitialReminderConsumed by remember(
        member.id.value,
        cleanInitialReminderId,
    ) {
        mutableStateOf(cleanInitialReminderId == null || pushedReminderId != null)
    }
    // Deferred deep-link consumption: handles frame-1 roster seeds where creatorId has not landed yet
    // (non-admin agent creator) and async reminder_runs_v0 flag resolution without overriding manual
    // user navigation or re-pushing after Back.
    LaunchedEffect(
        member.id.value,
        visiblePages,
        reminderRunsEnabled,
        inputs.presentation.initialAgentTab,
        inputs.presentation.openRuntimeEditor,
        cleanInitialReminderId,
    ) {
        if (!pendingInitialTabConsumed) {
            val targetPage =
                when {
                    inputs.presentation.openRuntimeEditor && AgentProfileV2Page.Runtime in visiblePages ->
                        AgentProfileV2Page.Runtime
                    else -> initialAgentProfileV2Page(inputs.presentation.initialAgentTab, visiblePages)
                }
            if (targetPage != null) {
                pushedPage = targetPage
                pendingInitialTabConsumed = true
            }
        }
        if (
            !pendingInitialReminderConsumed &&
            cleanInitialReminderId != null &&
            reminderRunsEnabled &&
            AgentProfileV2Page.Reminders in visiblePages
        ) {
            pushedPage = AgentProfileV2Page.Reminders
            pushedReminderId = cleanInitialReminderId
            pendingInitialTabConsumed = true
            pendingInitialReminderConsumed = true
        }
    }
    if (pushedPage != null && pushedPage !in visiblePages) {
        pushedPage = null
        pushedReminderId = null
    }
    if (pushedReminderId != null && (pushedPage != AgentProfileV2Page.Reminders || !reminderRunsEnabled)) {
        pushedReminderId = null
    }
    RaftBackHandler(
        enabled = pushedPage != null && pushedReminderId == null,
        label = "agent_profile_v2_pushed_page",
    ) {
        pendingInitialTabConsumed = true
        pendingInitialReminderConsumed = true
        if (pushedPage == AgentProfileV2Page.Activity) {
            inputs.activityWorkers?.onTimelineIntent?.invoke(build.raft.app.data.AgentWorkerTimelineIntent.Close)
        }
        pushedPage = null
    }
    RaftBackHandler(
        enabled = pushedReminderId != null,
        label = "agent_profile_v2_reminder_detail",
    ) {
        pendingInitialTabConsumed = true
        pendingInitialReminderConsumed = true
        pushedReminderId = null
    }

    val reportAgentTab = LocalRaftProfileAgentTabReport.current
    if (reportAgentTab != null) {
        LaunchedEffect(pushedPage, reportAgentTab) {
            reportAgentTab(pushedPage.toLegacyTabOrderKey())
        }
    }

    LaunchedEffect(member.id.value, pushedPage, inputs.canViewPrivate, inputs.workspaceTreeState) {
        if (
            pushedPage == AgentProfileV2Page.Workspace &&
            inputs.canViewPrivate &&
            inputs.workspaceTreeState is MembersAgentWorkspaceTreeState.Idle
        ) {
            inputs.onLoadWorkspaceRoot()
        }
    }

    var editProfileDialogOpen by remember(member.id.value) { mutableStateOf(false) }
    var pendingWorkersRequest by remember(member.id.value) {
        mutableStateOf<MembersAgentWorkersOpenRequest?>(null)
    }
    val nextWorkersRequestId = remember(member.id.value) { longArrayOf(0L) }
    val rootListState = key(member.id.value) { rememberLazyListState() }
    var openRunsOnRow by remember(member.id.value) {
        mutableStateOf(readRememberedAgentProfileV2OpenRow())
    }
    var revealMovePending by remember(member.id.value) { mutableStateOf(false) }
    val migrationController = remember(member.id.value) { AgentMigrationSectionController() }

    val usageShown =
        AgentProfileV2Page.Usage in visiblePages &&
            runtimeReportsTurnTokens(summary?.runtime)
    val usage7dValue =
        rememberAgentProfileV2TokenUsage7dValue(
            agentId = member.id,
            serverId = inputs.currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId),
            agentsApiClient = inputs.agentsApiClient,
            timeContext = inputs.timeContext,
            usageTabState = inputs.usageTabState,
            enabled = usageShown,
        )

    val showRunsOn = !inputs.isBoundedPublicProjection && !inputs.deleted && !inputs.managedByApp
    val showMigrationInRunsOn =
        showRunsOn &&
            inputs.migrationVisible &&
            inputs.migrationBinding != null &&
            inputs.migrationState.agentId == member.id
    val serverMoveShownNow =
        isAgentServerMoveShown(
            move = inputs.serverMove,
            nowEpochMillis = inputs.timeContext.nowEpochMillis ?: defaultNowMillis(),
        )
    LaunchedEffect(inputs.serverMoveExpandComputerTick) {
        if (inputs.serverMoveExpandComputerTick > 0) {
            pushedPage = null
            pushedReminderId = null
            openRunsOnRow = AgentProfileV2ExpandingRow.Computer
            writeRememberedAgentProfileV2OpenRow(AgentProfileV2ExpandingRow.Computer)
            revealMovePending = true
        }
    }
    AgentRevealMoveEffect(
        agentId = member.id.value,
        ready = showMigrationInRunsOn || serverMoveShownNow,
    ) {
        pushedPage = null
        pushedReminderId = null
        openRunsOnRow = AgentProfileV2ExpandingRow.Computer
        writeRememberedAgentProfileV2OpenRow(AgentProfileV2ExpandingRow.Computer)
        revealMovePending = true
    }
    val agentMachineId = summary?.machineId ?: member.membersComputerId
    val resolvedComputer =
        remember(agentMachineId, inputs.offlineComputerInputs.machines) {
            agentMachineId?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
                inputs.offlineComputerInputs.machines.firstOrNull { it.id == id }
            }
        }
    val machineStatus = inputs.machineStatusRow(summary?.machineId)
    val computerOnline =
        resolvedComputer?.status == ComputerStatus.Online ||
            (machineStatus as? MembersMachineStatusRow.Machine)?.online == true
    val accountUsage =
        rememberAgentProfileV2AccountUsage(
            agentId = member.id.value,
            runtimeId = summary?.runtime,
            machineId = agentMachineId,
            computerOnline = computerOnline,
            computer = resolvedComputer,
            isExternalAgent = inputs.isExternalAgent,
            enabled = showRunsOn,
        )

    Column(modifier = modifier.fillMaxSize().testTag("agent-profile-v2")) {
        val currentPage = pushedPage
        if (currentPage == null) {
            AgentProfileV2RootPage(
                inputs = inputs,
                summary = summary,
                visiblePages = visiblePages,
                rootListState = rootListState,
                showRunsOn = showRunsOn,
                resolvedComputer = resolvedComputer,
                machineStatus = machineStatus,
                accountUsage = accountUsage,
                openRunsOnRow = openRunsOnRow,
                onToggleRunsOnRow = { tapped ->
                    val next = toggleAgentProfileV2ExpandingRow(openRunsOnRow, tapped)
                    openRunsOnRow = next
                    writeRememberedAgentProfileV2OpenRow(next)
                },
                onExpandComputerRow = {
                    openRunsOnRow = AgentProfileV2ExpandingRow.Computer
                    writeRememberedAgentProfileV2OpenRow(AgentProfileV2ExpandingRow.Computer)
                },
                revealMovePending = revealMovePending,
                onRevealMoveConsumed = { revealMovePending = false },
                migrationController = migrationController,
                usageShown = usageShown,
                usage7dValue = usage7dValue,
                onPushPage = { target ->
                    pendingInitialTabConsumed = true
                    pendingInitialReminderConsumed = true
                    pendingWorkersRequest = null
                    if (target in visiblePages) pushedPage = target
                },
                onOpenWorkers = { timeline ->
                    pendingInitialTabConsumed = true
                    pendingInitialReminderConsumed = true
                    if (AgentProfileV2Page.Activity in visiblePages) {
                        nextWorkersRequestId[0] += 1L
                        pendingWorkersRequest = MembersAgentWorkersOpenRequest(id = nextWorkersRequestId[0], timeline = timeline)
                        pushedPage = AgentProfileV2Page.Activity
                    }
                },
                onOpenModelSettings = {
                    pendingInitialTabConsumed = true
                    pendingInitialReminderConsumed = true
                    if (AgentProfileV2Page.Runtime in visiblePages) {
                        pushedPage = AgentProfileV2Page.Runtime
                        inputs.onRequestOpenRuntimeEditor()
                    }
                },
                onOpenEditProfile = { editProfileDialogOpen = true },
            )
        } else {
            AgentProfileV2PushedPage(
                page = currentPage,
                pushedReminderId = pushedReminderId,
                inputs = inputs,
                summary = summary,
                onBack = {
                    pendingInitialTabConsumed = true
                    pendingInitialReminderConsumed = true
                    if (pushedReminderId != null) {
                        pushedReminderId = null
                    } else {
                        if (currentPage == AgentProfileV2Page.Activity) {
                            inputs.activityWorkers?.onTimelineIntent?.invoke(build.raft.app.data.AgentWorkerTimelineIntent.Close)
                        }
                        pushedPage = null
                    }
                },
                onOpenReminder = { reminderId ->
                    pendingInitialTabConsumed = true
                    pendingInitialReminderConsumed = true
                    if (reminderRunsEnabled && AgentProfileV2Page.Reminders in visiblePages) {
                        pushedPage = AgentProfileV2Page.Reminders
                        pushedReminderId = reminderId
                    }
                },
                onOpenModelSettings = {
                    pendingInitialTabConsumed = true
                    pendingInitialReminderConsumed = true
                    if (AgentProfileV2Page.Runtime in visiblePages) {
                        pushedPage = AgentProfileV2Page.Runtime
                        inputs.onRequestOpenRuntimeEditor()
                    }
                },
                pendingWorkersRequest = pendingWorkersRequest,
                onConsumeWorkersRequest = { requestId ->
                    if (pendingWorkersRequest?.id == requestId) {
                        pendingWorkersRequest = null
                    }
                },
            )
        }
    }

    if (editProfileDialogOpen && inputs.canManage && !inputs.deleted && !inputs.managedByApp) {
        AgentProfileV2EditDialog(
            member = member,
            storedDescription = summary?.description ?: member.description,
            agentDetailActions = inputs.agentDetailActions,
            onUpdateAgentProfile = inputs.agentCallbacks.onUpdateAgentProfile,
            onApplyAgentProfileResult = inputs.agentCallbacks.onApplyAgentProfileResult,
            onDismiss = { editProfileDialogOpen = false },
        )
    }
}

@Composable
private fun ColumnScope.AgentProfileV2RootPage(
    inputs: AgentProfileV2Inputs,
    summary: AgentDetailSummary?,
    visiblePages: Set<AgentProfileV2Page>,
    rootListState: LazyListState,
    showRunsOn: Boolean,
    resolvedComputer: build.raft.app.data.ComputerSummary?,
    machineStatus: MembersMachineStatusRow,
    accountUsage: AgentProfileV2AccountUsage,
    openRunsOnRow: AgentProfileV2ExpandingRow?,
    onToggleRunsOnRow: (AgentProfileV2ExpandingRow) -> Unit,
    onExpandComputerRow: () -> Unit,
    revealMovePending: Boolean,
    onRevealMoveConsumed: () -> Unit,
    migrationController: AgentMigrationSectionController,
    usageShown: Boolean,
    usage7dValue: String?,
    onPushPage: (AgentProfileV2Page) -> Unit,
    onOpenWorkers: (AgentWorkerOpenTimeline?) -> Unit,
    onOpenModelSettings: () -> Unit,
    onOpenEditProfile: () -> Unit,
) {
    val member = inputs.member
    val detail = inputs.detail
    val remoteProfile = membersAgentProfileIsRemote(inputs.accessMode)
    val canEdit = inputs.canManage && summary != null && inputs.agentProfileEditAuthority != null && !inputs.deleted
    val canEditRole = canEdit && !inputs.managedByApp
    val loungeOpener =
        inputs.actions.onOpenLounge?.takeIf {
            agentOffersLounge(
                deleted = inputs.deleted || member.agentDeletedAt?.isNotBlank() == true,
                personalAssistant =
                    summary?.assistantOwnerUserId != null || member.assistantPausedAt != null,
                remoteProfile = remoteProfile,
            )
        }
    val directMessageEligible =
        !remoteProfile &&
            membersDirectMessageEligibility(
                member = member,
                currentUserId = inputs.currentUserId,
                currentServerId = inputs.currentServerId,
                deleted = inputs.deleted,
            ) != MembersDirectMessageEligibility.Unavailable
    val remoteServerName =
        if (remoteProfile) membersRemoteAgentSourceServerName(member) else null
    val description =
        if (inputs.managedByApp) {
            member.description ?: summary?.description
        } else {
            summary?.description ?: member.description
        }
    val computerOffline =
        (machineStatus as? MembersMachineStatusRow.Machine)?.online == false
    val cloudWakeAskedAtMs by CloudComputerWakeAskedStore.askedAtMs.collectAsState()
    val cloudPause =
        resolvedComputer?.let { machine ->
            machine.cloudPause(wakeAskedAtMs = cloudWakeAskedAtMs[machine.id])
        }
    val computerHold = agentComputerHold(computerOffline = computerOffline, cloudPause = cloudPause)
    val stoppedByPerson = (summary?.status ?: member.agentLifecycleStatus) == "stopped"
    val agentsOnComputerCount =
        remember(resolvedComputer?.id, summary?.machineId, inputs.currentServerId, inputs.serverMembersState) {
            val targetMachineId = (resolvedComputer?.id ?: summary?.machineId)?.trim()?.takeIf { it.isNotEmpty() }
            val serverId = inputs.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            if (targetMachineId == null || serverId == null) {
                0
            } else {
                inputs.serverMembersState
                    .entryFor(ServerId(serverId))
                    ?.members
                    .orEmpty()
                    .count { candidate ->
                        candidate.kind == MemberKind.Agent &&
                            candidate.agentDeletedAt.isNullOrBlank() &&
                            candidate.membersComputerId == targetMachineId
                    }
            }
        }
    val primaryAction =
        membersResolvedPrimaryLifecycleAction(
            resolvedStatus = inputs.agentStatusIndicatorState?.status,
            detailFallbackStatus = null,
            deleted = inputs.deleted,
            hasResolvedPresence = true,
        )
    val showNowCardStart =
        inputs.canManage &&
            !remoteProfile &&
            !inputs.deleted &&
            !inputs.isExternalAgent &&
            (!computerOffline || cloudPause.isCloudAsleepOrWaking) &&
            (inputs.agentStatusIndicatorState ?: inputs.agentStatusObservedState)?.moving != true &&
            primaryAction == MembersAgentLifecycleAction.Start
    val nowCardStartDisabled = showNowCardStart && cloudPause == MachineCloudPause.Waking
    val showMigrationInRunsOn =
        showRunsOn &&
            inputs.migrationVisible &&
            inputs.migrationBinding != null &&
            inputs.migrationState.agentId == member.id
    val runtimeErrorBanner =
        membersAgentRuntimeErrorBannerState(
            memberKind = member.kind,
            selectedTab = MembersAgentDetailTab.Profile,
            runtimeErrorText = inputs.runtimeErrorText,
            billingExhausted = inputs.runtimeErrorDisplay?.isBillingExhausted == true,
        )
    val toolStuck = membersAgentToolStuck(inputs.agentStatusIndicatorState, summary?.toolStuck)
    val spawnFailure =
        membersAgentStatusSpawnFailure(
            indicator = inputs.agentStatusIndicatorState,
            summaryDetailKind = summary?.activityDetailKind,
            summaryActivityDetail = summary?.activityDetail,
            summarySpawnFailure = summary?.spawnFailure,
        )

    // Web AgentDetailHeader on the grouped profile (slock #19555): identity always, Message as the
    // footer names it, and Start / Stop and Restart / Reset with the profile's own rights; an App's
    // identity is the App's to run.
    val headerControls =
        agentProfileV2HeaderControls(
            canManage = inputs.canManage && !remoteProfile,
            deleted = inputs.deleted,
            appManaged = inputs.managedByApp,
            isExternalAgent = inputs.isExternalAgent,
            online = membersRowAgentOnline(inputs.agentStatusIndicatorState?.status),
            computerOffline = computerOffline,
            stoppedByPerson = stoppedByPerson,
            cloudPause = cloudPause,
        )
    AgentProfileV2RootHeader(
        member = member,
        deleted = inputs.deleted,
        memberAvatarResolver = inputs.memberAvatarResolver,
        onBack = inputs.actions.onBack,
        onMessage = inputs.actions.onOpenDirectMessage.takeIf { directMessageEligible },
        messageOpening = inputs.actions.directMessageOpening,
        onCall = inputs.actions.onStartCall?.takeIf { !remoteProfile },
        onOpenLounge = loungeOpener,
        loungeOpening = inputs.actions.loungeOpening,
        controls = headerControls,
        lifecycleBusy = inputs.lifecycleInFlight != null,
        onStartStop = {
            if (headerControls.stop) {
                inputs.onRunLifecycleAction(MembersAgentLifecycleAction.Stop)
            } else if (headerControls.start && !headerControls.startDisabled) {
                inputs.onRunLifecycleAction(MembersAgentLifecycleAction.Start)
            }
        },
        onRestartReset = inputs.onOpenRestartReset,
    )

    if (inputs.panelNotice != null) {
        MembersAgentStartErrorNotice(
            notice = inputs.panelNotice,
            onDismiss = inputs.onDismissPanelNotice,
        )
    }

    if (runtimeErrorBanner != null) {
        MembersAgentRuntimeErrorBanner(
            errorText = runtimeErrorBanner.errorText,
            canViewPrivate = inputs.canViewPrivate,
            showViewLogs = runtimeErrorBanner.showViewLogs && AgentProfileV2Page.Activity in visiblePages,
            onViewLogs = { onPushPage(AgentProfileV2Page.Activity) },
            onCopyInfo = inputs.onCopyDiagnostics,
            billingAgentName = member.displayName.takeIf { runtimeErrorBanner.billingExhausted },
            onOpenModelSettings = if (inputs.canManage && !inputs.isExternalAgent) onOpenModelSettings else null,
            coded = inputs.runtimeErrorDisplay as? AgentRuntimeErrorDisplay.Coded,
        )
    }

    val showStateNoticeBlock =
        membersAgentDetailShowsProfileStateNotice(
            selectedTab = MembersAgentDetailTab.Profile,
            avatarManagementMode = inputs.presentation.initialVisualMode == MembersAgentDetailVisualMode.AvatarManagement,
            state = inputs.agentDetailState,
        )
    val showDescriptionBlock =
        !description.isNullOrBlank() || (canEdit && !inputs.managedByApp)
    val showNotTakenBlock =
        inputs.notTakenBy.isNotEmpty() && !inputs.deleted && !inputs.isBoundedPublicProjection && !inputs.managedByApp
    val rowsItemIndex =
        1 +
            (if (showStateNoticeBlock) 1 else 0) +
            (if (showDescriptionBlock) 1 else 0) +
            (if (showNotTakenBlock) 1 else 0) +
            (if (!inputs.deleted && !inputs.managedByApp) 2 else 0) +
            (if (inputs.deleted && inputs.canViewPrivate) 1 else 0) +
            (if (!inputs.deleted && !inputs.isBoundedPublicProjection && !inputs.managedByApp) 1 else 0)
    LaunchedEffect(revealMovePending, rowsItemIndex) {
        if (!revealMovePending) return@LaunchedEffect
        onRevealMoveConsumed()
        runCatching { rootListState.animateScrollToItem(rowsItemIndex) }
    }

    LazyColumn(
        state = rootListState,
        modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .testTag("agent-profile-root-scroll"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "agent-v2-${member.id.value}-head") {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MembersAgentProfileInset)
                        .padding(top = 16.dp),
            ) {
                AgentProfileV2Head(
                    member = member,
                    summary = summary,
                    deleted = inputs.deleted,
                    showRuntime = !inputs.isBoundedPublicProjection,
                    canManage = inputs.canManage,
                    memberAvatarResolver = inputs.memberAvatarResolver,
                    onChangeAvatar = inputs.onChangeAvatar,
                    onEditProfile = if (canEdit && !inputs.managedByApp) onOpenEditProfile else null,
                    onOpenManagedApp = inputs.actions.onOpenManagedApp,
                )
            }
        }

        if (showStateNoticeBlock) {
            item(key = "agent-v2-${member.id.value}-state-notice") {
                MembersAgentDetailStateNotice(
                    state = inputs.agentDetailState,
                    modifier = Modifier.padding(horizontal = MembersPageInset),
                )
            }
        }

        if (showDescriptionBlock) {
            item(key = "agent-v2-${member.id.value}-description") {
                AgentProfileV2Description(
                    text = description,
                    onAdd = if (canEdit && !inputs.managedByApp) onOpenEditProfile else null,
                    modifier = Modifier.padding(horizontal = MembersAgentProfileInset),
                )
            }
        }

        if (showNotTakenBlock) {
            val serverMembers =
                inputs.currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let { sid ->
                    inputs.serverMembersState.entryFor(ServerId(sid))?.members.orEmpty()
                }.orEmpty()
            item(key = "agent-v2-${member.id.value}-not-taken") {
                MembersAgentNotTakenNotice(
                    entries = inputs.notTakenBy,
                    currentUserId = inputs.currentUserId,
                    canEditMachines = inputs.canEditMachines,
                    serverMembers = serverMembers,
                    onOpenComputerById = inputs.actions.onOpenComputerById,
                    canMoveNotAutomatic = inputs.canMoveNotAutomatic,
                    modifier = Modifier.padding(horizontal = MembersAgentProfileInset),
                )
            }
        }

        if (!inputs.deleted && !inputs.managedByApp) {
            item(key = "agent-v2-${member.id.value}-now") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    AgentProfileV2NowCard(
                        agentId = member.id,
                        liveActivity = summary?.activity,
                        serverId = inputs.currentServerId,
                        otter = membersAgentRecentActivityOtter(inputs.agentStatusObservedState?.status),
                        timeContext = inputs.timeContext,
                        activityOverview = inputs.activityOverview,
                        onOpenActivity =
                            if (AgentProfileV2Page.Activity in visiblePages) {
                                { onPushPage(AgentProfileV2Page.Activity) }
                            } else {
                                null
                            },
                        showStartButton = showNowCardStart,
                        startInProgress = inputs.lifecycleInFlight == MembersAgentLifecycleAction.Start.actionKey,
                        onStartAgent = { inputs.onRunLifecycleAction(MembersAgentLifecycleAction.Start) },
                        computerOfflineCard =
                            inputs.computerOfflineCard.takeIf { !inputs.isExternalAgent && !inputs.isBoundedPublicProjection },
                        onOpenComputer = inputs.actions.onOpenComputer,
                        onCopyComputerCommand = { text -> inputs.agentDetailActions?.copyDiagnostics(text) ?: Unit },
                        startDisabled = nowCardStartDisabled,
                    ) {
                        MembersAgentProfileStatus(
                            member = member,
                            summary = summary,
                            agentStatusObservedState = inputs.agentStatusObservedState,
                            agentStatusIndicatorState = inputs.agentStatusIndicatorState,
                            toolStuck = toolStuck,
                            onStopTurn = inputs.profileStopTurn,
                            stopTurnInProgress = inputs.stopTurnInProgress,
                            showActivityDetail = inputs.canViewPrivate,
                            viewerIsGuest = inputs.viewerIsGuest,
                            spawnFailure = spawnFailure,
                            onChangeModel = if (inputs.canManage && !inputs.isExternalAgent) onOpenModelSettings else null,
                            timeContext = inputs.timeContext,
                            onRetry = if (inputs.canRetryRestart) inputs.onRetryRestart else null,
                            retryInProgress = inputs.retryRestartInProgress,
                            onOpenComputer = inputs.actions.onOpenComputer,
                            itemTop = 0.dp,
                            computerRevokedNote = inputs.computerRevokedNote,
                            movingServerId = inputs.currentServerId,
                            migrationNotice = inputs.migrationState.notice.takeIf { showMigrationInRunsOn },
                            onRevealMove =
                                if (showMigrationInRunsOn) {
                                    { AgentRevealMoveSignals.requestRevealMove(member.id.value) }
                                } else {
                                    null
                                },
                            computerHold = computerHold,
                        )
                    }
                    if (AgentProfileV2Page.Activity in visiblePages && inputs.activityWorkers != null) {
                        MembersAgentActiveWorkersSection(
                            agentId = member.id,
                            workers = inputs.activityWorkers,
                            onOpenWorkers = onOpenWorkers,
                            expectedRunningWorkers = inputs.agentStatusObservedState?.runningWorkers,
                        )
                    }
                }
            }
            item(key = "agent-v2-${member.id.value}-paused-notice") {
                Box(modifier = Modifier.padding(horizontal = MembersAgentProfileInset)) {
                    AssistantProfilePausedNotice(
                        agentId = member.id.value,
                        assistantOwnerUserId = summary?.assistantOwnerUserId?.takeIf { it.isNotBlank() } ?: member.assistantOwnerUserId,
                        fallbackPausedAt = summary?.assistantPausedAt?.takeIf { it.isNotBlank() } ?: member.assistantPausedAt,
                        fallbackPausedByName = summary?.assistantPausedByName?.takeIf { it.isNotBlank() } ?: member.assistantPausedByName,
                        optimisticPaused = inputs.assistantPausedLocally,
                    )
                }
            }
        }

        if (inputs.deleted && inputs.canViewPrivate) {
            item(key = "agent-v2-${member.id.value}-archive") {
                Box(modifier = Modifier.padding(horizontal = MembersAgentProfileInset)) {
                    MembersAgentArchiveSection(
                        agentId = member.id,
                        canManage = inputs.canManageArchive,
                        fallbackArchivedAt = summary?.deletedAt,
                        timeContext = inputs.timeContext,
                        inputs = buildArchiveInputs(inputs),
                    )
                }
            }
        }

        if (!inputs.deleted && !inputs.isBoundedPublicProjection && !inputs.managedByApp) {
            item(key = "agent-v2-${member.id.value}-assistant-owner") {
                Box(modifier = Modifier.padding(horizontal = MembersAgentProfileInset)) {
                    MembersAgentAssistantOwnerSection(member.id)
                }
            }
        }

        item(key = "agent-v2-${member.id.value}-rows") {
            AgentProfileV2Rows(
                member = member,
                detail = detail,
                summary = summary,
                pages = visiblePages,
                bounded = inputs.isBoundedPublicProjection,
                deleted = inputs.deleted,
                appManaged = inputs.managedByApp,
                remoteServerName = remoteServerName,
                canEditRole = canEditRole,
                editAuthority = inputs.agentProfileEditAuthority,
                agentDetailActions = inputs.agentDetailActions,
                onUpdateAgentProfile = inputs.agentCallbacks.onUpdateAgentProfile,
                onApplyAgentProfileResult = inputs.agentCallbacks.onApplyAgentProfileResult,
                onOpenPage = onPushPage,
                onOpenManagedApp = inputs.actions.onOpenManagedApp,
                onOpenCreatorProfile = inputs.actions.onOpenCreatorProfile,
                memberAvatarResolver = inputs.memberAvatarResolver,
                timeContext = inputs.timeContext,
                chatCount = agentProfileV2ChatCount(detail),
                reminderSummary =
                    agentProfileV2ReminderSummary(
                        detail = detail,
                        runsOn = inputs.reminderRuns?.enabled == true,
                        nowMs = inputs.reminderRuns?.nowEpochMillis ?: defaultNowMillis(),
                    ),
                skillsCount = agentProfileV2SkillsCount(detail),
                appsCount = agentProfileV2AppsCount(detail),
                usageShown = usageShown,
                usageValue = usage7dValue,
                runsOnCard =
                    if (showRunsOn) {
                        {
                            AgentProfileV2RunsOnCard(
                                member = member,
                                summary = summary,
                                isExternalAgent = inputs.isExternalAgent,
                                machineStatusRow = machineStatus,
                                computer = resolvedComputer,
                                agentsOnComputerCount = agentsOnComputerCount,
                                onOpenComputer = inputs.actions.onOpenComputer,
                                cardOrigin = buildCardOriginInputs(inputs),
                                runtimeModels = inputs.runtimeModels,
                                agentStatusIndicatorState = inputs.agentStatusIndicatorState,
                                serverId = inputs.currentServerId,
                                timeContext = inputs.timeContext,
                                accountUsage = accountUsage,
                                openRow = openRunsOnRow,
                                onToggleRow = onToggleRunsOnRow,
                                onEditRuntime =
                                    if (inputs.canManage && !inputs.deleted && !inputs.isExternalAgent && AgentProfileV2Page.Runtime in visiblePages) {
                                        { onPushPage(AgentProfileV2Page.Runtime) }
                                    } else {
                                        null
                                    },
                                hasMigration =
                                    showMigrationInRunsOn ||
                                        isAgentServerMoveShown(
                                            move = inputs.serverMove,
                                            nowEpochMillis = inputs.timeContext.nowEpochMillis ?: defaultNowMillis(),
                                        ),
                                migrationContent = { computerExpanded ->
                                    val liveTime = currentRaftTimeContextProvider
                                    val nowMs = inputs.timeContext.nowEpochMillis ?: run {
                                        liveTime?.current
                                        defaultNowMillis()
                                    }
                                    val activeServerMove = inputs.serverMove
                                    val movingToServer = isActiveServerMove(activeServerMove)
                                    if (computerExpanded && activeServerMove != null && isAgentServerMoveShown(activeServerMove, nowMs)) {
                                        AgentServerMoveStatus(
                                            agentId = member.id,
                                            agentName = member.displayName.ifBlank { member.handle },
                                            move = activeServerMove,
                                            dataSource = inputs.serverMoveDataSource,
                                            onChanged = inputs.onRefreshServerMove,
                                        )
                                    }
                                    val binding = inputs.migrationBinding
                                    if (!movingToServer && showMigrationInRunsOn && binding != null) {
                                        AgentMigrationSection(
                                            state = inputs.migrationState,
                                            inputs =
                                                AgentMigrationSectionInputs(
                                                    sourceMachineId = summary?.machineId,
                                                    computers = binding.computers,
                                                    hostedAvailable = binding.hostedAvailable,
                                                    proGate = raftProGateDecision(inputs.migrationState.billingPlan, defaultNowMillis()),
                                                    proGateChecking = inputs.migrationState.billingChecking,
                                                    onIntent = binding.store::dispatch,
                                                    onOpenBilling = binding.onOpenBilling,
                                                    onCopy = inputs.agentCallbacks.onCopyAgentIssueReference,
                                                    formatTimestamp = { value ->
                                                        formatRaftTimestampLabel(value, inputs.timeContext).takeIf { it.isNotBlank() }
                                                    },
                                                    onAgentPlacementChanged = binding.onAgentPlacementChanged,
                                                    agentRuntime = summary?.runtime,
                                                    placesWithoutSource =
                                                        membersMigrationPlacesWithoutSource(
                                                            executionMode = summary?.executionMode,
                                                            blocked = inputs.agentStatusIndicatorState?.blocked
                                                                ?: agentBlockedState(member.agentBlockedReason),
                                                        ),
                                                    agentName = member.displayName.ifBlank { member.handle },
                                                    viewerUserId = inputs.currentUserId,
                                                    formatClock = { value ->
                                                        formatThreadTimeRevealLabel(value, inputs.timeContext).takeIf { it.isNotBlank() }
                                                    },
                                                    nowMillis = {
                                                        liveTime?.current
                                                        defaultNowMillis()
                                                    },
                                                    computerAgents = binding.computerAgents,
                                                    onOpenMigrationLog = binding.onOpenLog,
                                                    onInfoToast = binding.onInfoToast,
                                                    onOpenComputer = binding.onOpenComputer,
                                                    pageVisibleTick = inputs.presentation.pageVisibleTick,
                                                ),
                                            bottomPadding = 0.dp,
                                            inPanel = true,
                                            visible = computerExpanded,
                                            controller = migrationController,
                                        )
                                    }
                                },
                            )
                        }
                    } else {
                        null
                    },
                actionsCard =
                    if (!remoteProfile) {
                        {
                            val movingToServer = isActiveServerMove(inputs.serverMove)
                            AgentProfileV2ActionsGroup(
                                canManage = inputs.canManage,
                                deleted = inputs.deleted,
                                appManaged = inputs.managedByApp,
                                isExternalAgent = inputs.isExternalAgent,
                                computerOffline = computerOffline,
                                resolvedStatus = inputs.agentStatusIndicatorState,
                                lifecycleInFlight = inputs.lifecycleInFlight,
                                diagnosticActionState = inputs.effectiveDiagnosticActionState,
                                reportIssueOffered = inputs.reportIssueOffered,
                                onMove =
                                    if (showMigrationInRunsOn && !inputs.isExternalAgent && !movingToServer) {
                                        {
                                            if (!migrationController.open()) {
                                                onExpandComputerRow()
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                onMoveToServer =
                                    if (inputs.serverMoveEligible && inputs.serverMoveOffered && !inputs.rowMoving && !movingToServer) {
                                        inputs.onOpenServerMove
                                    } else {
                                        null
                                    },
                                onPauseAssistant = if (inputs.canPauseAssistant) inputs.onOpenPauseAssistant else null,
                                pauseAssistantBusy = inputs.pauseAssistantInFlight,
                                onRunLifecycleAction = inputs.onRunLifecycleAction,
                                onOpenRestartReset = inputs.onOpenRestartReset,
                                onCopyDiagnostics = inputs.onCopyDiagnostics,
                                onReportIssue = inputs.onOpenReportIssue,
                                cloudPause = cloudPause,
                                stoppedByPerson = stoppedByPerson,
                            )
                        }
                    } else {
                        null
                    },
                modifier = Modifier.padding(horizontal = MembersAgentProfileInset),
            )
        }

        item(key = "agent-v2-${member.id.value}-bottom-spacer") {
            Spacer(Modifier.height(if (directMessageEligible) 24.dp else 120.dp))
        }
    }

    if (directMessageEligible) {
        AgentProfileV2Footer(
            onMessage = inputs.actions.onOpenDirectMessage,
            messageLoading = inputs.actions.directMessageOpening,
            onCall = inputs.actions.onStartCall?.takeIf { !remoteProfile },
            bottomSafeArea = inputs.presentation.bottomSafeArea,
        )
    }
}

@Composable
private fun ColumnScope.AgentProfileV2PushedPage(
    page: AgentProfileV2Page,
    pushedReminderId: String?,
    inputs: AgentProfileV2Inputs,
    summary: AgentDetailSummary?,
    onBack: () -> Unit,
    onOpenReminder: (String) -> Unit,
    onOpenModelSettings: () -> Unit,
    pendingWorkersRequest: MembersAgentWorkersOpenRequest? = null,
    onConsumeWorkersRequest: ((Long) -> Unit)? = null,
) {
    val member = inputs.member
    val detail = inputs.detail
    if (page == AgentProfileV2Page.Reminders && pushedReminderId != null && inputs.reminderRuns?.enabled == true) {
        val runsInputs = inputs.reminderRuns
        val snapshot = detail?.remindersSnapshot
        val reminder = detail?.reminders?.firstOrNull { it.id == pushedReminderId }
        val remindersLoading =
            detail == null ||
                detail.fromSeed ||
                snapshot == null ||
                snapshot.loadState == AgentRemindersLoadState.Loading ||
                (!snapshot.includesFired && snapshot.loadState != AgentRemindersLoadState.Error)
        AgentProfileV2PushedPageHeader(
            title = stringResource(Res.string.member_tab_reminders),
            onBack = onBack,
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth().testTag("agent-profile-page-reminder")) {
            key(pushedReminderId) {
                ReminderDetailPage(
                    reminderId = pushedReminderId,
                    reminder = reminder,
                    loading = remindersLoading,
                    error = snapshot?.error.takeIf { snapshot?.loadState == AgentRemindersLoadState.Error },
                    onRetryList = runsInputs.onRetryList,
                    managedBy = snapshot?.managedBy,
                    timeContext = inputs.timeContext,
                    nowEpochMillis = runsInputs.nowEpochMillis,
                    onOpenMessageRef = inputs.actions.onOpenReminderMessage,
                    loadRuns = runsInputs.loadRuns,
                    resolveDmPeerName = runsInputs.resolveDmPeerName,
                    onOpenTask = runsInputs.onOpenTask,
                )
            }
        }
        return
    }
    val title =
        when (page) {
            AgentProfileV2Page.Activity -> stringResource(Res.string.member_tab_activity)
            AgentProfileV2Page.Runtime -> stringResource(Res.string.agent_profile_v2_row_runtime)
            AgentProfileV2Page.Skills -> stringResource(Res.string.member_section_skills)
            AgentProfileV2Page.Usage -> stringResource(Res.string.member_tab_usage)
            AgentProfileV2Page.Chat -> stringResource(Res.string.agent_profile_v2_row_chats)
            AgentProfileV2Page.Reminders -> stringResource(Res.string.member_tab_reminders)
            AgentProfileV2Page.Workspace -> stringResource(Res.string.member_section_workspace)
            AgentProfileV2Page.Integrations -> stringResource(Res.string.member_section_connected_apps)
        }

    AgentProfileV2PushedPageHeader(title = title, onBack = onBack)

    Box(modifier = Modifier.weight(1f).fillMaxWidth().testTag("agent-profile-page-${page.tabKey}")) {
        when (page) {
            AgentProfileV2Page.Activity -> {
                val pushedMachineId = summary?.machineId ?: member.membersComputerId
                val pushedComputerOffline =
                    (inputs.machineStatusRow(pushedMachineId) as? MembersMachineStatusRow.Machine)?.online == false
                val pushedWakeAskedAtMs by CloudComputerWakeAskedStore.askedAtMs.collectAsState()
                val pushedCloudPause =
                    inputs.offlineComputerInputs.machines
                        .firstOrNull { it.id == pushedMachineId }
                        ?.let { machine -> machine.cloudPause(wakeAskedAtMs = pushedWakeAskedAtMs[machine.id]) }
                val pushedHeld =
                    membersAgentHeldByOfflineComputer(
                        computerOffline = pushedComputerOffline,
                        indicator = inputs.agentStatusObservedState,
                        lifecycleStatus = summary?.status ?: member.agentLifecycleStatus,
                        external = member.isExternal || inputs.agentStatusObservedState?.external == true,
                    )
                MembersAgentActivityTab(
                    detail = detail,
                    serverId = inputs.currentServerId,
                    agentStatusIndicatorState = inputs.agentStatusObservedState,
                    heldByOfflineComputer = pushedHeld,
                    computerHold = agentComputerHold(computerOffline = pushedComputerOffline, cloudPause = pushedCloudPause),
                    loadState = inputs.agentActivityLoadState,
                    overview = inputs.activityOverview,
                    onOpenComputer = inputs.actions.onOpenComputer,
                    onOpenMessage = inputs.actions.onOpenActivityMessage,
                    diagnosticActionState = inputs.effectiveDiagnosticActionState,
                    onCopyDiagnostics = inputs.onCopyDiagnostics,
                    timeContext = inputs.timeContext,
                    onOpenUrl = inputs.actions.onOpenUrl,
                    autoScrollToLatest = !inputs.presentation.stableVisualCapture,
                    modifier = Modifier.fillMaxSize(),
                    subagentStop = inputs.activitySubagentStop,
                    workers = inputs.activityWorkers,
                    screen = inputs.activityScreen,
                    bottomSafeArea = inputs.presentation.bottomSafeArea,
                    active = true,
                    fetchEnabled = true,
                    pendingWorkersRequest = pendingWorkersRequest,
                    onConsumeWorkersRequest = onConsumeWorkersRequest,
                )
            }

            AgentProfileV2Page.Usage ->
                MembersAgentUsageTab(
                    agentId = member.id,
                    serverId = inputs.currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId),
                    agentsApiClient = inputs.agentsApiClient,
                    timeContext = inputs.timeContext,
                    onOpenComputer = inputs.actions.onOpenComputer,
                    state = inputs.usageTabState,
                    bottomSafeArea = inputs.presentation.bottomSafeArea,
                    fetchEnabled = true,
                    modifier = Modifier.fillMaxSize(),
                )

            AgentProfileV2Page.Runtime -> {
                val errorStrings = localizedErrorPresentationStrings()
                val canEdit = inputs.canManage && summary != null && inputs.agentProfileEditAuthority != null && !inputs.deleted
                val edit =
                    MembersAgentProfileEditInputs(
                        canEdit = canEdit,
                        canManage = inputs.runtimeEditorCanManage,
                        agentProfileEditAuthority = inputs.agentProfileEditAuthority,
                        agentDetailActions = inputs.agentDetailActions,
                        onUpdateAgentProfile = inputs.agentCallbacks.onUpdateAgentProfile,
                        onApplyAgentProfileResult = inputs.agentCallbacks.onApplyAgentProfileResult,
                        onUnavailableAction = inputs.actions.onUnavailableAction,
                        errorStrings = errorStrings,
                        runtimeEditorOpenRequested = inputs.runtimeEditorOpenRequested,
                        onRuntimeEditorOpenRequestHandled = inputs.onRuntimeEditorOpenRequestHandled,
                        onErrorToast = inputs.agentCallbacks.onErrorToast,
                    )
                LazyColumn(
                    modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding(),
                    verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
                ) {
                    item(key = "agent-v2-runtime-${member.id.value}") {
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset)) {
                            MembersAgentRuntimeConfigSection(
                                member = member,
                                summary = summary,
                                agentStatusIndicatorState = inputs.agentStatusIndicatorState,
                                edit = edit,
                                runtimeModels = inputs.runtimeModels,
                                createAgentFormStore = inputs.createAgentFormStore,
                                machineStatusRow = inputs.machineStatusRow,
                                onApplyAgentRuntimeConfigProjection = inputs.agentCallbacks.onApplyAgentRuntimeConfigProjection,
                            )
                            if (
                                membersShowsExternalAgentSetup(
                                    external = member.isExternal || summary?.isExternal == true || isExternalAgentRuntime(summary?.runtime),
                                    canManage = inputs.canManage,
                                    managedByAppInstallId = member.managedByAppInstallId,
                                )
                            ) {
                                when (membersExternalAgentSection(summary)) {
                                    MembersExternalAgentSection.Hosted ->
                                        summary?.hostedRuntime?.let { hostedRuntime ->
                                            MembersAgentHostedRuntimeSection(
                                                agentId = member.id,
                                                initial = hostedRuntime,
                                                agentsApiClient = inputs.agentsApiClient,
                                                paused = !member.assistantPausedAt.isNullOrBlank(),
                                            )
                                        }
                                    MembersExternalAgentSection.Setup ->
                                        inputs.agentsApiClient?.let { client ->
                                            MembersExternalAgentConnectionCard(
                                                agentId = member.id,
                                                name = summary?.displayName?.takeIf { it.isNotBlank() } ?: member.displayName,
                                                handle = summary?.name?.takeIf { it.isNotBlank() } ?: member.displayName,
                                                initialStatus = detail?.externalStatus,
                                                lastSeenAt = summary?.lastSeenAt,
                                                serverUrl = inputs.externalSetupServerUrl,
                                                agentsApiClient = client,
                                                timeContext = inputs.timeContext,
                                            )
                                        }
                                    MembersExternalAgentSection.NotKnownYet -> Unit
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(120.dp)) }
                }
            }

            AgentProfileV2Page.Skills ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding(),
                ) {
                    item(key = "agent-v2-skills-${member.id.value}") {
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset)) {
                            MembersAgentSkillsSectionHost(
                                agentId = member.id,
                                detail = detail,
                                agentsApiClient = inputs.agentsApiClient,
                                sharedAgentDetailStore = inputs.sharedAgentDetailStore,
                            )
                        }
                    }
                    item { Spacer(Modifier.height(120.dp)) }
                }

            AgentProfileV2Page.Chat ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding(),
                    verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
                ) {
                    item { Spacer(Modifier.height(RaftAppSpacing.Sm)) }
                    item(key = "agent-v2-chat-${member.id.value}") {
                        MembersAgentChatTab(
                            detail = detail,
                            currentServerId = inputs.currentServerId,
                            serverMembersState = inputs.serverMembersState,
                            timeContext = inputs.timeContext,
                            pageVisibleTick = inputs.presentation.pageVisibleTick,
                            modifier = Modifier.padding(horizontal = MembersPageInset),
                            agentDmPolicyEnabled = inputs.presentation.agentDmPolicyEnabled,
                            agentsApiClient = inputs.agentsApiClient,
                        )
                    }
                    item { Spacer(Modifier.height(120.dp)) }
                }

            AgentProfileV2Page.Reminders ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding(),
                    verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
                ) {
                    item { Spacer(Modifier.height(RaftAppSpacing.Sm)) }
                    item(key = "agent-v2-reminders-${member.id.value}") {
                        MembersAgentRemindersTab(
                            detail = detail,
                            timeContext = inputs.timeContext,
                            onOpenMessageRef = inputs.actions.onOpenReminderMessage,
                            runsInputs = inputs.reminderRuns?.withOnOpenReminder(onOpenReminder),
                            modifier = Modifier.padding(horizontal = MembersPageInset),
                        )
                    }
                    item { Spacer(Modifier.height(120.dp)) }
                }

            AgentProfileV2Page.Workspace ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding(),
                ) {
                    item(key = "agent-v2-workspace-${member.id.value}") {
                        MembersAgentWorkspaceTab(
                            treeState = inputs.workspaceTreeState,
                            expandedDirs = inputs.expandedWorkspaceDirs,
                            loadedDirs = inputs.loadedWorkspaceDirs,
                            loadingDirs = inputs.loadingWorkspaceDirs,
                            dirErrors = inputs.workspaceDirErrors,
                            workspacePath = membersAgentWorkspacePath(member.id.value, summary),
                            onCopyPath = inputs.agentCallbacks.onCopyAgentIssueReference,
                            onRefresh = inputs.onLoadWorkspaceRoot,
                            onToggleDirectory = inputs.onToggleWorkspaceDirectory,
                            onRetryDirectory = inputs.onRetryWorkspaceDirectory,
                            onSelectFile = inputs.onSelectWorkspaceFile,
                        )
                    }
                    item { Spacer(Modifier.height(120.dp)) }
                }

            AgentProfileV2Page.Integrations ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding(),
                    verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
                ) {
                    item(key = "agent-v2-apps-${member.id.value}") {
                        MembersAgentAppsTab(
                            agentId = member.id,
                            detail = detail,
                            timeContext = inputs.timeContext,
                            onOpenUrl = inputs.actions.onOpenUrl,
                            appEventsLoader = inputs.agentCallbacks.agentAppEventsLoader,
                            appEventLoader = inputs.agentCallbacks.agentAppEventLoader,
                            appAccess = inputs.remoteControls?.appAccess,
                            appEventsState = inputs.appEventsState,
                            fetchEnabled = true,
                            modifier = Modifier.padding(horizontal = MembersAgentProfileInset),
                        )
                    }
                    item { Spacer(Modifier.height(120.dp)) }
                }
        }
    }
}

@Composable
private fun rememberAgentProfileV2TokenUsage7dValue(
    agentId: build.raft.app.model.MemberId,
    serverId: ServerId?,
    agentsApiClient: RaftAgentsApiClient?,
    timeContext: RaftTimeContext,
    usageTabState: MembersAgentUsageTabState,
    enabled: Boolean,
): String? {
    val template = stringResource(Res.string.agent_profile_v2_usage_last_7_days, "%1\$s")
    if (!enabled) return null
    val today = rememberAgentUsageUtcToday(timeContext)
    val requestWindow = remember(today) { agentUsageRequestWindow(AgentUsageRange.Days7.days, today) }
    val cacheKey = "${serverId?.value.orEmpty()}\u0000${agentId.value}\u0000${requestWindow.from}\u0000${requestWindow.to}"
    var response by remember(cacheKey) { mutableStateOf<AgentUsageResponse?>(usageTabState.cachedResponses[cacheKey]) }

    LaunchedEffect(cacheKey, agentsApiClient, enabled) {
        if (!enabled || serverId == null || agentsApiClient == null) return@LaunchedEffect
        val existing = usageTabState.cachedResponses[cacheKey]
        if (existing != null) {
            response = existing
            return@LaunchedEffect
        }
        val result =
            try {
                agentsApiClient.agentUsage(
                    serverId = serverId,
                    from = requestWindow.from,
                    to = requestWindow.to,
                    agentId = agentId,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                DataResult.Error(ScreenError("agent_usage_load_failed"))
            }
        if (result is DataResult.Content) {
            usageTabState.cachedResponses[cacheKey] = result.data
            response = result.data
        }
    }

    return remember(response, agentId.value, template) {
        agentProfileV2TokenUsage7dValue(
            response = response,
            agentId = agentId.value,
            template = template,
        )
    }
}

private fun buildArchiveInputs(inputs: AgentProfileV2Inputs): MembersAgentArchiveInputs =
    MembersAgentArchiveInputs(
        loadArchive = { id ->
            inputs.agentsApiClient?.agentArchive(id)
                ?: DataResult.Error(ScreenError(code = "archive_unavailable", retryable = false))
        },
        deleteWorkspace = { id ->
            inputs.agentsApiClient?.deleteAgentArchiveWorkspace(id)
                ?: DataResult.Error(ScreenError(code = "archive_unavailable", retryable = false))
        },
        memberNameByUserId = { userId ->
            val serverId = inputs.currentServerId
            if (serverId.isNullOrBlank()) {
                null
            } else {
                inputs.serverMembersState
                    .entryFor(ServerId(serverId))
                    ?.members
                    ?.firstOrNull { it.id.value == userId }
                    ?.displayName
            }
        },
        serverMoveEnabled = inputs.serverMoveOffered,
        loadServerMove = inputs.serverMoveDataSource?.let { ds -> { id -> ds.fetchServerMove(id) } },
        onOpenMovedAgent = { to ->
            agentServerMoveTargetUrl(inputs.externalSetupServerUrl, to)?.let(inputs.actions.onOpenUrl)
        },
    )

private fun buildCardOriginInputs(inputs: AgentProfileV2Inputs): MembersAgentCardOriginInputs =
    MembersAgentCardOriginInputs(
        memberById = { id ->
            inputs.currentServerId?.takeIf { it.isNotBlank() }?.let { serverId ->
                inputs.serverMembersState.entryFor(ServerId(serverId))?.membersById?.get(id)
            }
        },
        cancelLogin =
            inputs.agentsApiClient?.let { client ->
                { id -> client.cancelExternalAgentLogin(id) }
            },
    )
