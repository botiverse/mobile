package build.raft.app.members

import build.raft.app.data.agentOffersLounge
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.data.agentBlockedState
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.shell.LocalRaftProfileAgentTabReport
import build.raft.app.thread.dispatch
import build.raft.app.thread.formatThreadTimeRevealLabel
import build.raft.app.thread.formatTimestampLabel
import build.raft.app.thread.icon
import build.raft.app.traceId
import build.raft.app.userFacingErrorCodeMessage
import build.raft.app.userFacingMessage
import androidx.compose.runtime.setValue
import build.raft.app.components.RaftUiControlledMenu
import build.raft.app.components.RaftUiMenuItem
import build.raft.app.components.TabPager
import build.raft.app.components.TabPagerGesturePolicy
import build.raft.app.currentRaftTimeContextProvider
import build.raft.app.data.AccountDescriptionUpdateResult
import build.raft.app.agents.AgentRevealMoveEffect
import build.raft.app.agents.AgentRevealMoveSignals
import build.raft.app.agents.AgentServerMoveDialog
import build.raft.app.agents.AgentServerMoveStatus
import build.raft.app.agents.LocalAgentMigrationReadHub
import build.raft.app.agents.rememberAgentServerMoveState
import build.raft.app.data.AgentServerMoveDataSource
import build.raft.app.data.AgentServerMoveErrorCodes
import build.raft.app.data.agentServerMoveTargetUrl
import build.raft.app.data.isActiveServerMove
import build.raft.app.data.isAgentServerMoveShown
import build.raft.app.data.AgentMigrationIntent
import build.raft.app.data.AgentMigrationReadHub
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.AgentMigrationStore
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.raftProGateDecision
import build.raft.app.externalAgentDetailIndicator
import build.raft.app.iconName
import build.raft.app.isBillingExhausted
import build.raft.app.isError
import build.raft.app.localized
import build.raft.app.localizedErrorPresentationStrings
import build.raft.app.members.iconName
import build.raft.app.members.localized
import build.raft.app.members.profilev2.AgentProfileV2Content
import build.raft.app.members.profilev2.AgentProfileV2Inputs
import build.raft.app.members.reminders.MembersAgentRemindersRunsInputs
import build.raft.app.data.AgentTurnStopFeedback
import build.raft.app.data.AgentSubagentStopFeedback
import build.raft.app.data.AgentSubagentStopIntent
import build.raft.app.data.AgentSubagentStopState
import build.raft.app.data.AgentAppGrantsRevokeStore
import build.raft.app.data.AgentSubagentStopStore
import build.raft.app.data.AgentWorkerTimelineStore
import build.raft.app.data.AgentScreenStore
import build.raft.app.data.AgentWorkersIntent
import build.raft.app.data.AgentWorkersState
import build.raft.app.data.AgentWorkersStore
import build.raft.app.data.canStopAgentSubagents
import build.raft.app.data.canStopAgentWorkers
import build.raft.app.data.AgentPauseAssistantResult
import build.raft.app.data.AgentTurnStopIntent
import build.raft.app.data.AgentTurnStopState
import build.raft.app.data.AgentTurnStopStore
import build.raft.app.data.canPausePersonalAssistant
import build.raft.app.data.canStopAgentTurn
import build.raft.app.data.toAgentTurnStopFeedback
import build.raft.app.data.PlatformFile
import build.raft.app.data.AgentArchiveWorkspaceChoice
import build.raft.app.data.AgentIssueReportResult
import build.raft.app.data.RaftPrivacyMode
import build.raft.app.data.RaftTelemetryPrivacy
import build.raft.app.data.agentIssueReportAllowed
import build.raft.app.data.AgentIssueTranscriptRequestState
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentScopeSet
import build.raft.app.data.AgentLifecycleActionResult
import build.raft.app.data.AgentWorkspaceChildrenSnapshot
import build.raft.app.data.AgentWorkspaceTreeSnapshot
import build.raft.app.data.AgentProfileUpdateRequest
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.KeyValueAgentPanelTabOrderPreferenceRepository
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.SharedAgentDetailActions
import build.raft.app.data.SharedAgentDetailIntent
import build.raft.app.data.SharedAgentDetailStore
import build.raft.app.data.SharedAgentIssueReportRequest
import build.raft.app.data.CloudComputerWakeAskedStore
import build.raft.app.data.MachineCloudPause
import build.raft.app.data.agentComputerHold
import build.raft.app.data.agentRuntimeControls
import build.raft.app.data.cloudPause
import build.raft.app.data.isAuthSessionBlocker
import build.raft.app.data.isMachineOfflineRefusal
import build.raft.app.data.isStartPendingRefusal
import build.raft.app.data.reconcileAgentStartResult
import build.raft.app.data.ScreenError
import build.raft.app.data.SettingsServerActionResult
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.SharedCreateAgentFormStore
import build.raft.app.data.SharedServerMembersState
import build.raft.app.model.AgentProfile
import build.raft.app.model.AgentStatus
import build.raft.app.model.RuntimeConfig
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.openRaftFilePreviewPage
import build.raft.app.raftDisplayUppercase
import build.raft.app.raftPlatformTabPagerStartEdgeInsetDp
import build.raft.app.raftPlatformTabPagerSwipeEnabled
import build.raft.app.rememberRaftAgentStatusIndicatorState
import build.raft.app.resolve
import build.raft.app.model.RaftWorkspaceNode
import build.raft.app.model.RaftTimeContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.unit.dp
import build.raft.app.AgentMigrationComputer
import build.raft.app.AgentMigrationComputerAgents
import build.raft.app.AgentMigrationSection
import build.raft.app.AgentMigrationSectionInputs
import build.raft.app.AgentRuntimeErrorDisplay
import build.raft.app.EmptyRaftAgentStatusResolver
import build.raft.app.ExternalAgentDetailCaption
import build.raft.app.MemberDetailAccessMode
import build.raft.app.MembersAgentLifecycleAction
import build.raft.app.RaftAgentStatusIndicatorState
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftCenteredLoading
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPopoverAnchor
import build.raft.app.RaftPopoverAnchorResolver
import build.raft.app.RaftUnifiedDialog
import build.raft.app.agentRuntimeErrorDisplayText
import build.raft.app.agentWorkspaceLazyPreviewPayload
import build.raft.app.compat.pager.Pager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import build.raft.app.data.map
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.selected

private data class MembersAgentActionState(
    val action: MembersAgentLifecycleAction,
    val inProgress: Boolean,
    val error: ScreenError? = null,
    val successLabel: String? = null
)

/**
 * Detail-page dot + caption for an external agent. Tiers mirror web
 * `AgentStatusBadge`; the caption is localized here because the pure mapping
 * ([externalAgentDetailIndicator]) must stay free of string resources.
 * A missing status (non-external, 403, failure) renders plain cyan "External".
 */
@Composable
private fun rememberExternalAgentDetailIndicatorState(
    detail: AgentDetailSnapshot?,
    timeContext: RaftTimeContext
): RaftAgentStatusIndicatorState {
    val externalStatus = detail?.externalStatus
    // task #410: lastSeenAt comes from the detail summary (GET /agents/:id
    // carries it for external agents) and realtime agent:seen updates it in
    // SharedAgentDetailStore — no extra request.
    val lastSeenAt = detail?.summary?.lastSeenAt
    val now = timeContext.nowEpochMillis ?: remember(externalStatus) { defaultNowMillis() }
    val indicator = remember(externalStatus, lastSeenAt, now) {
        externalAgentDetailIndicator(externalStatus, now, lastSeenAt)
    }
    val hostedLabel = detail?.summary?.hostedRuntime?.let { hostedRuntimeStateLabel(it) }
    // A cloud agent has no setup for a person to finish: its provisioning state instead.
    val label =
        hostedLabel?.takeIf {
            indicator.caption == ExternalAgentDetailCaption.SetupRequired ||
                indicator.caption == ExternalAgentDetailCaption.NotConfigured
        } ?: when (val caption = indicator.caption) {
            ExternalAgentDetailCaption.External -> stringResource(Res.string.member_external_status)
            ExternalAgentDetailCaption.Online -> stringResource(Res.string.member_external_online)
            ExternalAgentDetailCaption.SetupRequired -> stringResource(Res.string.member_external_setup_required)
            ExternalAgentDetailCaption.Active -> stringResource(Res.string.member_external_active)
            is ExternalAgentDetailCaption.LastActivity ->
                membersStringTemplate(Res.string.member_external_last_activity)
                    .membersFormat(timeContext.formatTimestampLabel(caption.iso).ifBlank { caption.iso })
            is ExternalAgentDetailCaption.LastSeen ->
                membersStringTemplate(Res.string.member_external_last_seen)
                    .membersFormat(timeContext.formatTimestampLabel(caption.iso).ifBlank { caption.iso })
            ExternalAgentDetailCaption.NoRaftActivity -> stringResource(Res.string.member_external_no_raft_activity)
            ExternalAgentDetailCaption.NotConfigured -> stringResource(Res.string.member_external_not_configured)
        }
    return indicator.state.copy(label = label)
}

/**
 * The live `agent:activity` detail the web visual fixture seeds for every agent-detail case
 * (VisualTestingCases primeAgentDetailStores `agentActivities`): the profile hero's status chip
 * shows it to a viewer who may see private surfaces.
 */
private const val MembersAgentDetailVisualLiveActivityDetail = "Capturing deterministic profile state"

private fun RaftAgentStatusIndicatorState.withMembersAgentDetailVisualLiveActivity(
    detail: String? = MembersAgentDetailVisualLiveActivityDetail
): RaftAgentStatusIndicatorState =
    if (status == AgentStatus.Working && !external && !detail.isNullOrBlank()) copy(label = detail) else this

/**
 * Parameter holders for [MembersDetailContent] (task #1130): the composable took 53 parameters,
 * past the same 31-per-int `$changed` / `$default` mask boundary as [MembersAgentProfileTab].
 * Same shape and same caveats as [MembersAgentRuntimeModelInputs]: plain unstable classes,
 * behaviour unchanged, no `@Stable` / `@Immutable` later.
 */
internal class MembersHumanRoleInputs(
    val humanActorRole: String? = null,
    val humanOwnerCount: Int? = null,
    val humanAccessMode: MemberDetailAccessMode = MemberDetailAccessMode.LocalFull,
    val onUpdateHumanRole: (suspend (String, MembersHumanServerRole) -> DataResult<SettingsServerActionResult>)? = null,
    val onUpdateHumanDescription: (suspend (String?) -> DataResult<AccountDescriptionUpdateResult>)? = null,
    val onApplyHumanDescription: ((String?) -> Unit)? = null,
    val onUploadOwnAvatar: (suspend () -> DataResult<build.raft.app.data.AccountSettingsSnapshot>)? = null,
    val onApplyOwnAvatar: ((String?) -> Unit)? = null,
)

internal class MembersAgentDetailCallbacks(
    val onUpdateAgentProfile: (suspend (AgentProfileUpdateRequest) -> DataResult<MemberProfile>)?,
    /** `bridge.errorToast`: an error toast with the failed request's trace ID; null: a plain toast. */
    val onErrorToast: ((String, ScreenError) -> Unit)? = null,
    val onApplyAgentProfileResult: (MemberProfile) -> Unit = {},
    val onApplyAgentRuntimeConfigProjection:
        suspend (MembersAgentProfileEditAuthority, RuntimeConfig, Boolean?) -> Boolean = { _, _, _ -> false },
    val onUploadAgentAvatar: (suspend (MemberId, PlatformFile) -> DataResult<MemberProfile>)?,
    val onPickAgentAvatarFile: suspend () -> DataResult<PlatformFile> = { DataResult.Empty(EmptyReason.NoMembers) },
    val onAgentLifecycleAction: (suspend (MemberId, MembersAgentLifecycleAction, AgentArchiveWorkspaceChoice) -> DataResult<AgentLifecycleActionResult>)?,
    val agentWorkspaceTreeLoader: (suspend (MemberId) -> DataResult<AgentWorkspaceTreeSnapshot>)?,
    val agentWorkspaceChildrenLoader: (suspend (MemberId, String) -> DataResult<AgentWorkspaceChildrenSnapshot>)?,
    /** The Apps tab's App events (web AgentAppEventsSection); null hides nothing, it just loads none. */
    val agentAppEventsLoader: MembersAgentAppEventsLoader? = null,
    val agentAppEventLoader: MembersAgentAppEventLoader? = null,
    val onCopyAgentDiagnostics: (String) -> Unit,
    val onCopyAgentIssueReference: (String) -> Unit = onCopyAgentDiagnostics,
    val onReportAgentIssue: (suspend (SharedAgentIssueReportRequest) -> DataResult<AgentIssueReportResult>)?,
    /** Opens a report's feedback ticket (Settings › Feedback on that ticket); null hides View Ticket. */
    val onOpenFeedbackTicket: ((String) -> Unit)? = null
)

/** Web `stopSubagentWithFeedback`'s toasts, one per outcome. */
internal class MembersAgentSubagentStopMessages(
    private val interrupted: String,
    private val notRunning: String,
    private val unsupported: String,
    private val upgradeRequired: String,
    private val computerOffline: String,
    private val failed: String
) {
    fun messageFor(feedback: AgentSubagentStopFeedback): String =
        when (feedback) {
            AgentSubagentStopFeedback.Interrupted -> interrupted
            AgentSubagentStopFeedback.NotRunning -> notRunning
            AgentSubagentStopFeedback.Unsupported -> unsupported
            is AgentSubagentStopFeedback.UpgradeRequired -> upgradeRequired
            is AgentSubagentStopFeedback.ComputerOffline -> computerOffline
            is AgentSubagentStopFeedback.Failed -> failed
        }
}

/** The failed request behind [this] feedback, for its trace ID; null for an answer. */
internal fun AgentSubagentStopFeedback.serverError(): ScreenError? =
    when (this) {
        is AgentSubagentStopFeedback.UpgradeRequired -> error
        is AgentSubagentStopFeedback.ComputerOffline -> error
        is AgentSubagentStopFeedback.Failed -> error
        AgentSubagentStopFeedback.Interrupted,
        AgentSubagentStopFeedback.NotRunning,
        AgentSubagentStopFeedback.Unsupported -> null
    }

@Composable
private fun membersAgentSubagentStopMessages(): MembersAgentSubagentStopMessages =
    MembersAgentSubagentStopMessages(
        interrupted = stringResource(Res.string.member_activity_subagents_stop_interrupted),
        notRunning = stringResource(Res.string.member_activity_subagents_stop_not_running),
        unsupported = stringResource(Res.string.member_activity_subagents_stop_unsupported),
        upgradeRequired = stringResource(Res.string.member_activity_subagents_stop_upgrade_required),
        // Web: the stop-turn refusal's own words (`agent.detail.stopTurn.computerOffline`).
        computerOffline = stringResource(Res.string.agent_stop_turn_computer_offline),
        failed = stringResource(Res.string.member_activity_subagents_stop_failed)
    )

/** Agent remote controls the detail page offers beyond the lifecycle actions (web parity). */
internal class MembersAgentRemoteControls(
    /** The viewer's role on the agent's server; mirrors the server capability matrix. */
    val serverRole: String?,
    val turnStopStore: AgentTurnStopStore?,
    /** Server owner/admin pause of another member's personal assistant (`POST /agents/:id/interrupt-turn`). */
    val pauseAssistant: (suspend (MemberId) -> DataResult<AgentPauseAssistantResult>)? = null,
    val migration: MembersAgentMigrationBinding? = null,
    /** Stop one running sub-agent from the Activity tab's Sub-agents view (web stopSubagent). */
    val subagentStopStore: AgentSubagentStopStore? = null,
    /** Worker v1 (`worker_v1` on for a Computer agent): Activity › Workers panel store; null when flag off or external. */
    val workersStore: AgentWorkersStore? = null,
    /** Worker v1 observability: one launch's timeline pushed inside the Workers panel; null when flag off or external. */
    val workerTimelineStore: AgentWorkerTimelineStore? = null,
    /** Bottega Screen view (`agent_runtime_oar_bottega` on for a Bottega agent): Activity › Screen store; null when off. */
    val screenStore: AgentScreenStore? = null,
    /** The Apps tab's Revoke access and per-grant Revoke (web AgentAppAccessTab); null offers neither. */
    val appAccess: MembersAgentAppAccessBinding? = null,
    /** Server-move API (`agent_server_move_v0`, slock #19920/#19923); null hides/disables server moves. */
    val serverMoveDataSource: AgentServerMoveDataSource? = null,
)

/** The Apps tab's revoke store, pending request actions, Grant access callbacks, MCP Apps host, and who may use them (web AgentDetailPanel `canManageAgentAccess`). */
internal class MembersAgentAppAccessBinding(
    val store: AgentAppGrantsRevokeStore,
    val canManage: (AgentDetailSnapshot?) -> Boolean,
    val onApproveRequest: (suspend (agentId: build.raft.app.model.MemberId, requestId: String) -> build.raft.app.data.DataResult<Unit>)? = null,
    val onDenyRequest: (suspend (agentId: build.raft.app.model.MemberId, requestId: String) -> build.raft.app.data.DataResult<Unit>)? = null,
    val onLoadGrantableApps: (suspend (agentId: build.raft.app.model.MemberId) -> build.raft.app.data.DataResult<List<build.raft.app.data.AgentGrantableApp>>)? = null,
    val onGrantAppAccess: (suspend (agentId: build.raft.app.model.MemberId, clientId: String, scopes: List<String>) -> build.raft.app.data.DataResult<Unit>)? = null,
    val mcpApps: MembersAgentMcpAppsHost? = null,
)

/** The migration section's store and page-level inputs (web AgentMigrationSection). */
internal class MembersAgentMigrationBinding(
    val store: AgentMigrationStore,
    val hostedAvailable: Boolean,
    val computers: List<AgentMigrationComputer>,
    val onOpenBilling: () -> Unit,
    val onAgentPlacementChanged: () -> Unit,
    /** The agents on each computer, for a target's details (its avatars open their profiles). */
    val computerAgents: AgentMigrationComputerAgents? = null,
    /** The server's migration log, opened on this agent; null for anyone but owners and admins. */
    val onOpenLog: (() -> Unit)? = null,
    /** Info toast for non-blocking migration notices such as an unverified preflight. */
    val onInfoToast: ((String) -> Unit)? = null,
    /** Opens a target computer's detail page from the Move dialog's info card title link. */
    val onOpenComputer: ((String) -> Unit)? = null,
    /** Shell-scoped shared migration read hub (`botiverse/slock#19917`). */
    val readHub: AgentMigrationReadHub? = null,
) {
    fun withStore(nextStore: AgentMigrationStore): MembersAgentMigrationBinding =
        MembersAgentMigrationBinding(
            store = nextStore,
            hostedAvailable = hostedAvailable,
            computers = computers,
            onOpenBilling = onOpenBilling,
            onAgentPlacementChanged = onAgentPlacementChanged,
            computerAgents = computerAgents,
            onOpenLog = onOpenLog,
            onInfoToast = onInfoToast,
            onOpenComputer = onOpenComputer,
            readHub = readHub,
        )
}

@Composable
private fun membersAgentTurnStopMessages(): Map<AgentTurnStopFeedback, String> =
    mapOf(
        AgentTurnStopFeedback.Interrupted to stringResource(Res.string.agent_stop_turn_interrupted),
        AgentTurnStopFeedback.Restarted to stringResource(Res.string.agent_stop_turn_restarted),
        AgentTurnStopFeedback.NotRunning to stringResource(Res.string.agent_stop_turn_not_running),
        AgentTurnStopFeedback.ComputerOffline to stringResource(Res.string.agent_stop_turn_computer_offline),
        AgentTurnStopFeedback.Failed to stringResource(Res.string.agent_stop_turn_failed)
    )

internal class MembersDetailActions(
    val onBack: () -> Unit,
    val onOpenDirectMessage: () -> Unit,
    /** A Message tap waits on the server: the button shows its loading state. */
    val directMessageOpening: Boolean = false,
    val onOpenComputer: (() -> Unit)? = null,
    /** Opens any Computer by its machineId (e.g. from the agent not-taken notice); null leaves names unlinked. */
    val onOpenComputerById: ((String) -> Unit)? = null,
    /** Opens an App bot's owning App installed detail (`?installed_app=`, slock #14286); null when unavailable. */
    val onOpenManagedApp: (() -> Unit)? = null,
    val onCopyMemberId: () -> Unit,
    val onRemoveMember: (() -> Unit)? = null,
    /** Promote to server member, for a Guest an owner/admin may make a member (web HumanProfileActions). */
    val onPromoteGuest: (() -> Unit)? = null,
    /** The promotion is in flight: the button is disabled. */
    val promotingGuest: Boolean = false,
    val onOpenUrl: (String) -> Unit,
    val onOpenReminderMessage: (String) -> Unit = {},
    /** Opens a message the agent Activity overview names, by channel and message id. */
    val onOpenActivityMessage: (channelId: String, messageId: String) -> Unit = { _, _ -> },
    /** Resolves and opens a message named by a Worker timeline `"View message"` link. */
    val onOpenWorkerTimelineMessage: ((messageId: String) -> Unit)? = null,
    val onUnavailableAction: (String) -> Unit,
    /** Opens the profile of an agent listed under a human's Created Agents. */
    val onOpenCreatedAgent: ((AgentProfile) -> Unit)? = null,
    /** Opens the profile of the human or agent listed as this agent's Creator. */
    val onOpenCreatorProfile: ((MemberProfile) -> Unit)? = null,
    /**
     * Starts a Codex Realtime voice call to this agent (#wg-mobile-sync:#480). Null when the flag is off,
     * this platform has no transport, or the viewer may not call the agent (agentVoiceCallEntry.ts).
     */
    val onStartCall: (() -> Unit)? = null,
    /**
     * Agent Lounge v0: opens this agent's Lounge. Null when Lounges are off here (flag, Guest); the
     * profile also hides it for a deleted agent, a personal assistant and a remote profile.
     */
    val onOpenLounge: (() -> Unit)? = null,
    val loungeOpening: Boolean = false
)

internal fun readStoredMembersAgentPanelTabOrder(serverId: String): List<String>? =
    KeyValueAgentPanelTabOrderPreferenceRepository(raftSharedPreferenceStore()).readOrder(serverId)

internal class MembersAgentDetailPresentation(
    val pageVisibleTick: Int = 0,
    /** Bottom system/tab-bar safe area so floating pills and scroll lists clear Android 3-button nav & iOS home indicator. */
    val bottomSafeArea: androidx.compose.ui.unit.Dp = 0.dp,
    val initialVisualMode: MembersAgentDetailVisualMode = MembersAgentDetailVisualMode.Profile,
    val initialAgentTab: MembersAgentDetailTab? = null,
    /** Opened from a reminder system notice (`reminder_runs_v0`): pushes that reminder over Reminders in Profile v2. */
    val initialReminderId: String? = null,
    /** Reminder runs view inputs when `reminder_runs_v0` is enabled. */
    val reminderRuns: MembersAgentRemindersRunsInputs? = null,
    /** A Members row's Edit agent: open the runtime editor once it can (as Change model does). */
    val openRuntimeEditor: Boolean = false,
    val agentPanelTabOrder: List<String> = emptyList(),
    /** False while a cold-start open still waits for the user's tab order (task #22). */
    val agentPanelTabOrderReady: Boolean = true,
    val onAgentPanelTabOrderChange: ((List<MembersAgentDetailTab>) -> Unit)? = null,
    val initialAgentScopeSet: AgentScopeSet? = null,
    val stableVisualCapture: Boolean = false,
    /**
     * The live `agent:activity` detail a visual capture's hero chip shows for a working agent. The
     * component pages (VisualTestingCases) seed [MembersAgentDetailVisualLiveActivityDetail]; the
     * real-route captures (react-provider.spec) show the agent's own `activityDetail`.
     */
    val visualLiveActivityDetail: String? = MembersAgentDetailVisualLiveActivityDetail,
    /**
     * `RAFT_PRIVACY_MODE` for the current environment (process-wide [RaftTelemetryPrivacy]): Report
     * issue is offered, and its bundle sent, only while it is [RaftPrivacyMode.Off]. Visual
     * fixtures pin it off.
     */
    val privacyMode: StateFlow<RaftPrivacyMode> = RaftTelemetryPrivacy.state,
    /** Synchronous frame-0 reader for on-device persisted tab order preferences (#649). */
    val localTabOrderReader: ((String) -> List<String>?)? = ::readStoredMembersAgentPanelTabOrder,
    /** Server flag `agent_profile_v2` (#wg-mobile-sync:#557, default OFF): grouped agent profile. */
    val agentProfileV2Enabled: Boolean = false,
    /** `agent_dm_policy_v0` on for this server: Channels & DMs shows the agent's Can send / Can receive. */
    val agentDmPolicyEnabled: Boolean = false,
    /** `agent_server_move_v0` on for this server: Move to another server entry & archived Moved to row. */
    val agentServerMoveEnabled: Boolean = false,
    /** `computer_allowed_users_v0` on for this server: shows which Computers did not take this agent. */
    val computerAllowedUsersEnabled: Boolean = false,
    /** At least one member-owned Computer (`placementEditor == "attacher"`) is listed on this server (slock #20326). */
    val hasMemberOwnComputer: Boolean = false,
    /** Visible Computers on this server where this viewer can place agents (`canPlaceAgents != false`, slock #20326). */
    val notTakenPlaceableMachineIds: Set<String> = emptySet(),
)

@Composable
internal fun MembersDetailContent(
    member: MemberProfile,
    currentUserId: String? = null,
    currentServerId: String? = null,
    serverMembersState: SharedServerMembersState = SharedServerMembersState(),
    agentDetailState: MembersAgentDetailLoadState,
    agentActivityLoadState: MembersAgentActivityLoadState = MembersAgentActivityLoadState.Idle,
    /** Activity tab per-turn Overview; null (flag off or no access) keeps the raw log only. */
    activityOverview: MembersAgentActivityOverviewBinding? = null,
    runtimeModels: MembersAgentRuntimeModelInputs = MembersAgentRuntimeModelInputs(),
    createAgentFormStore: SharedCreateAgentFormStore? = null,
    agentProfileEditAuthority: MembersAgentProfileEditAuthority? = null,
    canViewPrivateAgentSurfaces: (MemberProfile, AgentDetailSnapshot?) -> Boolean,
    canManageAgent: (MemberProfile, AgentDetailSnapshot?) -> Boolean,
    /** Task #259: resolves the machine status row from the computers store. No default on purpose -- a silent fallback here is the #253 shape. */
    machineStatusRow: (machineId: String?) -> MembersMachineStatusRow,
    /** Computers-store snapshot and server command context for [MembersAgentComputerOfflineCard]. */
    offlineComputerInputs: MembersAgentOfflineComputerInputs = MembersAgentOfflineComputerInputs(),
    actions: MembersDetailActions,
    humanRole: MembersHumanRoleInputs = MembersHumanRoleInputs(),
    agentDetailActions: SharedAgentDetailActions? = null,
    agentCallbacks: MembersAgentDetailCallbacks,
    timeContext: RaftTimeContext,
    sharedAgentDetailStore: SharedAgentDetailStore? = null,
    presentation: MembersAgentDetailPresentation = MembersAgentDetailPresentation(),
    accessMode: MemberDetailAccessMode = MemberDetailAccessMode.LocalFull,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    // #89: forwarded to the Permissions tab so it can call
    // `agentScopes` / `updateAgentScopes` / `resetAgentScopes`. When null
    // the Permissions tab renders the "Failed to load agent permissions" error banner.
    agentsApiClient: build.raft.app.data.RaftAgentsApiClient? = null,
    externalSetupServerUrl: String? = null,
    remoteControls: MembersAgentRemoteControls? = null
) {
    val humanActorRole = humanRole.humanActorRole
    val humanOwnerCount = humanRole.humanOwnerCount
    val humanAccessMode = humanRole.humanAccessMode
    val onUpdateHumanRole = humanRole.onUpdateHumanRole
    val onUpdateAgentProfile = agentCallbacks.onUpdateAgentProfile
    val onApplyAgentProfileResult = agentCallbacks.onApplyAgentProfileResult
    val onApplyAgentRuntimeConfigProjection = agentCallbacks.onApplyAgentRuntimeConfigProjection
    val onAgentErrorToast = agentCallbacks.onErrorToast
    val onUploadAgentAvatar = agentCallbacks.onUploadAgentAvatar
    val onPickAgentAvatarFile = agentCallbacks.onPickAgentAvatarFile
    val onAgentLifecycleAction = agentCallbacks.onAgentLifecycleAction
    val agentWorkspaceTreeLoader = agentCallbacks.agentWorkspaceTreeLoader
    val agentAppEventsLoader = agentCallbacks.agentAppEventsLoader
    val agentAppEventLoader = agentCallbacks.agentAppEventLoader
    val agentWorkspaceChildrenLoader = agentCallbacks.agentWorkspaceChildrenLoader
    val onCopyAgentDiagnostics = agentCallbacks.onCopyAgentDiagnostics
    val onCopyAgentIssueReference = agentCallbacks.onCopyAgentIssueReference
    val onOpenFeedbackTicket = agentCallbacks.onOpenFeedbackTicket
    val onReportAgentIssue = agentCallbacks.onReportAgentIssue
    val onBack = actions.onBack
    val onOpenDirectMessage = actions.onOpenDirectMessage
    val onOpenComputer = actions.onOpenComputer
    val onCopyMemberId = actions.onCopyMemberId
    val onRemoveMember = actions.onRemoveMember
    val onOpenUrl = actions.onOpenUrl
    val onOpenReminderMessage = actions.onOpenReminderMessage
    val onOpenActivityMessage = actions.onOpenActivityMessage
    val onUnavailableAction = actions.onUnavailableAction
    val onOpenCreatedAgent = actions.onOpenCreatedAgent
    val pageVisibleTick = presentation.pageVisibleTick
    val initialVisualMode = presentation.initialVisualMode
    val initialAgentTab = presentation.initialAgentTab
    val syncLocalAgentPanelTabOrder =
        remember(
            member.kind,
            currentServerId,
            presentation.agentPanelTabOrderReady,
            presentation.agentPanelTabOrder,
            presentation.localTabOrderReader,
        ) {
            if (
                member.kind == MemberKind.Agent &&
                !presentation.agentPanelTabOrderReady &&
                presentation.agentPanelTabOrder.isEmpty() &&
                !currentServerId.isNullOrBlank()
            ) {
                presentation.localTabOrderReader?.invoke(currentServerId)
            } else {
                null
            }
        }
    val agentPanelTabOrder =
        if (presentation.agentPanelTabOrder.isNotEmpty()) {
            presentation.agentPanelTabOrder
        } else {
            syncLocalAgentPanelTabOrder.orEmpty()
        }
    val agentPanelTabOrderReady =
        presentation.agentPanelTabOrderReady ||
            presentation.agentPanelTabOrder.isNotEmpty() ||
            syncLocalAgentPanelTabOrder != null
    val onAgentPanelTabOrderChange = presentation.onAgentPanelTabOrderChange
    val initialAgentScopeSet = presentation.initialAgentScopeSet
    val stableVisualCapture = presentation.stableVisualCapture
    val errorStrings = localizedErrorPresentationStrings()
    val detail = (agentDetailState as? MembersAgentDetailLoadState.Content)?.detail
    val managementUnavailable = stringResource(Res.string.member_error_action_unavailable)
    val issueReportingUnavailable = stringResource(Res.string.member_error_issue_unavailable)
    val avatarEditingUnavailable = stringResource(Res.string.member_error_avatar_edit_unavailable)
    val permissionErrorTemplate = membersStringTemplate(Res.string.member_error_permission)
    val diagnosticsCopied = stringResource(Res.string.member_action_diagnostics_copied)
    val startFailedFallback = stringResource(Res.string.member_error_start_agent)
    val stopFailedFallback = stringResource(Res.string.member_error_stop_agent)
    val archiveMigrationActiveFallback = stringResource(Res.string.member_archive_error_migration_active)
    val archiveFailedFallback = stringResource(Res.string.member_archive_error_generic)
    val copyDiagnosticsFailed = stringResource(Res.string.member_error_copy_diagnostic_info)
    val issueReported = stringResource(Res.string.member_action_issue_reported)
    val issueReportTitle = stringResource(Res.string.member_report_issue_title_for_agent, member.displayName)
    val issueTicketRetryFailed = stringResource(Res.string.member_report_issue_retry_ticket_failed)
    val deleted = detail?.summary?.deletedAt?.isNotBlank() == true
    val remoteProfile = membersAgentProfileIsRemote(accessMode)
    val viewerIsGuest = remoteControls?.serverRole?.trim()?.equals("guest", ignoreCase = true) == true
    val workersPresenceOnly = remoteProfile || viewerIsGuest
    // task #256: observed-or-null drives the dot. The label-facing resolution below may
    // substitute the unknown placeholder, which is grey and would impersonate Offline.
    // task #258: cross-server joint-channel agents (RemoteProfileOnly) have no live status
    // resolver bound, so fall back to the status/activity returned by GET /api/agents/:id when
    // no live canonical state exists; live status still wins if bound, and absent status stays
    // null so no chip is rendered.
    val managedAgentStatusObservedState =
        if (member.kind == MemberKind.Agent) {
            val rawCanonicalState = rememberRaftAgentStatusIndicatorState(agentStatusResolver, member.id.value)
            val canonicalState =
                if (workersPresenceOnly && rawCanonicalState?.runningWorkers != null && !rawCanonicalState.runningWorkersPresenceOnly) {
                    rawCanonicalState.copy(runningWorkers = 1, runningWorkersPresenceOnly = true)
                } else {
                    rawCanonicalState
                }
            val remoteProfileFallback =
                if (remoteProfile) {
                    membersRemoteProfileAgentStatusIndicatorStateOrNull(
                        summaryStatus = detail?.summary?.status,
                        summaryActivity = detail?.summary?.activity,
                        external = false,
                        runtime = detail?.summary?.runtime,
                        model = detail?.summary?.model,
                        deliveryHold = detail?.summary?.deliveryHold,
                        runningWorkers = detail?.summary?.runningWorkers,
                        runningWorkersPresenceOnly = workersPresenceOnly,
                        serviceTier = detail?.summary?.serviceTier,
                        appliedReasoningEffort = detail?.summary?.appliedReasoningEffort,
                    )
                } else {
                    null
                }
            resolveMembersAgentStatusIndicatorStateOrNull(
                canonicalState = canonicalState,
                fixtureFallback =
                    if (stableVisualCapture) {
                        member.toFixtureRaftAgentStatusIndicatorState(
                            summaryStatus = detail?.summary?.status,
                            summaryActivity = detail?.summary?.activity
                        ).withMembersAgentDetailVisualLiveActivity(presentation.visualLiveActivityDetail)
                    } else {
                        null
                    },
                fixtureStatusFallbackEnabled = stableVisualCapture,
                remoteProfileFallback = remoteProfileFallback
            )
        } else {
            null
        }
    val managedAgentStatusIndicatorState =
        if (member.kind == MemberKind.Agent) {
            managedAgentStatusObservedState ?: unknownMembersAgentStatusIndicatorState()
        } else {
            null
        }
    val isExternalAgent =
        member.kind == MemberKind.Agent && (member.isExternal || detail?.summary?.isExternal == true)
    // task #1119 PR 2: the detail page (and only the detail page) reads the
    // external agent's setup/activity status — React AgentDetailPanel parity.
    val agentStatusIndicatorState =
        if (isExternalAgent) {
            rememberExternalAgentDetailIndicatorState(detail = detail, timeContext = timeContext)
        } else {
            managedAgentStatusIndicatorState
        }
    // task #256 x #1119: the no-manufactured-dot rule covers the MANAGED branch only. An
    // external agent's tiers are cyan/green — never the offline stone — so that state is an
    // observation in its own right and must keep painting its dot. Suppressing it here would
    // silently undo #1119's setup/activity tiers, which is exactly what resolving this
    // conflict in favour of either side alone would have done.
    val agentStatusObservedState =
        if (isExternalAgent) agentStatusIndicatorState else managedAgentStatusObservedState
    val canViewPrivate = member.kind == MemberKind.Agent && canViewPrivateAgentSurfaces(member, detail)
    val canManageArchive = member.kind == MemberKind.Agent && canManageAgent(member, detail)
    val canManage = canManageArchive && !deleted
    // An open runtime editor reads permission from the last loaded detail while a refresh is in
    // flight or failed: `detail` is null then, which would read a creator's right as revoked.
    val lastContentDetailHolder = remember(member.id.value) { arrayOfNulls<AgentDetailSnapshot>(1) }
    if (detail != null) lastContentDetailHolder[0] = detail
    val runtimeEditorCanManage =
        member.kind == MemberKind.Agent &&
            membersRuntimeEditorCanManage(
                currentDetail = detail,
                lastContentDetail = lastContentDetailHolder[0],
                refreshTransient =
                    agentDetailState is MembersAgentDetailLoadState.Loading ||
                        agentDetailState is MembersAgentDetailLoadState.Error,
                canManageAgent = { snapshot -> canManageAgent(member, snapshot) }
            )
    val turnStopStore = remoteControls?.turnStopStore
    val fallbackTurnStopState = remember { MutableStateFlow(AgentTurnStopState()) }
    val turnStopState by (turnStopStore?.state ?: fallbackTurnStopState).collectAsState()
    val turnStopMessages = membersAgentTurnStopMessages()
    LaunchedEffect(turnStopState.feedback, turnStopState.feedbackAgentId) {
        val feedback = turnStopState.feedback ?: return@LaunchedEffect
        if (turnStopState.feedbackAgentId == member.id) {
            val message = turnStopMessages.getValue(feedback)
            if (feedback.isError && onAgentErrorToast != null) {
                onAgentErrorToast(
                    message,
                    build.raft.app.data.ScreenError(
                        code = "agent_turn_stop_failed",
                        traceId = turnStopState.feedbackTraceId,
                    ),
                )
            } else {
                onUnavailableAction(message)
            }
        }
        turnStopStore?.dispatch(AgentTurnStopIntent.ConsumeFeedback)
    }
    // Web AgentDetailPanel (#10446): whoever may stop this agent's turn gets Stop Current Turn on
    // the "stuck on a tool call" notice too, by the same rule as the management menu.
    val profileStopTurn: (() -> Unit)? =
        if (
            member.kind == MemberKind.Agent &&
            turnStopStore != null &&
            canStopAgentTurn(
                serverRole = remoteControls?.serverRole,
                isCreator = currentUserId != null && detail?.summary?.creatorId == currentUserId,
                isExternalAgent = isExternalAgent,
                deleted = deleted,
                online =
                    membersResolvedPrimaryLifecycleAction(
                        resolvedStatus = agentStatusIndicatorState?.status,
                        detailFallbackStatus = null,
                        deleted = deleted,
                        hasResolvedPresence = true
                    ) == MembersAgentLifecycleAction.Stop
            )
        ) {
            { turnStopStore.dispatch(AgentTurnStopIntent.Stop(member.id)) }
        } else {
            null
        }
    // Web AgentActivityLog (#proj-runtime:#41): Stop on a running sub-agent's page, for whoever
    // has Stop turn's authority on a runtime that can stop one; one short toast says how it went.
    val subagentStopStore = remoteControls?.subagentStopStore
    val fallbackSubagentStopState = remember { MutableStateFlow(AgentSubagentStopState()) }
    val subagentStopState by (subagentStopStore?.state ?: fallbackSubagentStopState).collectAsState()
    val subagentStopMessages = membersAgentSubagentStopMessages()
    LaunchedEffect(subagentStopState.feedback, subagentStopState.feedbackAgentId) {
        val feedback = subagentStopState.feedback ?: return@LaunchedEffect
        if (subagentStopState.feedbackAgentId == member.id) {
            val message = subagentStopMessages.messageFor(feedback)
            val error = feedback.serverError()
            if (error != null && onAgentErrorToast != null) onAgentErrorToast(message, error) else onUnavailableAction(message)
        }
        subagentStopStore?.dispatch(AgentSubagentStopIntent.ConsumeFeedback)
    }
    val activitySubagentStop: MembersAgentSubagentStop? =
        if (
            member.kind == MemberKind.Agent &&
            subagentStopStore != null &&
            canStopAgentSubagents(
                serverRole = remoteControls?.serverRole,
                isCreator = currentUserId != null && detail?.summary?.creatorId == currentUserId,
                isExternalAgent = isExternalAgent,
                deleted = deleted,
                runtime = detail?.summary?.runtime
            )
        ) {
            MembersAgentSubagentStop(subagentStopState.inFlightTaskId) { taskId ->
                subagentStopStore.dispatch(AgentSubagentStopIntent.Stop(member.id, taskId))
            }
        } else {
            null
        }
    // Worker v1 (docs/contracts/worker-snapshot.md): Activity › Workers panel + Stop feedback toasts.
    val workersStore = remoteControls?.workersStore
    val fallbackWorkersState = remember { MutableStateFlow(AgentWorkersState()) }
    val workersState by (workersStore?.state ?: fallbackWorkersState).collectAsState()
    val workerParentHandle =
        detail?.summary?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: member.handle.trim().removePrefix("@").ifBlank { member.displayName }
    val pendingWorkerStopFeedback =
        workersState.feedback?.takeIf { workersState.feedbackAgentId == member.id }
    val pendingWorkerStopMessage =
        if (pendingWorkerStopFeedback != null) {
            membersAgentWorkerStopFeedbackMessage(pendingWorkerStopFeedback, workerParentHandle)
        } else {
            null
        }
    LaunchedEffect(workersState.feedback, workersState.feedbackAgentId) {
        val feedback = workersState.feedback ?: return@LaunchedEffect
        if (workersState.feedbackAgentId == member.id && pendingWorkerStopMessage != null) {
            val error = feedback.serverError()
            if (error != null && onAgentErrorToast != null) {
                onAgentErrorToast(pendingWorkerStopMessage, error)
            } else {
                onUnavailableAction(pendingWorkerStopMessage)
            }
        }
        workersStore?.dispatch(AgentWorkersIntent.ConsumeFeedback)
    }
    val activityWorkersComputerOffline =
        (machineStatusRow(detail?.summary?.machineId ?: member.membersComputerId) as? MembersMachineStatusRow.Machine)?.online == false
    val workerTimelineStore = remoteControls?.workerTimelineStore
    val activityWorkersCanStop =
        canStopAgentWorkers(
            serverRole = remoteControls?.serverRole,
            isCreator = currentUserId != null && detail?.summary?.creatorId == currentUserId,
            isExternalAgent = isExternalAgent,
            deleted = deleted,
            assistantOwnerUserId = detail?.summary?.assistantOwnerUserId,
            currentUserId = currentUserId,
        )
    val activityWorkers: MembersAgentWorkersBinding? =
        if (member.kind == MemberKind.Agent && workersStore != null && !isExternalAgent) {
            remember(
                workersStore,
                workerTimelineStore,
                workerParentHandle,
                activityWorkersCanStop,
                activityWorkersComputerOffline,
                actions.onOpenWorkerTimelineMessage,
            ) {
                MembersAgentWorkersBinding(
                    state = workersStore.state,
                    parentHandle = workerParentHandle,
                    canStop = activityWorkersCanStop,
                    computerOffline = activityWorkersComputerOffline,
                    onIntent = workersStore::dispatch,
                    timelineState = workerTimelineStore?.state,
                    onTimelineIntent = workerTimelineStore?.let { it::dispatch },
                    onOpenTimelineMessage = actions.onOpenWorkerTimelineMessage,
                )
            }
        } else {
            null
        }
    val screenStore = remoteControls?.screenStore
    val activityScreen: MembersAgentScreenBinding? =
        if (member.kind == MemberKind.Agent && screenStore != null && !isExternalAgent) {
            remember(screenStore) {
                MembersAgentScreenBinding(
                    state = screenStore.state,
                    onIntent = screenStore::dispatch,
                )
            }
        } else {
            null
        }
    // Web AgentDetailPanel mounts AgentMigrationSection for people who can manage a
    // non-external agent that has a computer (cloud agents keep it only for their arrival,
    // which mobile does not show).
    val migrationBinding = remoteControls?.migration
    val migrationVisible =
        migrationBinding != null && canManage && !isExternalAgent &&
            (!detail?.summary?.machineId.isNullOrBlank() ||
                detail?.summary?.computerHidden == true ||
                member.agentComputerHidden)
    val migrationHub = migrationBinding?.readHub ?: LocalAgentMigrationReadHub.current
    val cleanMigrationServerId = currentServerId?.trim()?.takeIf { it.isNotEmpty() }
    val usesSharedMigrationHub = migrationHub != null && cleanMigrationServerId != null
    var sharedMigrationLease by remember(migrationHub, cleanMigrationServerId, member.id.value, migrationVisible) {
        mutableStateOf<AgentMigrationReadHub.Lease?>(null)
    }
    DisposableEffect(migrationHub, cleanMigrationServerId, member.id.value, migrationVisible) {
        if (!migrationVisible || migrationHub == null || cleanMigrationServerId == null) {
            sharedMigrationLease = null
            return@DisposableEffect onDispose {}
        }
        val lease = migrationHub.acquire(ServerId(cleanMigrationServerId), member.id, checkPlan = true)
        sharedMigrationLease = lease
        onDispose {
            lease.release()
            if (sharedMigrationLease === lease) sharedMigrationLease = null
        }
    }
    val effectiveMigrationStore =
        if (usesSharedMigrationHub) {
            sharedMigrationLease?.store
        } else {
            migrationBinding?.store
        }
    val effectiveMigrationBinding =
        remember(migrationBinding, effectiveMigrationStore) {
            when {
                migrationBinding == null -> null
                effectiveMigrationStore == null || effectiveMigrationStore === migrationBinding.store -> migrationBinding
                else -> migrationBinding.withStore(effectiveMigrationStore)
            }
        }
    val fallbackMigrationState = remember { MutableStateFlow(AgentMigrationState()) }
    val migrationState by (effectiveMigrationStore?.state ?: fallbackMigrationState).collectAsState()
    MemberDetailAfterMotionDisposableEffect(
        member.id.value,
        migrationVisible,
        migrationBinding?.store,
        usesSharedMigrationHub,
    ) {
        if (migrationVisible && !usesSharedMigrationHub) {
            migrationBinding?.store?.dispatch(AgentMigrationIntent.Watch(member.id))
        }
        onDispose {
            if (!usesSharedMigrationHub) {
                migrationBinding?.store?.dispatch(AgentMigrationIntent.StopWatching)
            }
        }
    }
    val scope = rememberCoroutineScope()
    val pager = LocalActivity.current.getPager() as Pager
    val fallbackAgentDetailStore =
        remember(sharedAgentDetailStore == null) {
            if (sharedAgentDetailStore == null) SharedAgentDetailStore() else null
        }
    val storeState by (sharedAgentDetailStore ?: requireNotNull(fallbackAgentDetailStore)).state.collectAsState()
    var actionState by remember(member.id.value, initialVisualMode) {
        mutableStateOf<MembersAgentActionState?>(null)
    }
    var panelNotice by remember(member.id.value) { mutableStateOf<MembersAgentPanelNotice?>(null) }
    val liveManagedActivityStatus =
        if (isExternalAgent) {
            null
        } else {
            agentStatusObservedState
                ?.takeUnless { it.external || it.likelyOnline || it.carriedOver }
                ?.status
                ?: storeState.liveAgentActivity[member.id]
        }
    val activePanelNotice = panelNotice.reconciledFor(member.id, liveManagedActivityStatus)
    SideEffect {
        if (panelNotice != activePanelNotice) {
            panelNotice = activePanelNotice
        }
    }
    val latestMemberId by rememberUpdatedState(member.id)
    val latestLiveManagedActivityStatus by rememberUpdatedState(liveManagedActivityStatus)
    val latestStartFailedFallback by rememberUpdatedState(startFailedFallback)
    val latestStopFailedFallback by rememberUpdatedState(stopFailedFallback)
    val latestComputerOfflineCardHolder = remember(member.id.value) { arrayOfNulls<MembersAgentComputerOfflineCardState>(1) }
    var diagnosticActionState by remember(member.id.value) { mutableStateOf<MembersAgentDiagnosticActionState?>(null) }
    var pendingConfirmation by remember(member.id.value) {
        mutableStateOf<MembersAgentLifecycleAction?>(null)
    }
    var pendingWorkersRequest by remember(member.id.value) {
        mutableStateOf<MembersAgentWorkersOpenRequest?>(null)
    }
    val nextWorkersRequestId = remember(member.id.value) { longArrayOf(0L) }
    var restartResetDialogOpen by remember(member.id.value, initialVisualMode) {
        mutableStateOf(false)
    }
    var pauseAssistantDialogOpen by remember(member.id.value) { mutableStateOf(false) }
    var pauseAssistantInFlight by remember(member.id.value) { mutableStateOf(false) }
    var pauseAssistantError by remember(member.id.value) { mutableStateOf<ScreenError?>(null) }
    var assistantPausedLocally by remember(member.id.value) { mutableStateOf(false) }
    val rosteredMember =
        currentServerId?.takeIf { it.isNotBlank() }?.let { serverId ->
            serverMembersState.entryFor(ServerId(serverId))?.membersById?.get(member.id.value)
        }
    val detailSummary = detail?.summary
    val serverAssistantPausedAt =
        (when {
            rosteredMember != null -> rosteredMember.assistantPausedAt
            detailSummary != null -> detailSummary.assistantPausedAt
            else -> member.assistantPausedAt
        })?.takeIf { it.isNotBlank() }
    LaunchedEffect(serverAssistantPausedAt) {
        if (serverAssistantPausedAt != null) {
            assistantPausedLocally = false
        }
    }
    val isBoundedPublicProjection =
        membersAgentIsBoundedPublicProjection(
            accessMode = accessMode,
            profileProjection = detail?.summary?.profileProjection?.takeIf { it.isNotBlank() } ?: member.profileProjection,
        )
    val canPauseAssistant =
        member.kind == MemberKind.Agent &&
            remoteControls?.pauseAssistant != null &&
            canPausePersonalAssistant(
                serverRole = remoteControls.serverRole,
                currentUserId = currentUserId,
                assistantOwnerUserId =
                    detail?.summary?.assistantOwnerUserId
                        ?: rosteredMember?.assistantOwnerUserId
                        ?: member.assistantOwnerUserId,
                assistantPausedAt = serverAssistantPausedAt ?: if (assistantPausedLocally) "paused" else null,
                creatorType = detail?.summary?.creatorType,
                creatorId = detail?.summary?.creatorId,
                deleted = deleted,
                isBoundedPublicProjection = isBoundedPublicProjection,
            )
    LaunchedEffect(canPauseAssistant, pauseAssistantInFlight) {
        if (!canPauseAssistant && !pauseAssistantInFlight) {
            pauseAssistantDialogOpen = false
            pauseAssistantError = null
        }
    }
    val assistantPausedToast = stringResource(Res.string.assistant_pause_paused)
    var reportIssueDialogOpen by remember(member.id.value) { mutableStateOf(false) }
    // Web AgentDetailPanel / ReportIssueDialog (`isPrivacyModeOn()`): no entry and no upload until
    // this environment's client config has answered "off".
    val privacyMode by presentation.privacyMode.collectAsState()
    val reportIssueOffered = agentIssueReportAllowed(privacyMode)
    var issueReportReceipt by remember(member.id.value) { mutableStateOf<AgentIssueReportResult?>(null) }
    var issueReportReferenceCopied by remember(member.id.value) { mutableStateOf(false) }
    var issueTicketRetrying by remember(member.id.value) { mutableStateOf(false) }
    // Set before the launch: a second tap in the same frame must not file a second ticket (every
    // submit gets a new submission id, so the server's dedup can't catch it).
    var issueReportSubmitting by remember(member.id.value) { mutableStateOf(false) }
    var restartResetSelection by remember(member.id.value) {
        mutableStateOf(MembersAgentLifecycleAction.Restart)
    }
    // Mirrors React AgentDetailPanel: the active tab is derived — an explicit
    // selection (deep link or user tap) wins only while visible; otherwise the
    // first server-ordered tab is the default.
    var selectedTabOverride by remember(member.id.value, initialAgentTab) {
        mutableStateOf(initialAgentTab)
    }
    // Web AgentDetailPanel `openModelSettings` (botiverse/slock #13435, #13460): Change model on the
    // status and View model settings on the billing banner open the Profile tab's runtime editor,
    // for whoever may configure the agent (`canManageAgent && !deletedAt && !isExternalAgent`).
    var runtimeEditorOpenRequested by remember(member.id.value, presentation.openRuntimeEditor) {
        mutableStateOf(presentation.openRuntimeEditor)
    }
    val openModelSettings: (() -> Unit)? =
        if (membersAgentCanOpenModelSettings(canManage = canManage, isExternalAgent = isExternalAgent)) {
            {
                selectedTabOverride = MembersAgentDetailTab.Profile
                runtimeEditorOpenRequested = true
            }
        } else {
            null
        }
    // task #232 PR2 (@LiBai review): each tab's list scroll position lives here,
    // keyed by TAB rather than by pager index so it survives both a swipe away
    // and a tab reorder. Inside the page the LazyColumn is discarded whenever
    // the page is not the selected one, so a state remembered there would
    // reset to the top on every return — the Activity caller hoists its
    // per-page states for the same reason (SharedInboxPanel pageListStates).
    // rememberLazyListState (saveable, like Activity's) rather than a bare
    // LazyListState so rotation keeps the position too; key() re-creates the
    // set when the detail switches member, so one member's scroll offsets
    // never show up on another (same pattern as ThreadPage's listState). The
    // map covers the FULL enum, so getValue below is total whatever the
    // visible-tab set is.
    val agentTabListStates =
        if (member.kind == MemberKind.Agent) {
            key(member.id.value) {
                MembersAgentDetailTab.entries.associateWith { rememberLazyListState() }
            }
        } else {
            emptyMap()
        }
    var managementMenuOpen by remember(member.id.value, initialVisualMode) { mutableStateOf(false) }
    val storeLifecycleInFlight: String? = storeState.lifecycleActionInFlight
    val storeDiagnosticInFlight: String? = storeState.diagnosticActionInFlight
    val lifecycleInFlight: String? = if (sharedAgentDetailStore != null) {
        storeLifecycleInFlight
    } else {
        actionState?.takeIf { it.inProgress }?.action?.actionKey
    }
    val diagnosticInFlight: String? = if (sharedAgentDetailStore != null) {
        storeDiagnosticInFlight
    } else {
        diagnosticActionState?.takeIf { it.inProgress }?.actionKey
    }
    val storePendingConfirmation: MembersAgentLifecycleAction? =
        storeState.pendingConfirmation.takeIf { sharedAgentDetailStore != null }
    val effectiveDiagnosticActionState =
        if (sharedAgentDetailStore != null) {
            storeState.diagnosticActionInFlight?.let {
                MembersAgentDiagnosticActionState(actionKey = it, inProgress = true)
            } ?: storeState.lastActionResult
                ?.takeIf { it.actionKey == "copy" || it.actionKey == "report" }
                ?.let {
                    MembersAgentDiagnosticActionState(
                        actionKey = it.actionKey,
                        inProgress = false,
                        error = it.error,
                        successLabel = it.successLabel
                    )
                }
        } else {
            diagnosticActionState
        }
    var managementMenuAnchor by remember(member.id.value) { mutableStateOf<RaftPopoverAnchor?>(null) }
    var managementMenuAnchorResolver by remember(member.id.value) {
        mutableStateOf<RaftPopoverAnchorResolver?>(null)
    }
    var showAvatarPicker by remember(member.id.value, initialVisualMode) { mutableStateOf(false) }
    var workspaceTreeState by remember(member.id.value) {
        mutableStateOf<MembersAgentWorkspaceTreeState>(MembersAgentWorkspaceTreeState.Idle)
    }
    var expandedWorkspaceDirs by remember(member.id.value) { mutableStateOf<Set<String>>(emptySet()) }
    var loadedWorkspaceDirs by remember(member.id.value) { mutableStateOf<Map<String, List<RaftWorkspaceNode>>>(emptyMap()) }
    var loadingWorkspaceDirs by remember(member.id.value) { mutableStateOf<Set<String>>(emptySet()) }
    var workspaceDirErrors by remember(member.id.value) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var workspaceGeneration by remember(member.id.value) { mutableStateOf(0) }
    // Hoisted above TabPager so Usage and App Events survive horizontal tab disposal (#proj-mobile:#386).
    val usageTabState = remember(member.id.value, currentServerId) { MembersAgentUsageTabState() }
    val appEventsState = remember(member.id.value, currentServerId) { MembersAgentAppEventsState() }
    LaunchedEffect(member.id.value, initialVisualMode) {
        when (initialVisualMode) {
            MembersAgentDetailVisualMode.LifecycleActions -> {
                Unit
            }
            MembersAgentDetailVisualMode.AvatarManagement -> {
                showAvatarPicker = true
            }
            MembersAgentDetailVisualMode.ReportIssue -> {
                reportIssueDialogOpen = true
            }
            MembersAgentDetailVisualMode.ReportIssueSuccess -> {
                issueReportReceipt =
                    AgentIssueReportResult(
                        reportId = "7e91c120-f424-42d7-96e5-21eb816866d0",
                        artifactId = "95d629bd-3ed7-42ff-97eb-3ed35c6dc6ab",
                        serverId = "65598229-cd0a-4e92-96f3-c33e7e2e4cc1",
                        issueDescription = "The agent stopped responding after a long-running command.",
                        transcriptRequested = true,
                        transcriptRequestState = AgentIssueTranscriptRequestState.Requested,
                        ticketId = "3f6c2a10-8d4b-4e2f-9a1c-5b7d8e9f0a1b"
                    )
                issueReportReferenceCopied = false
            }
            MembersAgentDetailVisualMode.Profile -> Unit
        }
    }
    LaunchedEffect(member.id.value, initialVisualMode, managementMenuAnchorResolver) {
        if (initialVisualMode == MembersAgentDetailVisualMode.LifecycleActions) {
            managementMenuAnchorResolver?.resolve()?.let { anchor ->
                managementMenuAnchor = anchor
                managementMenuOpen = true
            }
        }
    }
    val managedByApp =
        !detail?.summary?.managedByAppInstallId.isNullOrBlank() ||
            !member.managedByAppInstallId.isNullOrBlank()
    val visibleTabs = remember(accessMode, canViewPrivate, deleted, managedByApp, member.kind, agentPanelTabOrder) {
        if (member.kind == MemberKind.Agent) {
            membersOrderedAgentTabs(
                visibleTabs =
                    membersAgentDetailTabsForAccess(
                        accessMode = accessMode,
                        canViewPrivateSurfaces = canViewPrivate,
                        deleted = deleted,
                        managedByApp = managedByApp,
                    ),
                storedOrder = agentPanelTabOrder
            )
        } else {
            listOf(MembersAgentDetailTab.Profile)
        }
    }
    val selectedTab = membersAgentDetailSelectedTab(selectedTabOverride, visibleTabs)
    // Task #22: once the tab strip is on screen the tab it shows is the selection, so a later
    // order change (web sync, a reorder) moves the strip around it instead of selecting whatever
    // tab became first.
    val pinnedSelectedTab =
        membersAgentDetailPinnedSelection(
            override = selectedTabOverride,
            shownTab = selectedTab,
            stripShown = member.kind == MemberKind.Agent && agentPanelTabOrderReady
        )
    if (pinnedSelectedTab != selectedTabOverride) selectedTabOverride = pinnedSelectedTab
    // In the profile column beside a conversation, the tab shown is remembered with the profile (beside memory).
    val reportAgentTab = LocalRaftProfileAgentTabReport.current
    if (member.kind == MemberKind.Agent && reportAgentTab != null) {
        LaunchedEffect(selectedTab, reportAgentTab) { reportAgentTab(selectedTab.serverOrderKey) }
    }
    var visitedAgentTabs by remember(member.id.value) {
        mutableStateOf(setOf(selectedTab))
    }
    if (selectedTab !in visitedAgentTabs) {
        visitedAgentTabs = visitedAgentTabs + selectedTab
    }
    fun loadWorkspaceRoot() {
        val generation = ++workspaceGeneration
        expandedWorkspaceDirs = emptySet()
        loadedWorkspaceDirs = emptyMap()
        loadingWorkspaceDirs = emptySet()
        workspaceDirErrors = emptyMap()
        val callback = agentWorkspaceTreeLoader
        if (callback == null) {
            workspaceTreeState = MembersAgentWorkspaceTreeState.Error(ScreenError("workspace_loader_unavailable"))
            return
        }
        workspaceTreeState = MembersAgentWorkspaceTreeState.Loading
        scope.launch {
            val nextTreeState =
                try {
                    callback(member.id).toMembersWorkspaceTreeState()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    MembersAgentWorkspaceTreeState.Error(ScreenError("workspace_root_failed"))
                }
            if (workspaceGeneration == generation) {
                workspaceTreeState = nextTreeState
            }
        }
    }
    fun loadWorkspaceDirectory(path: String) {
        if (path in loadingWorkspaceDirs) return
        val callback = agentWorkspaceChildrenLoader
        if (callback == null) {
            workspaceDirErrors = workspaceDirErrors +
                (path to "workspace_children_unavailable".userFacingErrorCodeMessage(errorStrings))
            return
        }
        val generation = workspaceGeneration
        loadingWorkspaceDirs = loadingWorkspaceDirs + path
        workspaceDirErrors = workspaceDirErrors - path
        scope.launch {
            try {
                val result =
                    try {
                        callback(member.id, path)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        DataResult.Error(ScreenError("workspace_children_failed"))
                    }
                if (workspaceGeneration != generation) return@launch
                when (result) {
                    is DataResult.Content ->
                        loadedWorkspaceDirs = loadedWorkspaceDirs + (path to result.data.children)
                    is DataResult.Empty ->
                        loadedWorkspaceDirs = loadedWorkspaceDirs + (path to emptyList())
                    is DataResult.NoPermission ->
                        workspaceDirErrors = workspaceDirErrors +
                            (path to result.blocker.userFacingMessage(errorStrings))
                    is DataResult.Error ->
                        workspaceDirErrors = workspaceDirErrors +
                            (path to result.error.userFacingMessage(errorStrings))
                }
            } finally {
                if (workspaceGeneration == generation) {
                    loadingWorkspaceDirs = loadingWorkspaceDirs - path
                }
            }
        }
    }
    fun toggleWorkspaceDirectory(path: String) {
        val expanded = path in expandedWorkspaceDirs
        expandedWorkspaceDirs =
            if (expanded) {
                expandedWorkspaceDirs - path
            } else {
                expandedWorkspaceDirs + path
            }
        if (!expanded && path !in loadedWorkspaceDirs) {
            loadWorkspaceDirectory(path)
        }
    }
    fun retryWorkspaceDirectory(path: String) {
        loadWorkspaceDirectory(path)
    }
    fun selectWorkspaceFile(path: String) {
        pager.openRaftFilePreviewPage(agentWorkspaceLazyPreviewPayload(agentId = member.id.value, path = path))
    }
    LaunchedEffect(member.id.value, selectedTab, canViewPrivate, agentWorkspaceTreeLoader) {
        if (
            selectedTab == MembersAgentDetailTab.Workspace &&
            canViewPrivate &&
            workspaceTreeState is MembersAgentWorkspaceTreeState.Idle
        ) {
            loadWorkspaceRoot()
        }
    }
    fun runLifecycleAction(
        action: MembersAgentLifecycleAction,
        confirmed: Boolean = false,
        workspaceChoice: AgentArchiveWorkspaceChoice = AgentArchiveWorkspaceChoice.Keep
    ) {
        if (lifecycleInFlight != null) return
        val callback = onAgentLifecycleAction
        if (!canManage || (agentDetailActions == null && callback == null)) {
            onUnavailableAction(managementUnavailable)
            return
        }
        if (action.requiresConfirmation && !confirmed) {
            actionState = null
            if (sharedAgentDetailStore != null) {
                sharedAgentDetailStore.dispatch(SharedAgentDetailIntent.ShowConfirmation(action))
            } else {
                pendingConfirmation = action
            }
            return
        }
        val targetAgentId = member.id
        scope.launch {
            pendingConfirmation = null
            if (action == MembersAgentLifecycleAction.Start || action == MembersAgentLifecycleAction.Stop) {
                panelNotice = null
            }
            actionState = MembersAgentActionState(action, inProgress = true)
            val rawResult =
                if (sharedAgentDetailStore != null && agentDetailActions != null) {
                    sharedAgentDetailStore.runLifecycleAction(
                        agentId = targetAgentId,
                        action = action,
                        actions = agentDetailActions,
                        workspaceChoice = workspaceChoice,
                        liveActivityFallback = { latestLiveManagedActivityStatus.takeIf { latestMemberId == targetAgentId } },
                    )
                } else {
                    try {
                        requireNotNull(callback).invoke(targetAgentId, action, workspaceChoice)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        DataResult.Error(ScreenError("agent_${action.actionKey}_failed"))
                    }
                }
            val result =
                if (action == MembersAgentLifecycleAction.Start) {
                    reconcileAgentStartResult(
                        agentId = targetAgentId,
                        result = rawResult,
                        liveActivity = latestLiveManagedActivityStatus,
                    )
                } else {
                    rawResult
                }
            if (latestMemberId != targetAgentId) return@launch
            val error = result.membersLifecycleError(action)
            val startPendingRefusal = action == MembersAgentLifecycleAction.Start && error?.isStartPendingRefusal() == true
            if (startPendingRefusal) {
                CloudComputerWakeAskedStore.noteWakeAsked(detail?.summary?.machineId ?: member.membersComputerId)
            }
            if (error == null && action.isRestartResetDialogAction()) {
                restartResetDialogOpen = false
                restartResetSelection = MembersAgentLifecycleAction.Restart
            }
            when (action) {
                MembersAgentLifecycleAction.Start -> {
                    panelNotice =
                        when {
                            error == null -> null
                            startPendingRefusal -> null
                            error.code == "agent_start_in_flight" -> panelNotice
                            error.isMachineOfflineRefusal() && latestComputerOfflineCardHolder[0] != null -> null
                            else ->
                                MembersAgentPanelNotice(
                                    agentId = targetAgentId,
                                    kind = MembersAgentPanelNoticeKind.Start,
                                    message = membersAgentStartRefusalText(error, latestStartFailedFallback),
                                    traceId = error.traceId,
                                    error = error,
                                ).reconciledFor(targetAgentId, latestLiveManagedActivityStatus)
                        }
                }
                MembersAgentLifecycleAction.Stop -> {
                    panelNotice =
                        when {
                            error == null -> null
                            error.code == "agent_stop_in_flight" -> panelNotice
                            else ->
                                MembersAgentPanelNotice(
                                    agentId = targetAgentId,
                                    kind = MembersAgentPanelNoticeKind.Other,
                                    message = membersAgentStopRefusalText(error, latestStopFailedFallback),
                                    traceId = error.traceId,
                                    error = error,
                                )
                        }
                }
                MembersAgentLifecycleAction.Delete -> {
                    if (error != null) {
                        val isMigrationActive =
                            error.serverCode == AgentServerMoveErrorCodes.ArchiveMigrationActive ||
                                error.code == AgentServerMoveErrorCodes.ArchiveMigrationActive
                        panelNotice =
                            MembersAgentPanelNotice(
                                agentId = targetAgentId,
                                kind = MembersAgentPanelNoticeKind.Other,
                                message =
                                    if (isMigrationActive) {
                                        archiveMigrationActiveFallback
                                    } else {
                                        error.serverMessage?.takeIf { it.isNotBlank() } ?: archiveFailedFallback
                                    },
                                traceId = error.traceId,
                                error = error,
                            )
                    }
                }
                else -> Unit
            }
            actionState =
                MembersAgentActionState(
                    action = action,
                    inProgress = false,
                    error = error.takeUnless { startPendingRefusal },
                    successLabel = action.successLabel.takeIf { error == null }
                )
        }
    }
    // Web AgentStatusBadge Retry: the menu's Restart (`POST /agents/:id/reset {mode:"restart"}`),
    // offered where Restart is (Actions: runtime control, not archived, the Computer online), with
    // no confirmation; "Failed to reset agent" when it does not go through.
    val retryRestartComputerOffline =
        (machineStatusRow(detail?.summary?.machineId) as? MembersMachineStatusRow.Machine)?.online == false
    val cloudWakeAskedAtMs by CloudComputerWakeAskedStore.askedAtMs.collectAsState()
    val agentMachineId = detail?.summary?.machineId ?: member.membersComputerId
    val resolvedMachine =
        agentMachineId?.trim()?.takeIf { it.isNotBlank() }?.let { id ->
            offlineComputerInputs.machines.firstOrNull { it.id == id }
        }
    val cloudPause = resolvedMachine?.let { it.cloudPause(wakeAskedAtMs = cloudWakeAskedAtMs[it.id]) }
    val computerHold = agentComputerHold(computerOffline = retryRestartComputerOffline, cloudPause = cloudPause)
    val computerOfflineCard =
        if (member.kind == MemberKind.Agent) {
            val serverMembers =
                currentServerId?.takeIf { it.isNotBlank() }?.let { serverId ->
                    serverMembersState.entryFor(ServerId(serverId))?.members
                }.orEmpty()
            resolveMembersAgentComputerOfflineCardState(
                machineId = agentMachineId,
                machines = offlineComputerInputs.machines,
                offlineObservedAtMs = offlineComputerInputs.offlineObservedAtMs,
                serverMembers = serverMembers,
                commandContext = offlineComputerInputs.commandContext,
                deleted = deleted || member.agentDeletedAt?.isNotBlank() == true,
                isExternalAgent =
                    isExternalAgent || build.raft.app.model.isExternalAgentRuntime(detail?.summary?.runtime),
                isBoundedPublicProjection =
                    membersAgentIsBoundedPublicProjection(
                        accessMode = accessMode,
                        profileProjection =
                            detail?.summary?.profileProjection?.takeIf { it.isNotBlank() }
                                ?: member.profileProjection,
                    ),
                offlineFromRefusalIds = offlineComputerInputs.offlineFromRefusalIds,
                cloudWakeAskedAtMs = cloudWakeAskedAtMs,
            )
        } else {
            null
        }
    latestComputerOfflineCardHolder[0] = computerOfflineCard
    val computerRevokedNote =
        if (member.kind == MemberKind.Agent) {
            resolveMembersAgentComputerRevokedNoteState(
                machineId = detail?.summary?.machineId ?: member.membersComputerId,
                machines = offlineComputerInputs.machines,
                commandContext = offlineComputerInputs.commandContext,
                deleted = deleted || member.agentDeletedAt?.isNotBlank() == true,
                isExternalAgent =
                    isExternalAgent || build.raft.app.model.isExternalAgentRuntime(detail?.summary?.runtime),
                isBoundedPublicProjection =
                    membersAgentIsBoundedPublicProjection(
                        accessMode = accessMode,
                        profileProjection =
                            detail?.summary?.profileProjection?.takeIf { it.isNotBlank() }
                                ?: member.profileProjection,
                    ),
            )
        } else {
            null
        }
    val canRetryRestart =
        canManage && agentDetailActions != null && !membersAgentProfileIsRemote(accessMode) && !retryRestartComputerOffline
    var retryRestartInFlight by remember(member.id.value) { mutableStateOf(false) }
    val retryRestartFailed = stringResource(Res.string.agent_status_retry_failed)
    fun retryRestart() {
        val actions = agentDetailActions ?: return
        if (retryRestartInFlight || lifecycleInFlight != null) return
        retryRestartInFlight = true
        scope.launch {
            val action = MembersAgentLifecycleAction.Restart
            val result =
                try {
                    if (sharedAgentDetailStore != null) {
                        sharedAgentDetailStore.runLifecycleAction(member.id, action, actions)
                    } else {
                        actions.runLifecycleAction(member.id, action)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError("agent_${action.actionKey}_failed"))
                } finally {
                    retryRestartInFlight = false
                }
            result.membersLifecycleError(action)?.let { error ->
                if (onAgentErrorToast != null) onAgentErrorToast(retryRestartFailed, error) else onUnavailableAction(retryRestartFailed)
            }
        }
    }
    fun copyDiagnostics() {
        val diagnostics = buildMembersAgentDiagnostics(member, detail, agentStatusIndicatorState)
        val copied =
            if (sharedAgentDetailStore != null && agentDetailActions != null) {
                sharedAgentDetailStore.copyDiagnostics(diagnostics, agentDetailActions, diagnosticsCopied)
            } else {
                try {
                    onCopyAgentDiagnostics(diagnostics)
                    diagnosticActionState =
                        MembersAgentDiagnosticActionState(
                            actionKey = "copy",
                            inProgress = false,
                            successLabel = diagnosticsCopied
                        )
                    true
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    diagnosticActionState =
                        MembersAgentDiagnosticActionState(
                            actionKey = "copy",
                            inProgress = false,
                            error = ScreenError("agent_copy_diagnostics_failed")
                        )
                    false
                }
            }
        if (!copied) {
            panelNotice =
                MembersAgentPanelNotice(
                    agentId = member.id,
                    kind = MembersAgentPanelNoticeKind.Other,
                    message = copyDiagnosticsFailed,
                )
        }
    }
    fun openReportIssue() {
        if (!agentIssueReportAllowed(presentation.privacyMode.value)) return
        issueReportReceipt = null
        issueReportReferenceCopied = false
        reportIssueDialogOpen = true
    }
    fun submitIssueReport(
        selection: MembersAgentIssueReportSelection,
        canIncludeMachineLog: Boolean,
        canIncludeDiagnosticsBundle: Boolean,
    ) {
        val callback = onReportAgentIssue
        if (diagnosticInFlight != null || issueReportSubmitting) return
        // The dialog was open when the answer turned "on" (or the environment changed): never send.
        if (!agentIssueReportAllowed(presentation.privacyMode.value)) return
        if (agentDetailActions == null && callback == null) {
            onUnavailableAction(issueReportingUnavailable)
            return
        }
        issueReportSubmitting = true
        scope.launch {
            try {
                diagnosticActionState =
                    MembersAgentDiagnosticActionState(actionKey = "report", inProgress = true)
                val request =
                    SharedAgentIssueReportRequest(
                        description = selection.description.trim(),
                        diagnostics = buildMembersAgentDiagnostics(member, detail, agentStatusIndicatorState),
                        includeRecentMessages = selection.includeRecentMessages,
                        includeLiveActivity = selection.includeLiveActivity,
                        includeActivityHistory = selection.includeActivityHistory,
                        includeRuntimeTranscript = selection.includeRuntimeTranscript,
                        liveActivity = storeState.agentRealtimeActivityLogs[member.id].orEmpty(),
                        title = issueReportTitle,
                        locale = raftCurrentUiLocaleTag(),
                        includeMachineLogTail = selection.includeMachineLogTail,
                        canIncludeMachineLog = canIncludeMachineLog,
                        includeDiagnosticsBundle = selection.includeDiagnosticsBundle,
                        canIncludeDiagnosticsBundle = canIncludeDiagnosticsBundle,
                        diagnosticsBundleRange = selection.diagnosticsBundleRange
                    )
                val result =
                    if (sharedAgentDetailStore != null && agentDetailActions != null) {
                        sharedAgentDetailStore.reportIssue(request, agentDetailActions, issueReported)
                    } else {
                        try {
                            requireNotNull(callback).invoke(request)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Throwable) {
                            DataResult.Error(ScreenError("agent_issue_report_failed"))
                        }
                    }
                val error =
                    when (result) {
                        is DataResult.Content -> null
                        is DataResult.Empty -> ScreenError(result.reason.name, retryable = false)
                        is DataResult.Error -> result.error
                        is DataResult.NoPermission -> ScreenError(result.blocker.code, retryable = false)
                    }
                diagnosticActionState =
                    MembersAgentDiagnosticActionState(
                        actionKey = "report",
                        inProgress = false,
                        error = error,
                        successLabel = issueReported.takeIf { error == null }
                    )
                if (result is DataResult.Content) {
                    reportIssueDialogOpen = false
                    issueReportReceipt = result.data
                    issueReportReferenceCopied = false
                }
            } finally {
                issueReportSubmitting = false
            }
        }
    }
    fun openRestartResetDialog() {
        restartResetSelection = MembersAgentLifecycleAction.Restart
        actionState = null
        restartResetDialogOpen = true
    }
    fun openPauseAssistantDialog() {
        pauseAssistantError = null
        pauseAssistantDialogOpen = true
    }
    fun confirmPauseAssistant() {
        val action = remoteControls?.pauseAssistant ?: return
        if (pauseAssistantInFlight) return
        pauseAssistantInFlight = true
        pauseAssistantError = null
        scope.launch {
            try {
                val result =
                    try {
                        action(member.id)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        DataResult.Error(ScreenError("agent_pause_assistant_failed", traceId = null))
                    }
                when (result) {
                    is DataResult.Content -> {
                        pauseAssistantDialogOpen = false
                        pauseAssistantError = null
                        if (result.data.paused) {
                            assistantPausedLocally = true
                            onUnavailableAction(assistantPausedToast)
                        } else {
                            val feedback = DataResult.Content(result.data.outcome).toAgentTurnStopFeedback()
                            onUnavailableAction(turnStopMessages.getValue(feedback))
                        }
                    }
                    is DataResult.Error -> {
                        pauseAssistantError = result.error
                    }
                    is DataResult.NoPermission -> {
                        pauseAssistantError =
                            ScreenError(
                                code = result.blocker.code,
                                retryable = false,
                                serverMessage = result.blocker.serverMessage,
                                traceId = result.blocker.traceId,
                            )
                    }
                    is DataResult.Empty -> {
                        pauseAssistantError = ScreenError(code = result.reason.name, retryable = false)
                    }
                }
            } finally {
                pauseAssistantInFlight = false
            }
        }
    }
    // The change-avatar dialog's Save (web AgentProfileEditDialog): a picked image goes through
    // the avatar upload, a pixel avatar or the default through the profile update.
    suspend fun saveAvatar(draft: MembersAgentAvatarDraft): DataResult<*> {
        val callback = onUpdateAgentProfile
        val upload = onUploadAgentAvatar
        if (!canManage || deleted || (draft is MembersAgentAvatarDraft.Upload && upload == null) || callback == null) {
            onUnavailableAction(avatarEditingUnavailable)
            return DataResult.Error(ScreenError("agent_avatar_edit_unavailable", retryable = false))
        }
        if (draft is MembersAgentAvatarDraft.Upload) {
            return checkNotNull(upload)(member.id, draft.file)
        }
        return callback(
            AgentProfileUpdateRequest(
                agentId = member.id,
                displayName = member.displayName,
                description = member.description?.takeIf { it.isNotBlank() },
                avatarUrl = draft.profileAvatarUrl(),
                includeAvatarUrl = true
            )
        )
    }
    val serverMoveMachineId = detail?.summary?.machineId ?: member.membersComputerId
    val serverMoveComputerHidden = detail?.summary?.computerHidden == true || member.agentComputerHidden
    val serverMoveOnComputer = !serverMoveMachineId.isNullOrBlank() || serverMoveComputerHidden
    val rowMoving =
        member.agentMoving ||
            detail?.summary?.moving == true ||
            agentStatusIndicatorState?.agentMoving == true ||
            agentStatusObservedState?.agentMoving == true
    val serverMoveDataSource = remoteControls?.serverMoveDataSource
    val serverMoveOffered = presentation.agentServerMoveEnabled
    val serverMoveEligible =
        member.kind == MemberKind.Agent &&
            canManage &&
            !deleted &&
            !isExternalAgent &&
            !isBoundedPublicProjection &&
            !managedByApp &&
            serverMoveOnComputer &&
            serverMoveDataSource != null
    val serverMoveWatch =
        rememberAgentServerMoveState(
            agentId = member.id,
            enabled = serverMoveEligible && (serverMoveOffered || rowMoving),
            rowMoving = rowMoving,
            dataSource = serverMoveDataSource,
        )
    val serverMove = serverMoveWatch.move
    val movingToServer = isActiveServerMove(serverMove)
    var serverMoveDialogFor by remember(member.id.value) { mutableStateOf<String?>(null) }
    var serverMoveExpandComputerTick by remember(member.id.value) { mutableStateOf(0) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RaftColor.SurfaceWhite)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Web AgentDetailPanel `activityErrorText`: known runtime errors in the app's words (a
            // "not installed" says how the lookup ended and names the runtime, botiverse/slock
            // #12729), anything else as the server put it.
            if (member.kind == MemberKind.Agent) build.raft.app.data.RaftRuntimeCatalogNames.observeCatalogs()
            val runtimeErrorDisplay = member.membersAgentRuntimeErrorDisplay(detail, agentStatusIndicatorState, canViewPrivate)
            val runtimeErrorText = runtimeErrorDisplay?.let { agentRuntimeErrorDisplayText(it) }
            val agentNotTakenEntries =
                if (
                    member.kind == MemberKind.Agent &&
                    (presentation.computerAllowedUsersEnabled || presentation.hasMemberOwnComputer) &&
                    membersAgentAwaitsComputer(
                        machineId = detail?.summary?.machineId ?: member.membersComputerId,
                        deleted = deleted || member.agentDeletedAt?.isNotBlank() == true,
                        isExternalAgent = isExternalAgent,
                        runtime = detail?.summary?.runtime,
                        managedByApp = managedByApp,
                        isBoundedPublicProjection = isBoundedPublicProjection,
                        computerHidden = serverMoveComputerHidden,
                    )
                ) {
                    detail?.summary?.notTakenBy.orEmpty()
                } else {
                    emptyList()
                }
            val agentNotTakenCanEditMachines = membersServerRoleCanEditMachines(remoteControls?.serverRole)
            val agentNotTakenCanMoveNotAutomatic: (String) -> Boolean = { machineId ->
                canViewPrivate && machineId in presentation.notTakenPlaceableMachineIds
            }
            val agentNotTakenServerMembers =
                currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let { sid ->
                    serverMembersState.entryFor(ServerId(sid))?.members.orEmpty()
                }.orEmpty()
            if (member.kind == MemberKind.Agent && presentation.agentProfileV2Enabled) {
                AgentProfileV2Content(
                    inputs =
                        AgentProfileV2Inputs(
                            member = member,
                            currentUserId = currentUserId,
                            currentServerId = currentServerId,
                            serverMembersState = serverMembersState,
                            agentDetailState = agentDetailState,
                            detail = detail,
                            agentActivityLoadState = agentActivityLoadState,
                            activityOverview = activityOverview,
                            runtimeModels = runtimeModels,
                            createAgentFormStore = createAgentFormStore,
                            agentProfileEditAuthority = agentProfileEditAuthority,
                            canViewPrivate = canViewPrivate,
                            canManage = canManage,
                            canManageArchive = canManageArchive,
                            runtimeEditorCanManage = runtimeEditorCanManage,
                            deleted = deleted,
                            isExternalAgent = isExternalAgent,
                            isBoundedPublicProjection = isBoundedPublicProjection,
                            managedByApp = managedByApp,
                            viewerIsGuest = viewerIsGuest,
                            machineStatusRow = machineStatusRow,
                            offlineComputerInputs = offlineComputerInputs,
                            computerOfflineCard = computerOfflineCard,
                            computerRevokedNote = computerRevokedNote,
                            actions = actions,
                            agentDetailActions = agentDetailActions,
                            agentCallbacks = agentCallbacks,
                            timeContext = timeContext,
                            sharedAgentDetailStore = sharedAgentDetailStore,
                            presentation = presentation,
                            accessMode = accessMode,
                            agentStatusObservedState = agentStatusObservedState,
                            agentStatusIndicatorState = agentStatusIndicatorState,
                            memberAvatarResolver = memberAvatarResolver,
                            agentsApiClient = agentsApiClient,
                            externalSetupServerUrl = externalSetupServerUrl,
                            remoteControls = remoteControls,
                            activitySubagentStop = activitySubagentStop,
                            activityWorkers = activityWorkers,
                            activityScreen = activityScreen,
                            migrationVisible = migrationVisible,
                            migrationBinding = effectiveMigrationBinding,
                            migrationState = migrationState,
                            runtimeErrorDisplay = runtimeErrorDisplay,
                            runtimeErrorText = runtimeErrorText,
                            panelNotice = activePanelNotice,
                            onDismissPanelNotice = { panelNotice = null },
                            lifecycleInFlight = lifecycleInFlight,
                            effectiveDiagnosticActionState = effectiveDiagnosticActionState,
                            reportIssueOffered = reportIssueOffered,
                            canPauseAssistant = canPauseAssistant,
                            pauseAssistantInFlight = pauseAssistantInFlight,
                            assistantPausedLocally = assistantPausedLocally,
                            profileStopTurn = profileStopTurn,
                            stopTurnInProgress = turnStopState.inFlightAgentId != null,
                            canRetryRestart = canRetryRestart,
                            retryRestartInProgress =
                                retryRestartInFlight ||
                                    lifecycleInFlight == MembersAgentLifecycleAction.Restart.actionKey,
                            onRetryRestart = { retryRestart() },
                            onRunLifecycleAction = { runLifecycleAction(it) },
                            onOpenRestartReset = { openRestartResetDialog() },
                            onOpenPauseAssistant = { openPauseAssistantDialog() },
                            onCopyDiagnostics = { copyDiagnostics() },
                            onOpenReportIssue = { openReportIssue() },
                            onChangeAvatar = { showAvatarPicker = true },
                            usageTabState = usageTabState,
                            appEventsState = appEventsState,
                            workspaceTreeState = workspaceTreeState,
                            expandedWorkspaceDirs = expandedWorkspaceDirs,
                            loadedWorkspaceDirs = loadedWorkspaceDirs,
                            loadingWorkspaceDirs = loadingWorkspaceDirs,
                            workspaceDirErrors = workspaceDirErrors,
                            onLoadWorkspaceRoot = { loadWorkspaceRoot() },
                            onToggleWorkspaceDirectory = { toggleWorkspaceDirectory(it) },
                            onRetryWorkspaceDirectory = { retryWorkspaceDirectory(it) },
                            onSelectWorkspaceFile = { selectWorkspaceFile(it) },
                            runtimeEditorOpenRequested = runtimeEditorOpenRequested,
                            onRequestOpenRuntimeEditor = { runtimeEditorOpenRequested = true },
                            onRuntimeEditorOpenRequestHandled = { runtimeEditorOpenRequested = false },
                            reminderRuns = presentation.reminderRuns,
                            serverMoveOffered = serverMoveOffered,
                            serverMoveEligible = serverMoveEligible,
                            rowMoving = rowMoving,
                            serverMove = serverMove,
                            serverMoveDataSource = serverMoveDataSource,
                            onRefreshServerMove = serverMoveWatch.refresh,
                            onOpenServerMove = { serverMoveDialogFor = member.id.value },
                            serverMoveExpandComputerTick = serverMoveExpandComputerTick,
                            notTakenBy = agentNotTakenEntries,
                            canEditMachines = agentNotTakenCanEditMachines,
                            canMoveNotAutomatic = agentNotTakenCanMoveNotAutomatic,
                        ),
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
            if (member.kind == MemberKind.Human) {
                MembersHumanDetailHeader(
                    member = member,
                    currentUserId = currentUserId,
                    currentServerId = currentServerId,
                    memberAvatarResolver = memberAvatarResolver,
                    viewerRole = humanActorRole,
                    onBack = onBack,
                    onOpenDirectMessage = onOpenDirectMessage,
                    directMessageOpening = actions.directMessageOpening
                )
            } else {
                MembersDetailHeader(
                    member = member,
                    currentUserId = currentUserId,
                    currentServerId = currentServerId,
                    detail = detail,
                    deleted = deleted,
                    canManage = canManage,
                    canPauseAssistant = canPauseAssistant,
                    canMessage = !membersAgentProfileIsRemote(accessMode),
                    onBack = onBack,
                    onOpenDirectMessage = onOpenDirectMessage,
                    directMessageOpening = actions.directMessageOpening,
                    onStartCall = actions.onStartCall?.takeIf { !membersAgentProfileIsRemote(accessMode) },
                    onOpenLounge =
                        actions.onOpenLounge?.takeIf {
                            agentOffersLounge(
                                deleted = deleted || member.agentDeletedAt?.isNotBlank() == true,
                                personalAssistant =
                                    detail?.summary?.assistantOwnerUserId != null || member.assistantPausedAt != null,
                                remoteProfile = membersAgentProfileIsRemote(accessMode)
                            )
                        },
                    loungeOpening = actions.loungeOpening,
                    onCopyMemberId = onCopyMemberId,
                    agentStatusIndicatorState = agentStatusIndicatorState,
                    memberAvatarResolver = memberAvatarResolver,
                    onManagementMenuAnchorResolverReady = { managementMenuAnchorResolver = it },
                    onRequestManagementMenu = { anchor ->
                        if (anchor != null) {
                            managementMenuAnchor = anchor
                            managementMenuOpen = true
                        }
                    }
                )
            }
            if (member.kind == MemberKind.Agent && activePanelNotice != null) {
                MembersAgentStartErrorNotice(
                    notice = activePanelNotice,
                    onDismiss = { panelNotice = null },
                )
            }
            val runtimeErrorBanner =
                membersAgentRuntimeErrorBannerState(
                    memberKind = member.kind,
                    selectedTab = selectedTab,
                    runtimeErrorText = runtimeErrorText,
                    billingExhausted = runtimeErrorDisplay?.isBillingExhausted == true
                )
            if (runtimeErrorBanner != null) {
                MembersAgentRuntimeErrorBanner(
                    errorText = runtimeErrorBanner.errorText,
                    canViewPrivate = canViewPrivate,
                    showViewLogs = runtimeErrorBanner.showViewLogs,
                    onViewLogs = { selectedTabOverride = MembersAgentDetailTab.Activity },
                    onCopyInfo = { copyDiagnostics() },
                    billingAgentName = member.displayName.takeIf { runtimeErrorBanner.billingExhausted },
                    onOpenModelSettings = openModelSettings,
                    coded = runtimeErrorDisplay as? AgentRuntimeErrorDisplay.Coded
                )
            }
            if (member.kind == MemberKind.Agent && !agentPanelTabOrderReady) {
                // Task #22: cold start without a known tab order. Draw no strip rather than the
                // default order that would reorder a moment later.
                RaftCenteredLoading(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            } else if (member.kind == MemberKind.Agent) {
                // task #232 PR2: the six agent tabs share TabPager with Activity
                // (PR1, #2224). The tab bar stays the tap surface and selection
                // owner; a horizontal swipe on the body settles on a neighbour
                // tab. Gating matches the Activity caller exactly: a page
                // composes real content only while it is the pager's current
                // page AND the selection has settled on it (`active` is the
                // pager's own current-page flag, and onSelectedIndexChange
                // fires once per settle), so an incoming page shows the
                // loading body for the whole drag, then fills — and a
                // keepItemAlive-hidden page stops composing its tab content
                // instead of keeping its effects alive. Per-tab cost therefore equals the
                // previous single `when (selectedTab)`. State that must survive
                // a swipe is hoisted above: workspace tree, chat tick, profile
                // editing, and (agentTabListStates) each tab's scroll position.
                // Keyed by the order: a reorder rebuilds the pager on the selected tab's new index
                // instead of animating across pages that now hold other tabs.
                var revealClassicMovePending by remember(member.id.value) { mutableStateOf(false) }
                AgentRevealMoveEffect(
                    agentId = member.id.value,
                    ready = migrationVisible && effectiveMigrationBinding != null && migrationState.agentId == member.id,
                ) {
                    selectedTabOverride = MembersAgentDetailTab.Profile
                    revealClassicMovePending = true
                }
                val classicProfileStateNoticeShown =
                    membersAgentDetailShowsProfileStateNotice(
                        selectedTab = MembersAgentDetailTab.Profile,
                        avatarManagementMode = initialVisualMode == MembersAgentDetailVisualMode.AvatarManagement,
                        state = agentDetailState,
                    )
                val classicMigrationItemIndex =
                    (if (initialVisualMode != MembersAgentDetailVisualMode.AvatarManagement) 1 else 0) +
                        (if (classicProfileStateNoticeShown) 1 else 0) +
                        1
                LaunchedEffect(revealClassicMovePending, selectedTab, classicMigrationItemIndex) {
                    if (!revealClassicMovePending || selectedTab != MembersAgentDetailTab.Profile) return@LaunchedEffect
                    revealClassicMovePending = false
                    runCatching {
                        agentTabListStates.getValue(MembersAgentDetailTab.Profile).animateScrollToItem(classicMigrationItemIndex)
                    }
                }
                key(visibleTabs) {
                val selectedPagerIndex = membersAgentDetailPagerIndex(visibleTabs, selectedTab)
                TabPager(
                    selectedIndex = selectedPagerIndex,
                    onSelectedIndexChange = { index ->
                        membersAgentDetailPageTab(visibleTabs, index)?.let { selectedTabOverride = it }
                    },
                    pageCount = visibleTabs.size.coerceAtLeast(1),
                    gesturePolicy = TabPagerGesturePolicy(
                        startEdgeInset = raftPlatformTabPagerStartEdgeInsetDp().dp,
                        swipeEnabled = raftPlatformTabPagerSwipeEnabled(),
                    ),
                    keepItemAlive = true,
                    tabBar = {
                        MembersAgentTabBar(
                            tabs = visibleTabs,
                            selectedTab = selectedTab,
                            onSelectedTabChange = { selectedTabOverride = it },
                            onReorderTabs = onAgentPanelTabOrderChange
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) { page, active ->
                    val pageTab = membersAgentDetailPageTab(visibleTabs, page)
                    val shouldComposeTab =
                        membersAgentDetailShouldComposeTab(
                            pageTab = pageTab,
                            selectedTab = selectedTab,
                            visitedTabs = visitedAgentTabs,
                            pageIndex = page,
                            selectedIndex = selectedPagerIndex,
                            active = active,
                        )
                    val tabFetchEnabled =
                        membersAgentDetailShouldFetchTab(
                            pageTab = pageTab,
                            selectedTab = selectedTab,
                            visitedTabs = visitedAgentTabs,
                            active = active,
                        )
                    if (pageTab == null || !shouldComposeTab) {
                        Box(modifier = Modifier.fillMaxSize())
                    } else if (pageTab == MembersAgentDetailTab.Activity) {
                        MembersAgentActivityTab(
                            detail = detail,
                            serverId = currentServerId,
                            agentStatusIndicatorState = agentStatusObservedState,
                            heldByOfflineComputer =
                                membersAgentHeldByOfflineComputer(
                                    computerOffline =
                                        (machineStatusRow(detail?.summary?.machineId) as? MembersMachineStatusRow.Machine)
                                            ?.online == false,
                                    indicator = agentStatusObservedState,
                                    lifecycleStatus = detail?.summary?.status ?: member.agentLifecycleStatus,
                                    external = member.isExternal || agentStatusObservedState?.external == true,
                                ),
                            computerHold = computerHold,
                            loadState = agentActivityLoadState,
                            overview = activityOverview,
                            onOpenComputer = onOpenComputer,
                            onOpenMessage = onOpenActivityMessage,
                            diagnosticActionState = effectiveDiagnosticActionState,
                            onCopyDiagnostics = { copyDiagnostics() },
                            timeContext = timeContext,
                            onOpenUrl = onOpenUrl,
                            autoScrollToLatest = !stableVisualCapture,
                            modifier = Modifier.fillMaxSize(),
                            subagentStop = activitySubagentStop,
                            workers = activityWorkers,
                            screen = activityScreen,
                            bottomSafeArea = presentation.bottomSafeArea,
                            active = active,
                            fetchEnabled = tabFetchEnabled,
                            pendingWorkersRequest = pendingWorkersRequest,
                            onConsumeWorkersRequest = { requestId ->
                                if (pendingWorkersRequest?.id == requestId) {
                                    pendingWorkersRequest = null
                                }
                            },
                        )
                    } else if (pageTab == MembersAgentDetailTab.Usage) {
                        MembersAgentUsageTab(
                            agentId = member.id,
                            serverId = currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId),
                            agentsApiClient = agentsApiClient,
                            timeContext = timeContext,
                            onOpenComputer = onOpenComputer,
                            state = usageTabState,
                            bottomSafeArea = presentation.bottomSafeArea,
                            fetchEnabled = tabFetchEnabled,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        LazyColumn(
                            state = agentTabListStates.getValue(pageTab),
                            modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding().testTag("member-detail-tab-scroll-${pageTab.name.lowercase()}"),
                            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
                        ) {
                            // Web AgentWorkspace's path bar sits right under the tabs: no spacer.
                            if (
                                initialVisualMode != MembersAgentDetailVisualMode.AvatarManagement &&
                                pageTab != MembersAgentDetailTab.Workspace
                            ) {
                                item(key = "member-detail-${member.id.value}-top-spacer") {
                                    // Web AgentDetailPanel's hero sits 20dp under the tabs
                                    // (`py-5`): this slot's 16dp gap plus the hero's 4dp. Web
                                    // AgentAppAccessTab's `py-4` is the slot's 16dp gap alone.
                                    Spacer(
                                        Modifier.height(
                                            when (pageTab) {
                                                MembersAgentDetailTab.Profile,
                                                MembersAgentDetailTab.Apps -> 0.dp
                                                else -> RaftAppSpacing.Sm
                                            }
                                        )
                                    )
                                }
                            }
                            if (
                                membersAgentDetailShowsProfileStateNotice(
                                    selectedTab = pageTab,
                                    avatarManagementMode = initialVisualMode == MembersAgentDetailVisualMode.AvatarManagement,
                                    state = agentDetailState,
                                )
                            ) {
                                item(key = "member-detail-${member.id.value}-state-notice") {
                                    MembersAgentDetailStateNotice(
                                        state = agentDetailState,
                                        modifier = Modifier.padding(horizontal = MembersPageInset)
                                    )
                                }
                            }
                            // This item switches between composables with different remember slots
                            // as the selected tab/member changes.  An implicit index key lets
                            // Kuikly's lazy provider reuse the previous tab's slot table; on
                            // Android that can make rememberCoroutineScope read a Boolean (or
                            // another tab state) as CompositionScopedCoroutineScopeCanceller and
                            // crash while entering the profile.  Keep each member/tab surface a
                            // distinct lazy item so state is disposed/recreated at the boundary.
                            item(key = membersAgentDetailBodyItemKey(member.id.value, pageTab)) {
                                // Kuikly's lazy item key is not sufficient to fence the nested
                                // composition on every renderer.  Give each tab surface its own
                                // Compose group as well, so remember slots from Profile/Chat/etc.
                                // can never be reused across a tab switch.
                                key(pageTab) {
                                    when (pageTab) {
                                    MembersAgentDetailTab.Profile ->
                                        MembersAgentProfileTab(
                                            member = member,
                                            detail = detail,
                                            runtimeModels = runtimeModels,
                                            createAgentFormStore = createAgentFormStore,
                                            agentProfileEditAuthority = agentProfileEditAuthority,
                                            canManage = canManage,
                                            runtimeEditorCanManage = runtimeEditorCanManage,
                                            agentStatusIndicatorState = agentStatusIndicatorState,
                                            agentStatusObservedState = agentStatusObservedState,
                                            agentStatusResolver = agentStatusResolver,
                                            memberAvatarResolver = memberAvatarResolver,
                                            onChangeAvatar = { showAvatarPicker = true },
                                            sharedAgentDetailStore = sharedAgentDetailStore,
                                            storeState = storeState.takeIf { sharedAgentDetailStore != null },
                                            agentDetailActions = agentDetailActions,
                                            onUpdateAgentProfile = onUpdateAgentProfile,
                                            onApplyAgentProfileResult = onApplyAgentProfileResult,
                                            onApplyAgentRuntimeConfigProjection = onApplyAgentRuntimeConfigProjection,
                                            onErrorToast = onAgentErrorToast,
                                            agentsApiClient = agentsApiClient,
                                            archiveInputs = MembersAgentArchiveInputs(
                                                loadArchive = { id ->
                                                    agentsApiClient?.agentArchive(id)
                                                        ?: DataResult.Error(
                                                            ScreenError(code = "archive_unavailable", retryable = false)
                                                        )
                                                },
                                                deleteWorkspace = { id ->
                                                    agentsApiClient?.deleteAgentArchiveWorkspace(id)
                                                        ?: DataResult.Error(
                                                            ScreenError(code = "archive_unavailable", retryable = false)
                                                        )
                                                },
                                                memberNameByUserId = { userId ->
                                                    val serverId = currentServerId
                                                    if (serverId.isNullOrBlank()) {
                                                        null
                                                    } else {
                                                        serverMembersState.entryFor(ServerId(serverId))
                                                            ?.members
                                                            ?.firstOrNull { it.id.value == userId }
                                                            ?.displayName
                                                    }
                                                },
                                                serverMoveEnabled = serverMoveOffered,
                                                loadServerMove = serverMoveDataSource?.let { ds -> { id -> ds.fetchServerMove(id) } },
                                                onOpenMovedAgent = { to ->
                                                    agentServerMoveTargetUrl(externalSetupServerUrl, to)?.let(onOpenUrl)
                                                },
                                                canManageOverride = canManageArchive,
                                            ),
                                            externalSetupServerUrl = externalSetupServerUrl,
                                            cardOrigin = MembersAgentCardOriginInputs(
                                                memberById = { id ->
                                                    currentServerId?.takeIf { it.isNotBlank() }?.let { serverId ->
                                                        serverMembersState.entryFor(ServerId(serverId))
                                                            ?.membersById?.get(id)
                                                    }
                                                },
                                                cancelLogin = agentsApiClient?.let { client ->
                                                    { id -> client.cancelExternalAgentLogin(id) }
                                                }
                                            ),
                                            onUnavailableAction = onUnavailableAction,
                                            lifecycle = MembersAgentLifecycleInputs(
                                                lifecycleInFlight = lifecycleInFlight,
                                                diagnosticActionState = effectiveDiagnosticActionState,
                                                onRunLifecycleAction = { runLifecycleAction(it) },
                                                onOpenRestartReset = { openRestartResetDialog() },
                                                onCopyDiagnostics = { copyDiagnostics() },
                                                onCopyText = { text -> agentDetailActions?.copyDiagnostics(text) ?: Unit },
                                                onReportIssue = { openReportIssue() },
                                                onOpenComputer = onOpenComputer,
                                                onOpenManagedApp = actions.onOpenManagedApp,
                                                onStopTurn = profileStopTurn,
                                                stopTurnInProgress = turnStopState.inFlightAgentId != null,
                                                showActivityDetail = canViewPrivate,
                                                onOpenModelSettings = openModelSettings,
                                                assistantPausedLocally = assistantPausedLocally,
                                                runtimeEditorOpenRequested = runtimeEditorOpenRequested,
                                                onRuntimeEditorOpenRequestHandled = { runtimeEditorOpenRequested = false },
                                                timeContext = timeContext,
                                                onRetryRestart = if (canRetryRestart) ({ retryRestart() }) else null,
                                                retryRestartInProgress =
                                                    retryRestartInFlight ||
                                                        lifecycleInFlight == MembersAgentLifecycleAction.Restart.actionKey,
                                                recentActivity =
                                                    // Web `showRecentActivity`; its turns are the overview's.
                                                    activityOverview?.takeIf {
                                                        membersAgentShowsRecentActivity(visibleTabs = visibleTabs, deleted = deleted)
                                                    }?.let { overview ->
                                                        MembersAgentRecentActivityInputs(
                                                            overview = overview,
                                                            serverId = currentServerId,
                                                            timeContext = timeContext,
                                                            onOpenActivity = {
                                                                pendingWorkersRequest = null
                                                                activityWorkers?.onTimelineIntent?.invoke(build.raft.app.data.AgentWorkerTimelineIntent.Close)
                                                                selectedTabOverride = MembersAgentDetailTab.Activity
                                                            },
                                                            workers = activityWorkers,
                                                            onOpenWorkers = { timeline ->
                                                                nextWorkersRequestId[0] += 1L
                                                                pendingWorkersRequest =
                                                                    MembersAgentWorkersOpenRequest(
                                                                        id = nextWorkersRequestId[0],
                                                                        timeline = timeline,
                                                                    )
                                                                selectedTabOverride = MembersAgentDetailTab.Activity
                                                            },
                                                            expectedRunningWorkers = agentStatusObservedState?.runningWorkers,
                                                        )
                                                    },
                                                computerOfflineCard = computerOfflineCard,
                                                computerRevokedNote = computerRevokedNote,
                                                viewerIsGuest = viewerIsGuest,
                                                movingServerId = currentServerId,
                                                migrationNotice = migrationState.notice.takeIf { migrationVisible },
                                                onRevealMove =
                                                    if (migrationVisible && effectiveMigrationBinding != null) {
                                                        { AgentRevealMoveSignals.requestRevealMove(member.id.value) }
                                                    } else {
                                                        null
                                                    },
                                                computerHold = computerHold,
                                                notTakenBy = agentNotTakenEntries,
                                                canEditMachines = agentNotTakenCanEditMachines,
                                                canMoveNotAutomatic = agentNotTakenCanMoveNotAutomatic,
                                                notTakenCurrentUserId = currentUserId,
                                                notTakenServerMembers = agentNotTakenServerMembers,
                                                onOpenComputerById = actions.onOpenComputerById,
                                            ),
                                            machineStatusRow = machineStatusRow,
                                            timeContext = timeContext,
                                            fixtureStatusFallbackEnabled = stableVisualCapture,
                                            accessMode = accessMode,
                                            // Web profile tab sections are `px-5`.
                                            modifier = Modifier.padding(horizontal = MembersAgentProfileInset)
                                        )
                                    MembersAgentDetailTab.Chat ->
                                        MembersAgentChatTab(
                                            detail = detail,
                                            currentServerId = currentServerId,
                                            serverMembersState = serverMembersState,
                                            timeContext = timeContext,
                                            pageVisibleTick = pageVisibleTick,
                                            modifier = Modifier.padding(horizontal = MembersPageInset),
                                            agentDmPolicyEnabled = presentation.agentDmPolicyEnabled,
                                            agentsApiClient = agentsApiClient,
                                        )
                                    MembersAgentDetailTab.Reminders ->
                                        MembersAgentRemindersTab(
                                            detail = detail,
                                            timeContext = timeContext,
                                            onOpenMessageRef = onOpenReminderMessage,
                                            runsInputs = presentation.reminderRuns?.withOnOpenReminder(null),
                                            modifier = Modifier.padding(horizontal = MembersPageInset)
                                        )
                                    MembersAgentDetailTab.Workspace ->
                                        MembersAgentWorkspaceTab(
                                            treeState = workspaceTreeState,
                                            expandedDirs = expandedWorkspaceDirs,
                                            loadedDirs = loadedWorkspaceDirs,
                                            loadingDirs = loadingWorkspaceDirs,
                                            dirErrors = workspaceDirErrors,
                                            workspacePath = membersAgentWorkspacePath(member.id.value, detail?.summary),
                                            onCopyPath = onCopyAgentIssueReference,
                                            onRefresh = { loadWorkspaceRoot() },
                                            onToggleDirectory = { toggleWorkspaceDirectory(it) },
                                            onRetryDirectory = { retryWorkspaceDirectory(it) },
                                            onSelectFile = { selectWorkspaceFile(it) }
                                        )
                                    MembersAgentDetailTab.Apps ->
                                        MembersAgentAppsTab(
                                            agentId = member.id,
                                            detail = detail,
                                            timeContext = timeContext,
                                            onOpenUrl = onOpenUrl,
                                            appEventsLoader = agentAppEventsLoader,
                                            appEventLoader = agentAppEventLoader,
                                            appAccess = remoteControls?.appAccess,
                                            appEventsState = appEventsState,
                                            fetchEnabled = tabFetchEnabled,
                                            // Web AgentAppAccessTab: `px-5`.
                                            modifier = Modifier.padding(horizontal = MembersAgentProfileInset)
                                        )
                                        MembersAgentDetailTab.Activity,
                                        MembersAgentDetailTab.Usage -> Unit
                                    }
                                }
                            }
                            if (
                                pageTab == MembersAgentDetailTab.Profile &&
                                serverMove != null &&
                                isAgentServerMoveShown(
                                    move = serverMove,
                                    nowEpochMillis = timeContext.nowEpochMillis ?: defaultNowMillis(),
                                )
                            ) {
                                item(key = "member-detail-${member.id.value}-server-move") {
                                    Box(modifier = Modifier.padding(horizontal = MembersAgentProfileInset)) {
                                        AgentServerMoveStatus(
                                            agentId = member.id,
                                            agentName = member.displayName.ifBlank { member.handle },
                                            move = serverMove,
                                            dataSource = serverMoveDataSource,
                                            onChanged = serverMoveWatch.refresh,
                                        )
                                    }
                                }
                            }
                            if (
                                pageTab == MembersAgentDetailTab.Profile &&
                                !movingToServer &&
                                migrationVisible &&
                                effectiveMigrationBinding != null &&
                                migrationState.agentId == member.id
                            ) {
                                item(key = "member-detail-${member.id.value}-migration") {
                                    val liveTime = currentRaftTimeContextProvider
                                    AgentMigrationSection(
                                        state = migrationState,
                                        inputs =
                                            AgentMigrationSectionInputs(
                                                sourceMachineId = detail?.summary?.machineId,
                                                computers = effectiveMigrationBinding.computers,
                                                hostedAvailable = effectiveMigrationBinding.hostedAvailable,
                                                proGate = raftProGateDecision(migrationState.billingPlan, defaultNowMillis()),
                                                proGateChecking = migrationState.billingChecking,
                                                onIntent = effectiveMigrationBinding.store::dispatch,
                                                onOpenBilling = effectiveMigrationBinding.onOpenBilling,
                                                onCopy = onCopyAgentIssueReference,
                                                formatTimestamp = { value ->
                                                    build.raft.app.model.formatRaftTimestampLabel(value, timeContext).takeIf { it.isNotBlank() }
                                                },
                                                onAgentPlacementChanged = effectiveMigrationBinding.onAgentPlacementChanged,
                                                agentRuntime = detail?.summary?.runtime,
                                                placesWithoutSource =
                                                    membersMigrationPlacesWithoutSource(
                                                        executionMode = detail?.summary?.executionMode,
                                                        blocked = agentStatusIndicatorState?.blocked
                                                            ?: agentBlockedState(member.agentBlockedReason)
                                                    ),
                                                agentName = member.displayName.ifBlank { member.handle },
                                                viewerUserId = currentUserId,
                                                formatClock = { value -> formatThreadTimeRevealLabel(value, timeContext).takeIf { it.isNotBlank() } },
                                                // Reading the live time context re-reads the lines that count minutes
                                                // ("at most N more minutes", "N minutes so far") as it ticks, once a
                                                // minute, between status reads that change nothing; the minutes come
                                                // from the wall clock, as the web's `currentTimeMs()`.
                                                nowMillis = {
                                                    liveTime?.current
                                                    defaultNowMillis()
                                                },
                                                computerAgents = effectiveMigrationBinding.computerAgents,
                                                onOpenMigrationLog = effectiveMigrationBinding.onOpenLog,
                                                onInfoToast = effectiveMigrationBinding.onInfoToast,
                                                onOpenComputer = effectiveMigrationBinding.onOpenComputer,
                                                pageVisibleTick = pageVisibleTick,
                                            ),
                                        // The list's own item spacing is the web section's `py-4` bottom.
                                        bottomPadding = 0.dp
                                    )
                                }
                            }
                            // Web: Actions close the profile, after Agent migration.
                            if (pageTab == MembersAgentDetailTab.Profile && !membersAgentProfileIsRemote(accessMode)) {
                                item(key = "member-detail-${member.id.value}-actions") {
                                    MembersAgentProfileActionsSection(
                                        member = member,
                                        detail = detail,
                                        resolvedStatus = agentStatusIndicatorState,
                                        canManage = canManage,
                                        computerOffline = retryRestartComputerOffline,
                                        lifecycleInFlight = lifecycleInFlight,
                                        diagnosticActionState = effectiveDiagnosticActionState,
                                        onRunLifecycleAction = { runLifecycleAction(it) },
                                        onOpenRestartReset = { openRestartResetDialog() },
                                        onCopyDiagnostics = { copyDiagnostics() },
                                        onReportIssue = { openReportIssue() },
                                        reportIssueOffered = reportIssueOffered,
                                        modifier = Modifier.padding(horizontal = MembersAgentProfileInset),
                                        cloudPause = cloudPause,
                                        onMoveToServer =
                                            if (serverMoveEligible && serverMoveOffered && !rowMoving && !movingToServer) {
                                                { serverMoveDialogFor = member.id.value }
                                            } else {
                                                null
                                            },
                                    )
                                }
                            }
                            item(key = "member-detail-${member.id.value}-bottom-spacer") {
                                Spacer(Modifier.height(180.dp))
                            }
                        }
                    }
                }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding(),
                ) {
                    item(key = "member-detail-${member.id.value}-human-content") {
                        MembersHumanDetailSections(
                            member = member,
                            timeContext = timeContext,
                            memberAvatarResolver = memberAvatarResolver,
                            agentStatusResolver = agentStatusResolver,
                            fixtureStatusFallbackEnabled = stableVisualCapture,
                            actorRole = humanActorRole,
                            accessMode = humanAccessMode,
                            currentUserId = currentUserId,
                            currentServerId = currentServerId,
                            ownerCount = humanOwnerCount,
                            onUpdateRole = onUpdateHumanRole,
                            onUpdateDescription = humanRole.onUpdateHumanDescription,
                            onApplyDescription = humanRole.onApplyHumanDescription,
                            onUploadOwnAvatar = humanRole.onUploadOwnAvatar,
                            onApplyOwnAvatar = humanRole.onApplyOwnAvatar,
                            onRemoveMember = onRemoveMember?.takeIf {
                                member.membershipStatus != "removed"
                            },
                            onPromoteGuest = actions.onPromoteGuest,
                            promotingGuest = actions.promotingGuest,
                            onOpenCreatedAgent = onOpenCreatedAgent
                        )
                    }
                    item(key = "member-detail-${member.id.value}-bottom-spacer") {
                        Spacer(Modifier.height(180.dp))
                    }
                }
            }
            }
        }
        val dropdownAnchor = managementMenuAnchor
        if (managementMenuOpen && member.kind == MemberKind.Agent && dropdownAnchor != null) {
            val menuControls =
                agentRuntimeControls(
                    canControl = canManage && !deleted && !isExternalAgent,
                    canStop = canManage && !deleted && !isExternalAgent,
                    online = membersRowAgentOnline(agentStatusIndicatorState?.status),
                    computerOffline = retryRestartComputerOffline,
                    stoppedByPerson = (detail?.summary?.status ?: member.agentLifecycleStatus) == "stopped",
                    cloudPause = cloudPause,
                )
            val menuPrimary =
                when {
                    menuControls.stop -> MembersAgentLifecycleAction.Stop
                    menuControls.start -> MembersAgentLifecycleAction.Start
                    else -> null
                }
            val menuItems =
                buildMembersManagementMenuItems(
                    primaryAction = menuPrimary,
                    canManage = canManage,
                    canPauseAssistant = canPauseAssistant,
                    deleted = deleted,
                    inProgress = lifecycleInFlight != null || pauseAssistantInFlight,
                    computerOffline = retryRestartComputerOffline,
                    startDisabled = menuControls.startDisabled,
                ).map { item ->
                    RaftUiMenuItem(
                        id = item.id,
                        label = item.label.localized(),
                        icon = item.icon,
                        enabled = item.enabled
                    )
                }
            RaftUiControlledMenu(
                expanded = managementMenuOpen,
                anchor = dropdownAnchor,
                items = menuItems,
                onSelect = { id ->
                    managementMenuOpen = false
                    handleMembersManagementMenuSelection(
                        id = id,
                        primaryAction = menuPrimary,
                        openRestartResetDialog = { openRestartResetDialog() },
                        openPauseAssistantDialog = { openPauseAssistantDialog() },
                        runLifecycleAction = { runLifecycleAction(it) }
                    )
                },
                onDismiss = {
                    managementMenuOpen = false
                }
            )
        }
        if (pauseAssistantDialogOpen && (canPauseAssistant || pauseAssistantInFlight) && member.kind == MemberKind.Agent) {
            MembersPauseAssistantDialog(
                agentName = member.displayName.ifBlank { member.handle },
                busy = pauseAssistantInFlight,
                errorMessage = pauseAssistantError?.userFacingMessage(errorStrings),
                errorTraceId = pauseAssistantError?.traceId,
                onConfirm = { confirmPauseAssistant() },
                onDismiss = {
                    if (!pauseAssistantInFlight) {
                        pauseAssistantDialogOpen = false
                        pauseAssistantError = null
                    }
                },
            )
        }
        if (restartResetDialogOpen && member.kind == MemberKind.Agent) {
            val selectedActionResult =
                if (sharedAgentDetailStore != null) {
                    storeState.lastActionResult
                        ?.takeIf { it.actionKey == restartResetSelection.actionKey }
                        ?.let {
                            MembersAgentActionState(
                                action = restartResetSelection,
                                inProgress = false,
                                error = it.error,
                                successLabel = it.successLabel
                            )
                        }
                } else {
                    actionState?.takeIf { it.action == restartResetSelection }
                }
            MembersRestartResetDialog(
                agentName = member.displayName,
                selectedAction = restartResetSelection,
                busy = lifecycleInFlight != null,
                errorMessage = selectedActionResult?.error?.userFacingMessage(errorStrings),
                onSelectedActionChange = { restartResetSelection = it },
                onConfirm = { runLifecycleAction(restartResetSelection, confirmed = true) },
                onDismiss = {
                    if (lifecycleInFlight == null) {
                        restartResetDialogOpen = false
                        restartResetSelection = MembersAgentLifecycleAction.Restart
                        actionState = null
                    }
                }
            )
        }
        if (showAvatarPicker && member.kind == MemberKind.Agent && canManage && !deleted) {
            MembersAgentAvatarDialog(
                member = member,
                currentAvatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, member.id.value),
                onPickFile = onPickAgentAvatarFile,
                onSave = { draft -> saveAvatar(draft) },
                onDismiss = { showAvatarPicker = false }
            )
        }
        if (reportIssueDialogOpen && member.kind == MemberKind.Agent) {
            val reportState = effectiveDiagnosticActionState?.takeIf { it.actionKey == "report" }
            // Web `canIncludeMachineLog` (slock #15306): the reporter attached the agent's
            // machine, or is a server owner/admin; ticked by default only on their own.
            val reportMachine = machineStatusRow(detail?.summary?.machineId) as? MembersMachineStatusRow.Machine
            val ownAttachedMachine = reportMachine?.attachedByCurrentUser == true
            val canIncludeMachineLog =
                membersAgentIssueCanIncludeMachineLog(
                    hasMachine = reportMachine != null,
                    attachedByCurrentUser = ownAttachedMachine,
                    serverRole = remoteControls?.serverRole,
                )
            MembersAgentIssueReportDialog(
                agentName = member.displayName,
                runtimeTranscriptAvailable = detail?.summary?.machineId?.isNotBlank() == true,
                canIncludeMachineLog = canIncludeMachineLog,
                ownAttachedMachine = ownAttachedMachine,
                busy = reportState?.inProgress == true,
                errorMessage =
                    reportState?.error?.let { error ->
                        membersAgentIssueReportErrorMessage(error, error.userFacingMessage(errorStrings))
                    },
                errorTraceId = reportState?.error?.traceId,
                privacyMode = privacyMode,
                onSubmit = { selection -> submitIssueReport(selection, canIncludeMachineLog, ownAttachedMachine) },
                onDismiss = {
                    if (reportState?.inProgress != true) {
                        reportIssueDialogOpen = false
                    }
                }
            )
        }
        issueReportReceipt?.let { receipt ->
            val retryActions = agentDetailActions
            MembersAgentIssueReportReceiptDialog(
                receipt = receipt,
                referenceCopied = issueReportReferenceCopied,
                ticketRetrying = issueTicketRetrying,
                onCopyReference = {
                    onCopyAgentIssueReference(buildMembersAgentIssueReportReference(receipt))
                    issueReportReferenceCopied = true
                },
                onRetryTicket =
                    receipt.ticketRequest?.takeIf { retryActions != null }?.let { ticketRequest ->
                        {
                            if (!issueTicketRetrying) {
                                issueTicketRetrying = true
                                scope.launch {
                                    try {
                                        val retried = requireNotNull(retryActions).retryIssueTicket(ticketRequest)
                                        if (retried !is DataResult.Content) {
                                            onUnavailableAction(issueTicketRetryFailed)
                                        } else if (issueReportReceipt?.reportId == receipt.reportId) {
                                            issueReportReceipt = receipt.copy(ticketId = retried.data)
                                        }
                                    } finally {
                                        issueTicketRetrying = false
                                    }
                                }
                            }
                        }
                    },
                onViewTicket =
                    onOpenFeedbackTicket?.let { open ->
                        { ticketId: String ->
                            issueReportReceipt = null
                            issueReportReferenceCopied = false
                            open(ticketId)
                        }
                    },
                onDismiss = {
                    issueReportReceipt = null
                    issueReportReferenceCopied = false
                }
            )
        }
        val activePendingConfirmation =
            if (sharedAgentDetailStore != null) storePendingConfirmation else pendingConfirmation
        activePendingConfirmation?.let { action ->
            // task #515: archive (the former delete) gains the web
            // `AgentArchiveDialog` contract — "keep on the Computer" vs "delete
            // the workspace" — only when this agent actually has a workspace on
            // a Computer, matching the web gate `hasComputerWorkspace`
            // (`machineId` set, not an external runtime).
            val archiveHasComputerWorkspace =
                action == MembersAgentLifecycleAction.Delete &&
                    membersAgentArchiveHasComputerWorkspace(
                        machineId = detail?.summary?.machineId,
                        isExternalAgent = isExternalAgent
                    )
            var archiveWorkspaceChoice by remember(member.id.value, detail?.summary?.machineId) {
                mutableStateOf(AgentArchiveWorkspaceChoice.Keep)
            }
            // Reuse the shared unified dialog (React ConfirmDialog is a plain
            // card: uppercase 18px title + X, no header divider, max-w-sm).
            RaftUnifiedDialog(
                title = membersLifecycleConfirmTitle(action, member.displayName).raftDisplayUppercase(),
                dismissEnabled = lifecycleInFlight != action.actionKey,
                dismissOnOutsideTap = false,
                maxWidth = 384.dp,
                contentPadding = 24.dp,
                onDismiss = {
                    if (sharedAgentDetailStore != null) {
                        sharedAgentDetailStore.dispatch(SharedAgentDetailIntent.DismissConfirmation)
                    } else {
                        pendingConfirmation = null
                    }
                }
            ) {
                MembersLifecycleConfirmation(
                    action = action,
                    agentName = member.displayName,
                    busy = lifecycleInFlight == action.actionKey,
                    archiveHasComputerWorkspace = archiveHasComputerWorkspace,
                    archiveComputerName = detail?.summary?.machineName?.takeIf { it.isNotBlank() }
                        ?: stringResource(Res.string.member_archive_unknown_computer),
                    archiveWorkspaceChoice = archiveWorkspaceChoice,
                    onArchiveWorkspaceChoiceChange = { archiveWorkspaceChoice = it },
                    archiveBlockedByMove = action == MembersAgentLifecycleAction.Delete && (rowMoving || movingToServer),
                    onConfirm = { runLifecycleAction(action, confirmed = true, workspaceChoice = archiveWorkspaceChoice) },
                    onCancel = {
                        if (sharedAgentDetailStore != null) {
                            sharedAgentDetailStore.dispatch(SharedAgentDetailIntent.DismissConfirmation)
                        } else {
                            pendingConfirmation = null
                            actionState = null
                        }
                    }
                )
            }
        }
        if (serverMoveDialogFor == member.id.value && serverMoveEligible && serverMoveDataSource != null) {
            AgentServerMoveDialog(
                agentId = member.id,
                agentHandle = detail?.summary?.name?.takeIf { it.isNotBlank() } ?: member.handle,
                dataSource = serverMoveDataSource,
                onClose = { serverMoveDialogFor = null },
                onStarted = {
                    serverMoveDialogFor = null
                    serverMoveWatch.refresh()
                    serverMoveExpandComputerTick += 1
                },
            )
        }
    }
}

internal fun DataResult<AgentLifecycleActionResult>.membersLifecycleError(action: MembersAgentLifecycleAction): ScreenError? =
    when (this) {
        is DataResult.Content ->
            if (data.success) null else ScreenError("agent_${action.actionKey}_failed")
        is DataResult.Empty -> ScreenError(reason.name, retryable = false)
        is DataResult.Error -> error
        is DataResult.NoPermission ->
            ScreenError(
                code = blocker.code,
                retryable = false,
                serverMessage = blocker.serverMessage,
                serverCode = blocker.serverCode,
                traceId = blocker.traceId,
                httpStatus = if (blocker.isAuthSessionBlocker()) 401 else 403,
            )
    }

internal data class MembersManagementMenuItemSpec(
    val id: String,
    val label: StringDesc,
    val icon: RaftLucideIconName,
    val enabled: Boolean
)

internal const val MEMBERS_ACTION_PAUSE_ASSISTANT = "pause-assistant"

internal fun buildMembersManagementMenuItems(
    primaryAction: MembersAgentLifecycleAction?,
    canManage: Boolean,
    deleted: Boolean,
    inProgress: Boolean,
    canPauseAssistant: Boolean = false,
    computerOffline: Boolean = false,
    startDisabled: Boolean = false,
): List<MembersManagementMenuItemSpec> {
    // The agent More menu holds runtime controls (for managers) and Pause assistant (for server
    // owners/admins viewing another member's active assistant); there is no Stop Current Turn item.
    if (deleted || (!canManage && !canPauseAssistant)) return emptyList()
    val items = mutableListOf<MembersManagementMenuItemSpec>()
    if (canManage) {
        if (primaryAction != null) {
            items += MembersManagementMenuItemSpec(
                id = primaryAction.actionKey,
                label = when {
                    primaryAction == MembersAgentLifecycleAction.Start && startDisabled -> Res.string.agent_detail_computer_waking.desc()
                    primaryAction == MembersAgentLifecycleAction.Start -> Res.string.member_action_start_agent.desc()
                    primaryAction == MembersAgentLifecycleAction.Stop -> Res.string.member_action_stop_agent.desc()
                    else -> primaryAction.label.desc()
                },
                icon = primaryAction.iconName,
                enabled = !inProgress && !(primaryAction == MembersAgentLifecycleAction.Start && startDisabled)
            )
        }
        if (!computerOffline) {
            items += MembersManagementMenuItemSpec(
                id = MembersAgentLifecycleAction.Restart.actionKey,
                label = Res.string.member_label_restart_reset.desc(),
                icon = RaftLucideIconName.RotateCcw,
                enabled = !inProgress
            )
        }
    }
    if (canPauseAssistant) {
        items += MembersManagementMenuItemSpec(
            id = MEMBERS_ACTION_PAUSE_ASSISTANT,
            label = Res.string.assistant_pause_action.desc(),
            icon = RaftLucideIconName.Pause,
            enabled = !inProgress
        )
    }
    return items
}

private fun handleMembersManagementMenuSelection(
    id: String,
    primaryAction: MembersAgentLifecycleAction?,
    openRestartResetDialog: () -> Unit,
    openPauseAssistantDialog: () -> Unit,
    runLifecycleAction: (MembersAgentLifecycleAction) -> Unit
) {
    if (id == MembersAgentLifecycleAction.Restart.actionKey) {
        openRestartResetDialog()
        return
    }
    if (id == MEMBERS_ACTION_PAUSE_ASSISTANT) {
        openPauseAssistantDialog()
        return
    }
    val action = MembersAgentLifecycleAction.values().firstOrNull { it.actionKey == id }
        ?: primaryAction?.takeIf { it.actionKey == id }
    if (action != null) {
        runLifecycleAction(action)
    }
}

private fun DataResult<AgentWorkspaceTreeSnapshot>.toMembersWorkspaceTreeState(): MembersAgentWorkspaceTreeState =
    when (this) {
        is DataResult.Content -> MembersAgentWorkspaceTreeState.Content(data)
        is DataResult.Empty -> MembersAgentWorkspaceTreeState.Empty
        is DataResult.Error -> MembersAgentWorkspaceTreeState.Error(error)
        is DataResult.NoPermission -> MembersAgentWorkspaceTreeState.NoPermission(blocker)
    }
