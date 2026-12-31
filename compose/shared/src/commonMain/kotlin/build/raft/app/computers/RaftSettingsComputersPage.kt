package build.raft.app

import build.raft.app.components.enabled
import build.raft.app.components.rememberRaftRealtimePagePullToRefreshMode
import build.raft.app.components.silent
import build.raft.app.data.raftSelectedServerIdFlow
import build.raft.app.nav.LocalRaftStackPageInMotion
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.LocalRaftSafeAreaInsets
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.app.resources.*
import build.raft.app.nav.raftEffectivePaneContext
import build.raft.app.settings.LocalRaftPhoneTabRootBottomInset
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.SettingsDetailShell
import build.raft.app.settings.StandaloneSettingsEffectHandler
import build.raft.app.settings.iconName
import build.raft.app.settings.openRaftUpgradeDialog
import build.raft.app.settings.rememberStandaloneSettingsEnvironment
import build.raft.app.shell.RAFT_SHELL_SERVER_ID
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.raftWindowWide
import build.raft.app.thread.dispatch
import build.raft.app.thread.icon
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import build.raft.app.data.ComputerHandoverState
import build.raft.app.data.ComputerLoginStepAction
import build.raft.app.data.ComputerPrivateNetworkGrants
import build.raft.app.data.ComputerProcJobSnapshot
import build.raft.app.data.ComputerProcJobStopResult
import build.raft.app.data.ComputerReadinessEntry
import build.raft.app.data.ComputerRuntimeRescanResult
import build.raft.app.data.DataResult
import build.raft.app.data.isRuntimeDeprecatedOnServer
import build.raft.app.data.NetworkComputerHandoverRepository
import build.raft.app.data.NetworkComputerPlacementRepository
import build.raft.app.data.NetworkComputerPrivateNetworkGrantsRepository
import build.raft.app.data.RaftAgentCreateEntry
import build.raft.app.data.RaftRackUsageLinesMemory
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.RaftAgentsNetworkApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RaftComputersNetworkApi
import build.raft.app.data.RealMemberRepository
import build.raft.app.data.SharedCreateAgentCoordinator
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.RuntimeAccountUsageKey
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RaftComputersRackUsageSession
import build.raft.app.data.raftComputersRackPeekUsageKeys
import build.raft.app.data.raftComputersRackUsageKeys
import build.raft.app.data.raftComputersRackUsageLoadsForOwner
import build.raft.designsystem.components.RaftTextFieldDefaults
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.components.RaftMeter
import build.raft.designsystem.components.RaftMeterSize
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import build.raft.designsystem.components.raftGrayscale
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import build.raft.app.base.Utils
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Page
import build.raft.app.compat.pager.Pager
import build.raft.app.data.COMPUTER_ACTION_DELETE
import build.raft.app.data.COMPUTER_ACTION_DESCRIPTION
import build.raft.app.data.COMPUTER_ACTION_RENAME
import build.raft.app.data.COMPUTER_ACTION_OWNER
import build.raft.app.model.MemberProfile
import build.raft.app.data.SettingsComputerOwnerRequest
import build.raft.designsystem.components.RaftToastIntent
import build.raft.app.data.COMPUTER_ACTION_SCAN_WORKSPACES
import build.raft.app.data.ComputerAgentOwner
import build.raft.app.data.ComputerOthersAgent
import build.raft.app.data.ComputerOthersAgentsRepository
import build.raft.app.data.NetworkComputerOthersAgentsRepository
import build.raft.app.data.isOwnComputerAgent
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.ServerRuntimeCatalog
import build.raft.app.base.BridgeModule
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedComputersStore
import build.raft.app.data.RealtimeGuardedActiveThreadSink
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputersSnapshot
import build.raft.app.data.SettingsComputerAgentSnapshot
import build.raft.app.data.SettingsComputerControlState
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.SettingsComputerDescriptionUpdateRequest
import build.raft.app.data.SettingsComputerDetailSnapshot
import build.raft.app.data.SettingsComputerRenameRequest
import build.raft.app.data.SettingsComputerWorkspaceSnapshot
import build.raft.app.data.SharedSettingsActionState
import build.raft.app.data.SettingsComputerUpgradeFailureHintSnapshot
import build.raft.app.data.SharedSettingsDestination
import build.raft.app.data.AddComputerCodeSubmitting
import build.raft.app.data.SharedSettingsEffect
import build.raft.app.data.SharedSettingsIntent
import build.raft.app.data.SharedSettingsViewModel
import build.raft.app.data.isRefreshing
import build.raft.designsystem.components.RaftPullToRefreshStyle
import build.raft.app.components.RaftStorePullToRefreshBox
import build.raft.app.components.rememberRaftTextareaEditorModifier
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.iconName
import build.raft.app.localized
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.members.MembersMenuIcon
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.members.RaftMembersPayload
import build.raft.app.members.iconName
import build.raft.app.members.localized
import build.raft.app.members.memberRemovalImpactJoinLocalized
import build.raft.app.members.membersLocalizedCreatedDateOrNull
import build.raft.app.members.toMemberDetailPageData
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftCardVariant
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonVariant
import androidx.compose.foundation.layout.heightIn
import build.raft.designsystem.components.RaftDescriptionList
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.RaftDescriptionListDirection
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowValue
import build.raft.designsystem.components.RaftListRowMeta
import build.raft.app.data.ComputersRackView
import build.raft.app.data.ComputersRackSortKey
import build.raft.app.model.ComputerPairingChanged
import build.raft.app.model.ComputerRestartDone
import build.raft.app.model.RaftRelativeTimeLabel
import build.raft.app.model.RaftRelativeTimeUnit
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.offset
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.key
import build.raft.designsystem.components.raftMaskFadeX
import build.raft.app.data.ComputersRackGroupBy
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.designsystem.components.RaftEmptyState
import androidx.compose.ui.platform.testTag
import build.raft.designsystem.components.RaftPresence
import build.raft.designsystem.components.RaftSection
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.RaftTextarea
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftPlatformPullToRefreshStyle

const val SETTINGS_COMPUTERS_PAGE = "compose_settings_computers"

/**
 * Native Settings > Computers (replaces the embedded web Computers surface). Page data carries
 * shell identity only; with [SETTINGS_COMPUTER_ID] (and the target server in
 * [RAFT_SHELL_SERVER_ID]) it is the detail page of that one machine. Content comes from the shared
 * settings store, i.e. `GET servers/:serverId/machines`, `GET agents` and, on demand,
 * `GET servers/:serverId/machines/:id/workspaces`.
 */
@Page(SETTINGS_COMPUTERS_PAGE, supportInLocal = true)
internal class RaftSettingsComputersPage : AuthenticatedProductPager(AuthenticatedProductRoute.SettingsComputers) {
    override fun willInit() {
        super.willInit()
        setAuthenticatedContent { RaftSettingsComputersRoute(raftPageVisible) }
    }
}

@Composable
internal fun RaftSettingsComputersRoute(pageVisible: Boolean = true) {
    val pager = LocalActivity.current.getPager() as Pager
    val target =
        remember(pager.pageData.params.toString()) {
            pager.pageData.params.optString(SETTINGS_COMPUTER_ID).trim().takeIf { it.isNotBlank() }?.let { machineId ->
                RaftComputerPageTarget(
                    machineId = machineId,
                    serverId = pager.pageData.params.optString(RAFT_SHELL_SERVER_ID).trim().takeIf { it.isNotBlank() },
                )
            }
        }
    if (target == null) {
        RaftSettingsComputersScreen(pager, pageVisible)
    } else {
        RaftSettingsComputerDetailScreen(pager, target, pageVisible)
    }
}

/**
 * The pending "open Add Computer" request against the page's load: null while it is still loading
 * (wait), true once its snapshot is in (open), false when the load ended without one (drop).
 */
internal fun raftComputersOpenAddOnLoad(state: ScreenLoadState<SettingsComputersSnapshot>): Boolean? =
    when (state) {
        ScreenLoadState.Loading -> null
        is ScreenLoadState.Content -> state.data.canAddComputer
        else -> false
    }

/**
 * The pending "open Create Agent" link request against the page's load: null while loading (wait),
 * true when the viewer may create agents by role or on at least one Computer (`canCreateAgents`,
 * slock #20326), false when empty (no loaded server snapshot), failed, or refused.
 */
internal fun raftComputersOpenCreateAgentOnLoad(state: ScreenLoadState<SettingsComputersSnapshot>): Boolean? =
    when (state) {
        ScreenLoadState.Loading -> null
        is ScreenLoadState.Content ->
            state.data.canManageServer ||
                state.data.computers.any { it.canCreateAgents == true } ||
                (state.data.serverCanAddComputer == null && state.data.canAddComputer)
        is ScreenLoadState.Empty,
        is ScreenLoadState.Error,
        is ScreenLoadState.NoPermission -> false
    }

internal data class RaftComputerPageTarget(val machineId: String, val serverId: String?)

/** The usage sheet open on the Computers page: whose usage, the runtime's name and its reported version. */
private data class RaftComputersOpenUsage(
    val key: RuntimeAccountUsageKey,
    val label: String,
    val runtimeVersion: String?,
    /** The rack column's runtime, for its sign-in. */
    val runtimeId: String? = null,
    val computerName: String? = null,
    val runtimeReadiness: ComputerReadinessEntry? = null,
)

private data class RaftComputersFirstFrame(val computersStore: SharedComputersStore, val serverId: String?)

@Composable
private fun rememberRaftComputersFirstFrame(bridge: BridgeModule, storeScope: RaftShellStoreScope): RaftComputersFirstFrame {
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    return remember(sharedStores, storeScope) {
        RaftComputersFirstFrame(
            computersStore = sharedStores.computersStore(storeScope),
            serverId = sharedStores.currentSelectedServerIdOrNull(storeScope),
        )
    }
}

/** The page's own load state, or — while that is still Loading — the cached snapshot. */
internal fun <T> raftComputersFirstFrameState(state: ScreenLoadState<T>, cached: T?): ScreenLoadState<T> =
    if (state == ScreenLoadState.Loading && cached != null) ScreenLoadState.Content(cached) else state

private sealed interface RaftComputersSessionRead {
    data object Pending : RaftComputersSessionRead

    data class Read(val currentServerId: String?) : RaftComputersSessionRead
}

/**
 * The shell's current server, read reactively: re-read on every auth-session event (server switch,
 * sign-out) and emitted only when it actually changes.
 */
@Composable
private fun rememberRaftComputersSession(
    authStore: RaftAuthSessionStore,
    firstFrameServerId: String? = null,
): State<RaftComputersSessionRead> =
    produceState<RaftComputersSessionRead>(
        // First frame: the shell's selected server (synchronous), so a cached page paints at once;
        // the session read below confirms or corrects it.
        firstFrameServerId?.let { RaftComputersSessionRead.Read(it) } ?: RaftComputersSessionRead.Pending,
        authStore,
    ) {
        authStore.raftSelectedServerIdFlow().collect { serverId ->
            val next = RaftComputersSessionRead.Read(serverId)
            if (next != value) value = next
        }
    }

/**
 * Routes `computer:restart:done` for [serverId] into the page's settings store while the page is
 * visible so the local restart progress indicator completes immediately, and `computer_pairing:*`
 * for the Add Computer sheet's pairing. Machine list/detail
 * status updates flow from `SharedComputersStore` through the provider-level realtime and sync
 * owners (#wg-mobile-feedback:#273).
 */
@Composable
private fun RaftComputerRestartDoneEffect(
    pager: Pager,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    visible: Boolean,
    dispatch: (SharedSettingsIntent) -> Unit,
) {
    val bridge = Utils.bridgeModule(pager.pagerId)
    val owner = remember(bridge, storeScope) { RaftSharedStoreRegistry.get(bridge).realtimeDomainEventOwner(storeScope) }
    val latestDispatch by rememberUpdatedState(dispatch)
    val subscribedServerId = serverId?.takeIf { visible }
    DisposableEffect(owner, subscribedServerId) {
        if (subscribedServerId == null) return@DisposableEffect onDispose {}
        val sink =
            RealtimeGuardedActiveThreadSink { eventServerId, event ->
                if (eventServerId == subscribedServerId && event is ComputerRestartDone && event.machineId.isNotBlank()) {
                    latestDispatch(SharedSettingsIntent.ApplyRealtimeEvent(subscribedServerId, event))
                }
                // Add Computer's pairing: the person's own sockets, matched by the pairing's row id in the store.
                if (event is ComputerPairingChanged) latestDispatch(SharedSettingsIntent.ApplyRealtimeEvent(subscribedServerId, event))
            }
        owner.registerGuardedActiveThreadSink(sink)
        onDispose { owner.unregisterGuardedActiveThreadSink(sink) }
    }
}

// region List

@Composable
private fun RaftSettingsComputersScreen(pager: Pager, pageVisible: Boolean) {
    val bridge = Utils.bridgeModule(pager.pagerId)
    val environment = rememberStandaloneSettingsEnvironment(pager, bridge)
    val settingsViewModel: SharedSettingsViewModel =
        viewModel(key = "standalone-settings-computers") {
            SharedSettingsViewModel(environment.dataSource) { bridge.log("settings_computers $it") }
        }
    val settingsState by settingsViewModel.state.collectAsState()
    val navigationScope = rememberCoroutineScope()
    val firstFrame = rememberRaftComputersFirstFrame(bridge, environment.storeScope)
    // Data-layer plan step 5: until the page's own load lands, the first frames read the shell's
    // machine cache (memory, seeded from disk on a cold start) instead of a spinner.
    val cachedComputers = remember(firstFrame) { firstFrame.computersStore.currentSettingsComputers(firstFrame.serverId) }
    LaunchedEffect(Unit) {
        bridge.log("settings_computers_open target=list")
        settingsViewModel.dispatch(SharedSettingsIntent.LoadPageContent(SharedSettingsDestination.Computers))
    }
    val session by rememberRaftComputersSession(environment.authStore, firstFrame.serverId)
    val currentServerId = (session as? RaftComputersSessionRead.Read)?.currentServerId
    // A card's ⋯ → Create agent: the canonical create form, as the signed-in owner of this page's server.
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val routeOwner by
        remember(sharedStores, environment.storeScope) {
            sharedStores.authenticatedRouteOwnerFlow(environment.storeScope)
        }.collectAsState(sharedStores.currentAuthenticatedRouteOwner(environment.storeScope))
    val createAgentOwner = routeOwner?.takeIf { currentServerId != null && it.serverId == currentServerId }
    var createAgentMachineId by remember { mutableStateOf<String?>(null) }
    var createAgentServerPlan by remember { mutableStateOf<String?>(null) }
    fun openAgentProfile(agentId: String) {
        val pageData =
            RaftMembersPayload(instanceId = "settings-computers-agent").toMemberDetailPageData(
                MemberDetailIdentity(MemberId(agentId), MemberKind.Agent, currentServerId?.let(::ServerId))
            )
        if (pageData == null) {
            bridge.log("settings_computers_open_agent_skip reason=invalid_agent")
        } else {
            pager.openRaftPage(
                pageName = MEMBER_DETAIL_PAGE,
                pageData = pageData,
                storeScopeOverride = environment.storeScope,
                onMissingScope = { bridge.log("settings_computers_open_agent_skip reason=missing_shell_scope") },
            )
        }
    }
    // A created agent stays on this page with a "Created <name>" toast whose View opens its DM; an
    // external agent opens its profile (setup guide), as web CreateAgentDialog (slock #14482).
    val createdAgentReceipt =
        rememberRaftCreatedAgentReceipt(
            pager = pager,
            bridge = bridge,
            storeScope = environment.storeScope,
            openSetupGuide = { agent -> openAgentProfile(agent.id.value) },
        )
    RaftComputersAfterMotionEffect(createAgentOwner) {
        if (createAgentOwner == null) createAgentMachineId = null
        createAgentServerPlan =
            createAgentOwner?.let { owner ->
                runCatchingPreservingCancellation {
                    environment.authStore.readSession()?.servers?.firstOrNull { it.id == owner.serverId }?.toServerSummary()?.plan
                }.getOrNull()
            }
    }
    RaftComputerRestartDoneEffect(pager, environment.storeScope, currentServerId, pageVisible, settingsViewModel::dispatch)
    StandaloneSettingsEffectHandler(pager, environment, settingsState, settingsViewModel::dispatch)
    LaunchedEffect(settingsState.effect) {
        // A finished Add Computer dialog lands on the new machine, as the web dialog does.
        val effect = settingsState.effect as? SharedSettingsEffect.OpenComputer ?: return@LaunchedEffect
        val serverId = environment.authStore.readSession()?.currentServerId
        settingsComputerRouteIdentity(serverId, effect.machineId)?.let { pager.openSettingsComputerPage(environment.storeScope, it) }
    }
    // Create Agent's "Add Computer" lands here with [SETTINGS_COMPUTERS_OPEN_ADD]: open the dialog
    // once, on the page's own loaded snapshot (it carries the add permission); a failed load just
    // shows the page.
    var openAddComputerPending by remember { mutableStateOf(pager.pageData.params.optBoolean(SETTINGS_COMPUTERS_OPEN_ADD)) }
    LaunchedEffect(openAddComputerPending, settingsState.computers) {
        if (!openAddComputerPending) return@LaunchedEffect
        val open = raftComputersOpenAddOnLoad(settingsState.computers) ?: return@LaunchedEffect
        openAddComputerPending = false
        if (open) settingsViewModel.dispatch(SharedSettingsIntent.ShowAddComputerDialog)
    }
    // A `?dialog=create-agent` link lands here with [SETTINGS_COMPUTERS_OPEN_CREATE_AGENT]: open the
    // create form once the page's own snapshot says this viewer may add (owners and admins, web
    // `createAgents`), with no computer preselected (the form picks one as usual).
    var openCreateAgentPending by remember { mutableStateOf(pager.pageData.params.optBoolean(SETTINGS_COMPUTERS_OPEN_CREATE_AGENT)) }
    LaunchedEffect(openCreateAgentPending, settingsState.computers, createAgentOwner) {
        if (!openCreateAgentPending || createAgentOwner == null) return@LaunchedEffect
        val open = raftComputersOpenCreateAgentOnLoad(settingsState.computers) ?: return@LaunchedEffect
        openCreateAgentPending = false
        bridge.log("settings_computers_link_create_agent open=$open")
        if (open) createAgentMachineId = ""
    }
    val computersLoadState =
        raftComputersFirstFrameState(settingsState.computers, cachedComputers?.takeIf { firstFrame.serverId == currentServerId })
    val model = raftComputersListModel(computersLoadState)
    val refreshing = settingsState.isRefreshing(SharedSettingsDestination.Computers)
    val refreshErrorCode =
        raftComputersRefreshErrorCode(
            hasContent = computersLoadState is ScreenLoadState.Content,
            routeErrorCode = settingsState.routeErrorCode,
            refreshing = refreshing,
        )
    // Runtime usage on the cards (Tenny's request rules, [RaftComputersRackUsageSession]): read when
    // the page opens and on pull-to-refresh only, through the usage sheet's store (60 s cache, at
    // most 4 reads in flight), for online computers the viewer may see the usage of. The rows are
    // the store's (permission-gated), never the first frame's cache.
    val usageAccess = rememberShellRuntimeAccountUsageAccess()
    val usageSession = remember(usageAccess.store) { RaftComputersRackUsageSession(usageAccess.store) }
    val usageScope = rememberCoroutineScope()
    val usageServerId = usageAccess.serverId?.takeIf { it == currentServerId }
    var usageReads by
        remember(usageAccess.owner, usageServerId) {
            mutableStateOf<Map<RuntimeAccountUsageKey, RuntimeAccountUsageLoad>>(emptyMap())
        }
    val authoritativeComputers = (settingsState.computers as? ScreenLoadState.Content)?.data?.computers
    val displayedComputers = (computersLoadState as? ScreenLoadState.Content)?.data?.computers.orEmpty()
    val usageKeys =
        raftComputersRackUsageKeys(
            owner = usageAccess.owner,
            serverId = usageServerId,
            computers = authoritativeComputers.orEmpty(),
        )
    // Frame-1 synchronous peek of already-loaded owner-scoped usage snapshots so revisiting
    // Settings › Computers never flashes blank/placeholder usage cards while refreshing.
    val peekUsageKeys =
        remember(usageAccess.owner, usageServerId, authoritativeComputers, displayedComputers) {
            raftComputersRackPeekUsageKeys(
                owner = usageAccess.owner,
                serverId = usageServerId,
                computers = authoritativeComputers ?: displayedComputers,
                includeUnpermissionedCached = authoritativeComputers == null,
            )
        }
    val peekedUsageReads =
        remember(usageSession, usageAccess.owner, usageServerId, peekUsageKeys) {
            usageSession.peekSync(peekUsageKeys, allowExpiredLoaded = true)
        }
    // How many lines each usage line drew last time, for its placeholder while it is read again (web rackUsageLines).
    val usageLinesMemory = remember { RaftRackUsageLinesMemory(raftSharedPreferenceStore()) }
    // Coalesce bursty usage read completions (up to 4 in flight across many computers) into a
    // single state commit per short frame window instead of recomposing the whole page per line.
    val usageBatch = remember(usageAccess.owner, usageServerId) { RaftRackPendingUsageBatch() }
    DisposableEffect(usageBatch) {
        onDispose { usageBatch.dispose() }
    }
    val onUsageResult: (RuntimeAccountUsageKey, RuntimeAccountUsageLoad) -> Unit = { key, load ->
        if (load == RuntimeAccountUsageLoad.Superseded) {
            usageAccess.onIdentityChanged()
        } else {
            raftRackUsageTwoLines(key.provider, load)?.let { usageLinesMemory.remember(key.serverId, key.machineId, key.provider, it) }
            if (!usageBatch.disposed) {
                usageBatch.pending[key] = load
                if (usageBatch.flushJob?.isActive != true) {
                    usageBatch.flushJob =
                        usageScope.launch {
                            kotlinx.coroutines.delay(RAFT_COMPUTERS_USAGE_BATCH_WINDOW_MS)
                            if (!usageBatch.disposed && usageBatch.pending.isNotEmpty()) {
                                val flushed = HashMap(usageBatch.pending)
                                usageBatch.pending.clear()
                                usageReads = usageReads + flushed
                            }
                        }
                }
            }
        }
    }
    RaftComputersAfterMotionEffect(usageKeys) {
        // Outside this effect's scope: a list update must not cancel a read already counted as made.
        if (usageKeys.isNotEmpty()) usageScope.launch { usageSession.open(usageKeys, onUsageResult) }
    }
    val usageLoads =
        remember(peekedUsageReads, usageReads, usageAccess.owner, usageServerId) {
            raftComputersRackUsageLoadsForOwner(
                peeked = peekedUsageReads,
                live = usageReads,
                owner = usageAccess.owner,
                serverId = usageServerId,
            )
        }
    // A line read but not answered yet is pending (web `rackRuntimeCell` "pending"): placeholders, not "—".
    val usagePending =
        remember(usageKeys, usageLoads, usageServerId, usageLinesMemory) {
            val pending = usageKeys.filter { usageLoads[it.machineId]?.get(it.provider) == null }.mapTo(HashSet()) { it.machineId to it.provider }
            RaftRackUsagePending(
                isPending = { machineId, provider -> (machineId to provider) in pending },
                twoLines = { machineId, provider -> usageServerId?.let { usageLinesMemory.twoLines(it, machineId, provider) } ?: false },
            )
        }
    var openUsage by remember { mutableStateOf<RaftComputersOpenUsage?>(null) }
    var deleteComputerId by remember { mutableStateOf<String?>(null) }
    var actionConfirm by remember { mutableStateOf<RaftComputerActionConfirm?>(null) }
    val latestUsageKeys by rememberUpdatedState(usageKeys)
    val latestPageVisible by rememberUpdatedState(pageVisible)
    val usageFreshnessGate =
        remember(usageServerId) {
            build.raft.app.data.RaftFreshnessGate(
                nowMillis = { build.raft.app.data.raftForegroundGateNowMillis() },
                trackOutcome = true,
            )
        }
    fun launchUsageSilentCatchUp() {
        val keys = latestUsageKeys
        if (keys.isEmpty()) {
            usageFreshnessGate.onCatchUpCompleted(succeeded = true, visible = latestPageVisible)
            return
        }
        usageScope.launch {
            var succeeded = false
            try {
                usageSession.silentRefresh(keys, onUsageResult)
                succeeded = true
            } finally {
                val followUp = usageFreshnessGate.onCatchUpCompleted(succeeded = succeeded, visible = latestPageVisible)
                if (followUp != null) {
                    launchUsageSilentCatchUp()
                }
            }
        }
    }
    LaunchedEffect(usageServerId) {
        if (usageServerId == null) return@LaunchedEffect
        build.raft.app.data.RaftFreshnessSignal.events.collect { event ->
            if (usageFreshnessGate.onEvent(event, serverId = usageServerId, visible = latestPageVisible) != null) {
                launchUsageSilentCatchUp()
            }
        }
    }
    LaunchedEffect(pageVisible, usageServerId) {
        if (pageVisible && usageServerId != null) {
            if (usageFreshnessGate.onVisibilityChanged(visible = true, serverId = usageServerId) != null) {
                launchUsageSilentCatchUp()
            }
        }
    }
    fun refresh() {
        settingsViewModel.dispatch(SharedSettingsIntent.RefreshComputers)
        if (usageKeys.isNotEmpty()) usageScope.launch { usageSession.pullToRefresh(usageKeys, onUsageResult) }
    }
    // The agents on each card: the members store's roster (as the Members page groups it), no new API.
    val membersServerId = currentServerId?.let(::ServerId)
    val membersEntry by
        remember(environment.serverMembersStore, membersServerId) {
            membersServerId?.let { environment.serverMembersStore.serverMembersEntryFlow(it) } ?: kotlinx.coroutines.flow.flowOf(null)
        }.collectAsState(membersServerId?.let { environment.serverMembersStore.currentServerMembersEntry(it) })
    val agentsByMachine = remember(membersEntry?.members) { raftComputerAgentsByMachine(membersEntry?.members.orEmpty()) }
    val agentStatusResolver =
        rememberRaftScopedAgentStatusResolver(environment.serverMembersStore, currentServerId)
    // The connected computer's runtime chips, and the cards' runtime lines, name the current
    // server's runtimes.
    val runtimeCatalog =
        rememberServerRuntimeCatalog(
            remember(bridge, environment.storeScope) {
                RaftSharedStoreRegistry.get(bridge).serverRuntimeCatalogRepository(environment.storeScope)
            },
            currentServerId,
        )
    // The toolbar (search, Status, Runtime, Group, Sort) and Cards / List: one store per shell
    // window for the app session; Group, Sort and View are kept on this device. Another server
    // starts with no search or filters: shown at once, committed to the store just after.
    val toolbarStore = remember(sharedStores, environment.storeScope) { sharedStores.computersRackToolbarStore(environment.storeScope) }
    val storedToolbar by toolbarStore.state.collectAsState()
    val toolbar = storedToolbar.onServer(currentServerId)
    // A computer attention entry (a Home machine notice's View, web `/computers?filter=attention`):
    // the list starts at Status: Needs attention, once, on the page's server.
    var attentionPending by remember { mutableStateOf(pager.pageData.params.optBoolean(SETTINGS_COMPUTERS_FILTER_ATTENTION)) }
    LaunchedEffect(toolbarStore, currentServerId) {
        toolbarStore.onServer(currentServerId)
        if (attentionPending && currentServerId != null) {
            attentionPending = false
            bridge.log("settings_computers_open_attention")
            toolbarStore.dispatch(RaftComputersRackToolbarIntent.SetStatus(RaftComputersRackStatusFilter.Attention))
        }
    }
    val rackView = toolbar.view
    // Wide (the shell's content area / the wide Settings pane): the web's desktop head, the title
    // and the counts beside it only (web ComputersRackOverview, slock #14149); Cards / List and Add
    // Computer are at the toolbar's end on every width. The phone keeps the counts on a first row.
    val wideHead = raftEffectivePaneContext().isEmbeddedInWidePane
    val computersTitle = stringResource(Res.string.settings_computers_title)
    SettingsDetailShell(
        title = computersTitle,
        subtitle = "",
        onBack = { pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage() },
        titleContent =
            if (wideHead && model is RaftComputersListModel.Content) {
                {
                    RaftComputersWideTitle(computersTitle, raftComputersCountsLine(raftComputersCounts(model.rows, agentsByMachine)))
                }
            } else {
                null
            },
    ) {
        // Mobile refreshes by pull only (no header refresh button): same store refresh as Retry.
        val pullMode = rememberRaftRealtimePagePullToRefreshMode(pageEnabled = model !is RaftComputersListModel.Loading)
        RaftStorePullToRefreshBox(
            refreshing = refreshing,
            onRefresh = ::refresh,
            enabled = pullMode.enabled,
            silent = pullMode.silent,
            onSilentRefresh = {
                currentServerId?.let(sharedStores::requestComputersSilentPull)
                if (usageKeys.isNotEmpty() && usageFreshnessGate.tryStartSilentPull(usageServerId)) {
                    launchUsageSilentCatchUp()
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
        // A usage line's card (web rack `UsageCardTrigger` → RuntimeUsageHoverCard): on a mouse's
        // hover and click; a finger's tap is the line's own (the page's usage sheet, below).
        // Skip instantiating hover-card controllers on touch devices so opening Settings › Computers
        // on phones does not allocate per-cell usage/auth controllers and realtime sinks on Frame 1.
        val supportsUsageHoverCard = RaftTheme.pointerInput == RaftPointerInput.Fine
        val latestComputers by rememberUpdatedState(
            (settingsState.computers as? ScreenLoadState.Content)?.data?.computers
        )
        val latestUsageAccess by rememberUpdatedState(usageAccess)
        val latestRuntimeCatalog by rememberUpdatedState(runtimeCatalog)
        val usageCard: RaftRackUsageCard? =
            remember(supportsUsageHoverCard, usageAccess.owner, usageServerId) {
                if (!supportsUsageHoverCard) {
                    null
                } else {
                    usageAccess.owner?.let { owner ->
                        usageServerId?.let { serverId ->
                            RaftRackUsageCard { machineId: String, column: RaftRackUsageColumn, label: String, onTap: () -> Unit, trigger: @Composable (onClick: (() -> Unit)?) -> Unit ->
                                val key = remember(owner, serverId, machineId, column.provider) {
                                    RuntimeAccountUsageKey(owner, serverId, machineId, column.provider)
                                }
                                val computer = latestComputers?.firstOrNull { it.id == machineId }
                                val runtimeVersion = computer?.runtimeVersions?.get(column.runtimeId)
                                val computerName = computer?.name
                                val runtimeReadiness = computer?.readiness?.runtimes?.get(column.runtimeId)
                                RaftRackUsagePreviewCard(
                                    label = label,
                                    key = key,
                                    access = latestUsageAccess,
                                    runtimeVersion = runtimeVersion,
                                    runtimeId = column.runtimeId,
                                    computerName = computerName,
                                    runtimeReadiness = runtimeReadiness,
                                    runtimeCatalog = latestRuntimeCatalog,
                                    onTap = onTap,
                                    trigger = trigger,
                                )
                            }
                        }
                    }
                }
            }
        RaftComputersTheme {
          CompositionLocalProvider(LocalRaftRackUsageCard provides usageCard, LocalRaftRackUsagePending provides usagePending) {
            RaftSettingsComputersContent(
                model = model,
                refreshErrorCode = refreshErrorCode,
                bottomContentPadding =
                    LocalRaftPhoneTabRootBottomInset.current ?: (raftBottomSafeAreaPadding() + RaftAppSpacing.Lg),
                onRetry = ::refresh,
                onAddComputer = { settingsViewModel.dispatch(SharedSettingsIntent.ShowAddComputerDialog) },
                onOpenComputer = { machineId ->
                    navigationScope.launch {
                        val identity = settingsComputerRouteIdentity(currentServerId, machineId)
                        if (identity == null) {
                            bridge.log("settings_computers_open_detail_skip reason=no_server")
                        } else {
                            pager.openSettingsComputerPage(environment.storeScope, identity)
                        }
                    }
                },
                rackView = rackView,
                summaryInHeader = wideHead,
                computerControl = settingsState.computerControl,
                onUpgradeComputer = { machineId, version -> actionConfirm = RaftComputerActionConfirm.Upgrade(machineId, version) },
                onCopyCommand = { command -> settingsViewModel.dispatch(SharedSettingsIntent.CopyComputerCommand(command)) },
                onCreateAgent = if (createAgentOwner != null) { machineId -> createAgentMachineId = machineId } else null,
                onRestartComputer = { machineId -> actionConfirm = RaftComputerActionConfirm.Restart(machineId) },
                onDeleteComputer = { machineId -> deleteComputerId = machineId },
                onOpenInstallGuide = { settingsViewModel.dispatch(SharedSettingsIntent.OpenComputerInstallGuide) },
                actionError =
                    settingsState.actionState?.takeIf {
                        it.action == COMPUTER_ACTION_DELETE && !it.inProgress && it.hasComputerActionError()
                    },
                toolbar = toolbar,
                onToolbarIntent = toolbarStore::dispatch,
                serverId = currentServerId,
                // Mine first: the signed-in person's own computers (attached or owned) lead.
                currentUserId = routeOwner?.accountId,
                members = membersEntry?.members.orEmpty(),
                agentsByMachine = agentsByMachine,
                agentStatusResolver = agentStatusResolver,
                usageLoads = usageLoads,
                runtimeCatalog = runtimeCatalog,
                onOpenUsage = { machineId, column, label ->
                    val owner = usageAccess.owner
                    if (owner != null && usageServerId != null) {
                        // Web rack: the sheet names `machine.runtimeVersions[cell.runtimeId]`.
                        val computer =
                            (settingsState.computers as? ScreenLoadState.Content)?.data?.computers
                                ?.firstOrNull { it.id == machineId }
                        val runtimeVersion = computer?.runtimeVersions?.get(column.runtimeId)
                        val computerName = computer?.name
                        val runtimeReadiness = computer?.readiness?.runtimes?.get(column.runtimeId)
                        openUsage =
                            RaftComputersOpenUsage(
                                RuntimeAccountUsageKey(owner, usageServerId, machineId, column.provider),
                                label,
                                runtimeVersion,
                                runtimeId = column.runtimeId,
                                computerName = computerName,
                                runtimeReadiness = runtimeReadiness,
                            )
                    }
                },
                onOpenAgent = { agent -> openAgentProfile(agent.id) },
            )
          }
        }
        }
    }
    openUsage?.let { usage ->
        RaftComputersTheme {
            ComputerRuntimeUsageSheetHost(
                runtimeLabel = usage.label,
                key = usage.key,
                access = usageAccess,
                runtimeVersion = usage.runtimeVersion,
                runtimeId = usage.runtimeId,
                computerName = usage.computerName,
                runtimeReadiness = usage.runtimeReadiness,
                runtimeCatalog = runtimeCatalog,
                onDismiss = {
                    openUsage = null
                    // The sheet may have refreshed it: show the store's value (no request) and
                    // drop any older queued batch entry for the same key.
                    usageScope.launch {
                        usageSession.cached(usage.key)?.let { load ->
                            usageBatch.pending.remove(usage.key)
                            usageReads = usageReads + (usage.key to load)
                        }
                    }
                },
            )
        }
    }
    settingsState.addComputerDialog?.let { dialog ->
        AddComputerDialog(state = dialog, onIntent = settingsViewModel::dispatch, runtimeCatalog = runtimeCatalog)
    }
    // Registering the computer, or approving a terminal's code from it, with two-step verification
    // on: "Verify it's you" over the sheet (for a code, the device login page's notice, web
    // `pages.deviceLogin.stepUpNotice`).
    val approvingCode = settingsState.addComputerDialog?.code?.submitting == AddComputerCodeSubmitting.Approve
    SettingsSecondFactorStepUpHost(
        settingsState.secondFactorStepUp,
        settingsViewModel::dispatch,
        description = if (approvingCode) stringResource(Res.string.settings_computers_code_step_up_notice) else null,
    )
    // A card's ⋯ → Delete computer (web RackRowMenu → DeleteComputerDialog): own computers route
    // through revoke-computer-key (`delete: true`) so other people's agents show the notify / force
    // unbind flow; someone else's computer or a raw daemon deletes directly when empty.
    val rackOthersAgentsRepository =
        remember(sharedStores, environment.storeScope) {
            NetworkComputerOthersAgentsRepository(sharedStores.networkClient(environment.storeScope))
        }
    deleteComputerId?.let { machineId ->
        val row = (model as? RaftComputersListModel.Content)?.rows?.firstOrNull { it.id == machineId }
        val computerSnapshot =
            (settingsState.computers as? ScreenLoadState.Content)?.data?.computers?.firstOrNull { it.id == machineId }
        if (row == null) {
            deleteComputerId = null
        } else {
            RaftComputersTheme {
                RaftComputerDeleteFlowDialog(
                    serverId = currentServerId?.let(::ServerId),
                    machineId = machineId,
                    computerName = computerSnapshot?.name ?: row.name,
                    isComputer = computerSnapshot?.isComputer ?: (row.kind == RaftComputerKind.Computer),
                    attachedByCurrentUser = computerSnapshot?.attachedByCurrentUser == true,
                    agents =
                        agentsByMachine[machineId].orEmpty().map { agent ->
                            RaftComputerDeleteAgentRef(
                                creatorUserId = agent.creatorUserId,
                                assistantOwnerUserId = agent.assistantOwnerUserId,
                            )
                        },
                    currentUserId = routeOwner?.accountId,
                    repository = rackOthersAgentsRepository,
                    onDeleted = {
                        deleteComputerId = null
                        bridge.log("settings_computers_card_delete")
                        settingsViewModel.dispatch(SharedSettingsIntent.ForgetDeletedComputer(machineId))
                    },
                    onDismiss = { deleteComputerId = null },
                )
            }
        }
    }
    // A card's Restart or Upgrade (web ComputersRack → ComputerActionConfirms): one confirmation first.
    // It closes when the Computer is gone or offline, so it can no longer take the action.
    actionConfirm?.let { confirm ->
        val row = (model as? RaftComputersListModel.Content)?.rows?.firstOrNull { it.id == confirm.machineId }
        if (row == null || !row.online) {
            actionConfirm = null
        } else {
            RaftComputersTheme {
                RaftComputerActionConfirmDialog(
                    confirm = confirm,
                    name = row.name,
                    agentCount = agentsByMachine[confirm.machineId]?.size ?: 0,
                    onConfirm = {
                        actionConfirm = null
                        settingsViewModel.dispatch(confirm.intent())
                    },
                    onDismiss = { actionConfirm = null },
                )
            }
        }
    }
    val createAgentFor = createAgentMachineId
    val canCreateAgentsByRole =
        when (model) {
            is RaftComputersListModel.Content -> model.canManageServer
            is RaftComputersListModel.Empty -> model.canManageServer
            else -> false
        }
    val canAddComputerForCreateAgent =
        when (model) {
            is RaftComputersListModel.Content -> model.canAddComputer
            is RaftComputersListModel.Empty -> model.canAddComputer
            else -> false
        }
    if (createAgentOwner != null && createAgentFor != null) {
        RaftComputerCreateAgentDialog(
            owner = createAgentOwner,
            machineId = createAgentFor,
            authority = remember(sharedStores, environment.storeScope) { sharedStores.authenticatedRouteAuthorityGateway(environment.storeScope) },
            computersStore = remember(sharedStores, environment.storeScope) { sharedStores.computersStore(environment.storeScope) },
            formStore = remember(sharedStores, environment.storeScope) { sharedStores.createAgentFormStore(environment.storeScope) },
            membersStore = environment.serverMembersStore,
            onDismiss = { createAgentMachineId = null },
            onCreated = { landing ->
                bridge.log("settings_computers_create_agent_done agentId=${landing.agent.id.value}")
                createAgentMachineId = null
                createdAgentReceipt.land(landing)
                // The new agent joins its computer's card: the roster and the machine rows.
                usageScope.launch { environment.serverMembersStore.refreshAgents(ServerId(createAgentOwner.serverId), "computer_card_create_agent") }
                settingsViewModel.dispatch(SharedSettingsIntent.RefreshComputers)
            },
            onAddComputer =
                if (canAddComputerForCreateAgent) {
                    {
                        createAgentMachineId = null
                        settingsViewModel.dispatch(SharedSettingsIntent.ShowAddComputerDialog)
                    }
                } else {
                    null
                },
            serverPlan = createAgentServerPlan,
            onUpgradeWithAgentName = { agentName ->
                pager.openRaftUpgradeDialog(
                    RaftUpgradeGate.SeatLimitAgentCreate,
                    environment.storeScope,
                    seatRequestPurpose =
                        agentName.trim().takeIf { it.isNotEmpty() }?.let { build.raft.app.data.SeatRequestPurpose.AgentCreate(it) },
                )
            },
            canCreateAgentsByRole = canCreateAgentsByRole,
        )
    }
}

@Composable
internal fun RaftSettingsComputersContent(
    model: RaftComputersListModel,
    refreshErrorCode: String? = null,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    onRetry: () -> Unit,
    onAddComputer: () -> Unit,
    onOpenComputer: (String) -> Unit,
    /** The members store's agents per computer ([raftComputerAgentsByMachine]); empty while it loads. */
    agentsByMachine: Map<String, List<RaftComputerCardAgent>> = emptyMap(),
    /** Live agent activity for the avatars' lights (the members store); empty in fixtures. */
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    onOpenAgent: (RaftComputerCardAgent) -> Unit = {},
    /** The runtime usage reads per computer and provider ([RaftComputersRackUsageSession]); empty until read. */
    usageLoads: Map<String, Map<RuntimeAccountUsageProvider, RuntimeAccountUsageLoad>> = emptyMap(),
    /** The server's runtimes: their order and names on the cards' runtime lines. */
    runtimeCatalog: ServerRuntimeCatalog = BundledRuntimeCatalog,
    /** A usage line was tapped: open that provider's usage sheet ([runtimeLabel] names it). */
    onOpenUsage: (machineId: String, column: RaftRackUsageColumn, runtimeLabel: String) -> Unit = { _, _, _ -> },
    /** Cards (each with its next step) or List rows; the toolbar's view switch picks it. */
    rackView: ComputersRackView = ComputersRackView.Default,
    /** The counts are in the page head beside the title (wide): no first row for them. */
    summaryInHeader: Boolean = false,
    /** Restart / upgrade progress (the settings store's `computerControl`), for the cards' next step. */
    computerControl: SettingsComputerControlState = SettingsComputerControlState(),
    onUpgradeComputer: (machineId: String, version: String) -> Unit = { _, _ -> },
    onCopyCommand: (String) -> Unit = {},
    /** A card's ⋯ → Create agent with that computer preselected; null (no signed-in owner) hides it. */
    onCreateAgent: ((machineId: String) -> Unit)? = null,
    /** A card's ⋯ → Restart. */
    onRestartComputer: (machineId: String) -> Unit = {},
    /** A card's ⋯ → Delete computer: the page opens its confirm. */
    onDeleteComputer: (machineId: String) -> Unit = {},
    /** The install guide link under a card's install command. */
    onOpenInstallGuide: () -> Unit = {},
    /** A card's Delete that failed (the settings store's action state), shown over the list with its trace ID. */
    actionError: SharedSettingsActionState? = null,
    /** The toolbar's search, filters, Group and Sort ([RaftComputersRackToolbarStore]); the list follows them. */
    toolbar: RaftComputersRackToolbarState = RaftComputersRackToolbarState(),
    onToolbarIntent: (RaftComputersRackToolbarIntent) -> Unit = {},
    /** The page's server: the folds hold on it only. */
    serverId: String? = null,
    /** The signed-in person: with no sort chosen (Mine first) their computers, attached or owned, lead. */
    currentUserId: String? = null,
    /** Server roster for `RaftComputerAudience` human names and avatars on member-owned Computers. */
    members: List<MemberProfile> = emptyList(),
    /** The loading skeleton pulses; screenshots draw its resting frame. */
    skeletonAnimated: Boolean = true,
) {
    // The upgrade's in-flight window (web `computerUpgradeInFlight`) reads the clock.
    val nowMillis = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: defaultNowMillis()
    val content = model as? RaftComputersListModel.Content
    val catalogOrder = remember(runtimeCatalog) { runtimeCatalog.runtimes.map { it.id } }
    val fleetColumns =
        remember(content?.computers, catalogOrder) {
            if (content != null) raftRackFleetRuntimeColumns(content.computers, catalogOrder) else RaftRackRuntimeColumns(emptyList(), emptyList())
        }
    val toolbarModel = remember(toolbar, fleetColumns) { raftComputersRackToolbarModel(toolbar, fleetColumns) }
    val canAddComputer =
        when (model) {
            is RaftComputersListModel.Content -> model.canAddComputer
            is RaftComputersListModel.Empty -> model.canAddComputer
            // The add permission comes with the list: not known while it loads or after a failed load.
            else -> false
        }
    // A list page always shows its head, its toolbar and its list (web 561b055ce6, 20eee4ecde):
    // loading, empty and after a failed load too, Add Computer at the toolbar's end. A permission
    // wall has no list to search or add to.
    val showToolbar = !(model is RaftComputersListModel.Failed && model.failure.noAccess)
    val attentionSummary =
        remember(content?.computers, nowMillis, summaryInHeader) {
            content?.computers?.let { computers ->
                raftComputersAttentionSummary(computers, nowMillis)?.let { summary ->
                    // The phone's counts row links "N need attention" itself: no second line saying it.
                    if (summaryInHeader) summary else raftComputersAttentionSummaryBesideCounts(summary)
                }
            }
        }
    val filterAttention = { onToolbarIntent(RaftComputersRackToolbarIntent.SetStatus(RaftComputersRackStatusFilter.Attention)) }
    Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        if (content != null && !summaryInHeader) {
            // The phone's counts on a row of their own (the wide head holds them beside the title).
            RaftComputersCountsRow(
                raftComputersCounts(content.rows, agentsByMachine),
                onFilterAttention = filterAttention,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .raftSafeAreaHorizontalPadding()
                        .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            )
        }
        if (showToolbar) {
            RaftComputersRackToolbar(
                state = toolbar,
                model = toolbarModel,
                onIntent = onToolbarIntent,
                view = rackView,
                onAddComputer = onAddComputer.takeIf { canAddComputer },
            )
        }
        if (attentionSummary != null) {
            RaftComputersAttentionSummary(
                summary = attentionSummary,
                runtimeCatalog = runtimeCatalog,
                nowMillis = nowMillis,
                onFilterAttention = filterAttention,
                onOpenComputer = onOpenComputer,
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (model) {
                RaftComputersListModel.Loading -> RaftComputersRackLoading(skeletonAnimated)
                is RaftComputersListModel.Failed ->
                    if (model.failure.noAccess) {
                        RaftComputersStateBlock(
                            title = stringResource(Res.string.settings_computers_no_access),
                            detail = stringResource(Res.string.settings_computers_no_access_detail),
                            iconName = RaftLucideIconName.Lock,
                        )
                    } else {
                        RaftComputersStateBlock(
                            title = stringResource(Res.string.settings_computers_error_load),
                            detail = raftComputerFailureMessage(model.failure),
                            // Web `machine.mobile.loadErrorTitle`: the page's own icon.
                            iconName = RaftLucideIconName.Monitor,
                            actionLabel = stringResource(Res.string.common_retry).takeIf { model.failure.retryable },
                            onAction = onRetry,
                        )
                    }
                is RaftComputersListModel.Empty ->
                    // Words and an icon, no button: Add Computer is at the toolbar's end (web 20eee4ecde).
                    RaftComputersStateBlock(
                        title = stringResource(Res.string.settings_computers_empty),
                        detail = stringResource(Res.string.settings_computers_empty_detail),
                        iconName = RaftLucideIconName.Monitor,
                    )
                is RaftComputersListModel.Content ->
                    RaftComputersRackBody(
                        model = model,
                        refreshErrorCode = refreshErrorCode,
                        onRetry = onRetry,
                        bottomContentPadding = bottomContentPadding,
                        fleetColumns = fleetColumns,
                        toolbarModel = toolbarModel,
                        onOpenComputer = onOpenComputer,
                        agentsByMachine = agentsByMachine,
                        agentStatusResolver = agentStatusResolver,
                        onOpenAgent = onOpenAgent,
                        usageLoads = usageLoads,
                        runtimeCatalog = runtimeCatalog,
                        onOpenUsage = onOpenUsage,
                        rackView = rackView,
                        computerControl = computerControl,
                        onUpgradeComputer = onUpgradeComputer,
                        onCopyCommand = onCopyCommand,
                        onCreateAgent = onCreateAgent,
                        onRestartComputer = onRestartComputer,
                        onDeleteComputer = onDeleteComputer,
                        onOpenInstallGuide = onOpenInstallGuide,
                        actionError = actionError,
                        toolbar = toolbar,
                        onToolbarIntent = onToolbarIntent,
                        serverId = serverId,
                        currentUserId = currentUserId,
                        members = members,
                        nowMillis = nowMillis,
                    )
            }
        }
    }
}

/**
 * The loaded page's list, under the toolbar ([RaftComputersRackToolbar]): the computers as the toolbar has them
 * ([raftComputersRackLayout]): filtered, sorted (Mine first by default: the viewer's own, then the rest), the online ones in
 * their groups under fold titles when grouped, the offline ones in one folded section at the end
 * (open when nothing else is online), or the no-match state with Clear all. Cards or List rows,
 * as the toolbar's view switch picks.
 *
 * Folds are this page's own (web `useState`): a group's fold holds on this server only; the
 * Offline section's holds on this server while its default (open when nothing is online) stays.
 */
@Composable
private fun RaftComputersRackBody(
    model: RaftComputersListModel.Content,
    refreshErrorCode: String?,
    onRetry: () -> Unit,
    bottomContentPadding: Dp,
    /** The fleet's runtime columns and the toolbar's model, as the toolbar above has them. */
    fleetColumns: RaftRackRuntimeColumns,
    toolbarModel: RaftComputersRackToolbarModel,
    onOpenComputer: (String) -> Unit,
    agentsByMachine: Map<String, List<RaftComputerCardAgent>>,
    agentStatusResolver: RaftAgentStatusResolver,
    onOpenAgent: (RaftComputerCardAgent) -> Unit,
    usageLoads: Map<String, Map<RuntimeAccountUsageProvider, RuntimeAccountUsageLoad>>,
    runtimeCatalog: ServerRuntimeCatalog,
    onOpenUsage: (machineId: String, column: RaftRackUsageColumn, runtimeLabel: String) -> Unit,
    rackView: ComputersRackView,
    computerControl: SettingsComputerControlState,
    onUpgradeComputer: (machineId: String, version: String) -> Unit,
    onCopyCommand: (String) -> Unit,
    onCreateAgent: ((machineId: String) -> Unit)?,
    onRestartComputer: (machineId: String) -> Unit,
    onDeleteComputer: (machineId: String) -> Unit,
    onOpenInstallGuide: () -> Unit,
    actionError: SharedSettingsActionState?,
    toolbar: RaftComputersRackToolbarState,
    onToolbarIntent: (RaftComputersRackToolbarIntent) -> Unit,
    serverId: String?,
    currentUserId: String?,
    members: List<MemberProfile>,
    nowMillis: Long,
) {
    val groupLabels =
        RaftRackGroupLabels(
            personal = stringResource(Res.string.settings_computers_rack_group_personal),
            other = stringResource(Res.string.settings_computers_rack_group_other),
            mine = stringResource(Res.string.settings_computers_rack_group_mine),
            shared = stringResource(Res.string.settings_computers_rack_group_shared),
            members = stringResource(Res.string.settings_computers_rack_group_members),
        )
    val layout =
        remember(model.computers, toolbarModel, toolbar.groupBy, usageLoads, groupLabels, currentUserId, model.canManageServer) {
            raftComputersRackLayout(
                computers = model.computers,
                model = toolbarModel,
                groupBy = toolbar.groupBy,
                usage = usageLoads,
                labels = groupLabels,
                userId = currentUserId,
                seesMembers = model.canManageServer,
            )
        }
    val rowsById = remember(model.rows) { model.rows.associateBy { it.id } }
    val computersById = remember(model.computers) { model.computers.associateBy { it.id } }
    // Web ComputersRackList: `offlineChoice` per server and default, `folded` per server.
    var offlineChoice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val offlineScope = "${serverId.orEmpty()}\u0000${if (layout.offlineOpenByDefault) "open" else "folded"}"
    val offlineOpen = offlineChoice?.takeIf { it.first == offlineScope }?.second ?: layout.offlineOpenByDefault
    var folded by remember { mutableStateOf<Pair<String?, Set<String>>>(serverId to emptySet()) }
    val collapsedGroups = if (folded.first == serverId) folded.second else emptySet()
    val grouped = layout.showsGroupHeadings(toolbar.groupBy)
    val offlineTitle = stringResource(Res.string.settings_computers_rack_filter_status_offline)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cardColumns = raftComputerCardColumns(maxWidth)
        // Web ComputersRack desktop: `p-5` around the grid; the phone's single column keeps 16dp.
        val cardEdge = if (cardColumns > 1) RaftComputerCardGridEdge else 16.dp
        val list = rackView == ComputersRackView.List
        // The list has no runtime header at any width (artin, dm #213): on a phone a header of six
        // cut names above the groups read as an empty section, and on a wide window it sat far
        // above the values with group titles and name lines between. Every block names its own
        // cells, as many a line as fit: one row on a wide window, wrapping on a phone.
        // The blocks pad the horizontal safe area (a landscape phone's cutout or side bar) inside
        // their 16dp edges, minus what an outer layout (the nav rail, a split pane) has already
        // consumed. A zero-height probe takes the same padding modifier to read the width the
        // blocks really get, so the cells count against what is left.
        val safeArea = LocalRaftSafeAreaInsets.current
        val density = LocalDensity.current
        var paddedWidthPx by remember { mutableStateOf<Int?>(null) }
        val paddedWidth = paddedWidthPx?.let { with(density) { it.toDp() } }
            ?: (maxWidth - safeArea.left.coerceAtLeast(0.dp) - safeArea.right.coerceAtLeast(0.dp))
        Box(Modifier.fillMaxWidth().height(0.dp).raftSafeAreaHorizontalPadding()) {
            Box(Modifier.fillMaxWidth().onSizeChanged { paddedWidthPx = it.width })
        }
        val cellsRoom = paddedWidth - RaftComputerBlockEdge * 2
        val labeledCellColumns = raftRackLabeledCellColumns(cellsRoom, LocalDensity.current.fontScale)
        Column(Modifier.fillMaxSize()) {
            // Web ComputersRack cards: one column on a phone, a grid of cards at least 250dp wide on
            // a wide window (`repeat(auto-fill,minmax(250px,1fr))`, gap 12).
            fun actionOf(row: RaftComputerRowModel): RaftComputerRackAction? {
                val computer = computersById[row.id] ?: return null
                val upgrade = raftComputerUpgradeModel(computer, computerControl, nowMillis)
                return raftComputerRackAction(computer = computer, upgrade = upgrade, restart = computerControl.restart, commandContext = model.commandContext)
            }

            fun installOf(row: RaftComputerRowModel): RaftComputerRackInstall? =
                computersById[row.id]?.let {
                    val platform = raftComputerCommandPlatform(it.platform)
                    RaftComputerRackInstall(raftComputerCommands(model.commandContext, platform), platform, onOpenInstallGuide)
                }

            @Composable
            fun block(row: RaftComputerRowModel) {
                RaftComputerRackBlock(
                    row = row,
                    agents = agentsByMachine[row.id].orEmpty(),
                    agentStatusResolver = agentStatusResolver,
                    onClick = { onOpenComputer(row.id) },
                    onOpenAgent = onOpenAgent,
                    fleetColumns = fleetColumns,
                    usageLoads = usageLoads[row.id].orEmpty(),
                    runtimeCatalog = runtimeCatalog,
                    onOpenUsage = { column, label -> onOpenUsage(row.id, column, label) },
                    action = actionOf(row),
                    onUpgrade = { version -> onUpgradeComputer(row.id, version) },
                    onCopyCommand = onCopyCommand,
                    nowMillis = nowMillis,
                    install = installOf(row),
                    labeledCellColumns = labeledCellColumns,
                    members = members,
                    currentUserId = currentUserId,
                )
            }

            @Composable
            fun card(row: RaftComputerRowModel, modifier: Modifier) {
                val computer = computersById[row.id]
                val upgrade = computer?.let { raftComputerUpgradeModel(it, computerControl, nowMillis) }
                val action = actionOf(row)
                val menu =
                    if (computer != null && upgrade != null) {
                        raftComputerCardMenu(computer = computer, upgrade = upgrade, restart = computerControl.restart, createAgentAvailable = onCreateAgent != null)
                    } else {
                        null
                    }
                RaftComputerRackCard(
                    row = row,
                    agents = agentsByMachine[row.id].orEmpty(),
                    agentStatusResolver = agentStatusResolver,
                    onClick = { onOpenComputer(row.id) },
                    onOpenAgent = onOpenAgent,
                    usageLoads = usageLoads[row.id].orEmpty(),
                    runtimeCatalog = runtimeCatalog,
                    onOpenUsage = { column, label -> onOpenUsage(row.id, column, label) },
                    action = action,
                    onUpgrade = { version -> onUpgradeComputer(row.id, version) },
                    onCopyCommand = onCopyCommand,
                    menu = menu,
                    onCreateAgent = { onCreateAgent?.invoke(row.id) },
                    onRestart = { onRestartComputer(row.id) },
                    sortKey = toolbarModel.sort?.key,
                    nowMillis = nowMillis,
                    onDelete = { onDeleteComputer(row.id) },
                    install = installOf(row),
                    members = members,
                    currentUserId = currentUserId,
                    modifier = modifier,
                )
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                refreshErrorCode?.let { code -> item(key = "refresh-error") { RaftComputersRefreshErrorBanner(code, onRetry) } }
                // Web: the cards sit in the page's padding; the list runs edge to edge under the toolbar.
                if (!list) item(key = "top-gap") { Spacer(Modifier.height(if (cardColumns > 1) RaftComputerCardGridEdge else 16.dp)) }
                actionError?.let { failed -> item(key = "action-error") { RaftComputerActionErrorBanner(failed) } }
                if (layout.empty) {
                    // Web ComputersRackList `data-empty="filters"`: nothing matches; Clear all.
                    // Only Needs attention, and nothing needs it (web MobileComputersPanel `attentionOnly`).
                    val attentionOnly = toolbarModel.filters == RaftComputersRackFilters(status = RaftComputersRackStatusFilter.Attention)
                    item(key = "no-match") {
                        RaftEmptyState(
                            title =
                                stringResource(
                                    if (attentionOnly) Res.string.settings_computers_rack_no_attention_title else Res.string.settings_computers_rack_no_match_title
                                ),
                            description =
                                if (attentionOnly) stringResource(Res.string.settings_computers_rack_no_attention_description) else null,
                            modifier = Modifier.raftSafeAreaHorizontalPadding(),
                            icon = { RaftComputersIcon(RaftLucideIconName.SearchX, size = 36.dp) },
                            actions = {
                                RaftButton(
                                    text = stringResource(Res.string.settings_computers_rack_filter_clear_all),
                                    onClick = { onToolbarIntent(RaftComputersRackToolbarIntent.ClearFilters) },
                                    modifier = Modifier.testTag(RaftComputersRackTags.EmptyClear),
                                )
                            },
                        )
                    }
                } else {
                    // Every card block after the first sits 12dp under the one before (the grid's gap);
                    // the list's blocks and titles meet at their seams.
                    var blocks = 0
                    fun gap(): Dp = if (blocks++ > 0 && !list) RaftComputerCardGridGap else 0.dp
                    // The list's first title right under the toolbar sits 8dp down, as far as under
                    // it: no empty band between the summary and the first group.
                    var firstListTitle = true
                    fun computers(section: String, computers: List<SettingsComputerSnapshot>) {
                        val rows = computers.mapNotNull { rowsById[it.id] }
                        if (rows.isEmpty()) return
                        firstListTitle = false
                        if (list) {
                            // Web MobileComputersPanel's phone list: flat blocks between seams, the whole block opens the computer.
                            rows.forEach { row -> item(key = "computer-$section-${row.id}") { block(row) } }
                            gap()
                        } else {
                            rows.chunked(cardColumns).forEach { rowCards ->
                                val top = gap()
                                item(key = "computers-$section-${rowCards.first().id}") {
                                    // Web: a CSS grid row (`grid-auto-rows: auto`, stretched items) is as
                                    // tall as its tallest card, and each card fills it (`Card h-full`).
                                    // One lazy item per row, so only the rows on screen are measured: the
                                    // row asks its cards how tall they are at their width (an intrinsic
                                    // pass, no second composition), then lays every card out that tall.
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .raftSafeAreaHorizontalPadding()
                                            .padding(horizontal = cardEdge)
                                            .padding(top = top)
                                            .then(if (rowCards.size > 1) Modifier.height(IntrinsicSize.Max) else Modifier),
                                        horizontalArrangement = Arrangement.spacedBy(RaftComputerCardGridGap),
                                    ) {
                                        rowCards.forEach { row -> card(row, Modifier.weight(1f).fillMaxHeight()) }
                                        // A short last row keeps the grid's card width.
                                        repeat(cardColumns - rowCards.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                    }
                    fun foldTitle(key: String, testTag: String, title: String, count: Int, collapsed: Boolean, onToggle: () -> Unit) {
                        val top = gap()
                        val listTitleTop = if (firstListTitle && refreshErrorCode == null && actionError == null) 8.dp else 16.dp
                        firstListTitle = false
                        item(key = "title-$key") {
                            if (list) {
                                // Web RackGroupTitle in the list: a row of its own on the canvas, a hairline under it.
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(RaftTheme.colors.layerCanvas)
                                        .raftRackBottomLine(RaftTheme.colors.lineHairline)
                                        .raftSafeAreaHorizontalPadding()
                                        .padding(start = RaftComputerBlockEdge, end = RaftComputerBlockEdge, top = listTitleTop, bottom = 8.dp)
                                        .testTag("$testTag-row")
                                ) {
                                    RaftRackFoldTitle(title = title, count = count, collapsed = collapsed, onToggle = onToggle, modifier = Modifier.testTag(testTag))
                                }
                            } else {
                                RaftRackFoldTitle(
                                    title = title,
                                    count = count,
                                    collapsed = collapsed,
                                    onToggle = onToggle,
                                    modifier = Modifier.raftSafeAreaHorizontalPadding().padding(horizontal = cardEdge).padding(top = top).testTag(testTag),
                                )
                            }
                        }
                    }
                    layout.groups.forEach { group ->
                        if (grouped && group.computers.isNotEmpty()) {
                            val collapsed = group.key in collapsedGroups
                            foldTitle(group.key, "${RaftComputersRackTags.GroupTitle}-${group.key}", group.title, group.computers.size, collapsed) {
                                val keys = if (folded.first == serverId) folded.second else emptySet()
                                folded = serverId to (if (group.key in keys) keys - group.key else keys + group.key)
                            }
                            if (!collapsed) computers(group.key, group.computers)
                        } else {
                            computers(group.key, group.computers)
                        }
                    }
                    if (layout.offline.isNotEmpty()) {
                        foldTitle("offline", RaftComputersRackTags.OfflineTitle, offlineTitle, layout.offline.size, !offlineOpen) {
                            offlineChoice = offlineScope to !offlineOpen
                        }
                        if (offlineOpen) computers("offline", layout.offline)
                    }
                }
                item(key = "bottom") { Spacer(Modifier.height(bottomContentPadding)) }
            }
        }
    }
}

/**
 * Web MobileComputersPanel while the machines load (no saved list to show first), under the
 * toolbar (a list page always shows its head and toolbar, slock #14159): four card-shaped
 * placeholders (`ComputersSkeleton`: a 35dp block and two lines, 2/5 and 3/5 wide, in a card at
 * least 64dp tall, 10dp apart). No counts until the list is read (#14158).
 */
@Composable
private fun RaftComputersRackLoading(animated: Boolean) {
    Column(Modifier.fillMaxSize()) {
        val loading = stringResource(Res.string.settings_computers_loading)
        Column(
            Modifier
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .padding(16.dp)
                .semantics { contentDescription = loading }
                .testTag(RaftComputersRackTags.LoadingSkeleton),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            repeat(4) {
                RaftCard(variant = RaftCardVariant.Inset, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftSkeleton(Modifier.size(35.dp), animated = animated)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            RaftSkeleton(Modifier.fillMaxWidth(0.4f), variant = RaftSkeletonVariant.Line, animated = animated)
                            RaftSkeleton(Modifier.fillMaxWidth(0.6f), variant = RaftSkeletonVariant.Line, animated = animated)
                        }
                    }
                }
            }
        }
    }
}

/** Web ComputersRack desktop grid: cards at least 250 wide, 12 apart, 20 from the edges. */
internal val RaftComputerCardMinWidth = 250.dp
internal val RaftComputerCardGridGap = 12.dp
internal val RaftComputerCardGridEdge = 20.dp

/** How many card columns fit [width] (CSS `repeat(auto-fill, minmax(250px, 1fr))` in a `p-5` box); at least one. */
internal fun raftComputerCardColumns(width: Dp): Int {
    val inner = width - RaftComputerCardGridEdge * 2
    return ((inner + RaftComputerCardGridGap) / (RaftComputerCardMinWidth + RaftComputerCardGridGap)).toInt().coerceAtLeast(1)
}

/** The wide head's title: "Computers" with the counts beside it (web `ComputersRackHeader`). */
@Composable
internal fun RowScope.RaftComputersWideTitle(title: String, counts: String) {
    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        RaftText(
            title,
            style = RaftType.Headline,
            color = RaftTheme.colors.foreground,
            maxLines = 1,
        )
        RaftText(
            counts,
            modifier = Modifier.weight(1f, fill = false).testTag(COMPUTERS_RACK_COUNTS_TAG),
            style = RaftTheme.typography.monoMeta,
            color = RaftTheme.colors.foregroundHint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The page header's counts line: "4 computers · 3 online · 12 agents" (plus "· 2 need attention"
 * when the server sent `attention`, web `ComputersRackCounts`). On its own phone row it may take
 * two lines: each count stays whole (no-break spaces inside it and before its "·"), so a line
 * only breaks after a "·", and no count is cut off.
 */
@Composable
internal fun raftComputersCountsLine(counts: RaftComputersCounts): String =
    (raftComputersCountsParts(counts) + listOfNotNull(raftComputersAttentionCount(counts)))
        .joinToString("\u00A0· ") { it.replace(' ', '\u00A0') }

/** The counts line's first parts: computers, online, agents. */
@Composable
private fun raftComputersCountsParts(counts: RaftComputersCounts): List<String> =
    listOf(
        if (counts.computers == 1) {
            stringResource(Res.string.settings_computers_rack_computer_count_one, counts.computers)
        } else {
            stringResource(Res.string.settings_computers_rack_computer_count_other, counts.computers)
        },
        stringResource(Res.string.settings_computers_rack_online_count, counts.online),
        if (counts.agents == 1) {
            stringResource(Res.string.settings_computers_rack_agent_count_one, counts.agents)
        } else {
            stringResource(Res.string.settings_computers_rack_agent_count_other, counts.agents)
        },
    )

/** "2 need attention" when the server sent `attention` and any computer needs it; else null. */
@Composable
private fun raftComputersAttentionCount(counts: RaftComputersCounts): String? =
    if (counts.attentionSummarized && counts.attention > 0) {
        if (counts.attention == 1) {
            stringResource(Res.string.settings_computers_readiness_attention_count_one, counts.attention)
        } else {
            stringResource(Res.string.settings_computers_readiness_attention_count_other, counts.attention)
        }
    } else {
        null
    }

/**
 * The phone's counts row (the wide head has [raftComputersCountsLine] beside its title): the counts
 * as [raftComputersCountsLine] words them, but "N need attention" is the strong link that shows
 * them (the Needs attention filter). It stands for the summary's "N computers need attention" line,
 * which the phone does not repeat under the toolbar ([raftComputersAttentionSummaryBesideCounts]).
 * Wraps only after a "·", each count whole.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RaftComputersCountsRow(counts: RaftComputersCounts, onFilterAttention: () -> Unit, modifier: Modifier = Modifier) {
    val parts = raftComputersCountsParts(counts).map { it.replace(' ', '\u00A0') }
    val attention = raftComputersAttentionCount(counts)?.replace(' ', '\u00A0')
    val style = RaftTheme.typography.monoMeta
    val hint = RaftTheme.colors.foregroundHint
    FlowRow(modifier.testTag(COMPUTERS_RACK_COUNTS_TAG), itemVerticalAlignment = Alignment.CenterVertically) {
        parts.forEachIndexed { index, part ->
            val last = index == parts.lastIndex && attention == null
            RaftText(if (last) part else "$part\u00A0·\u00A0", style = style, color = hint, maxLines = 1)
        }
        if (attention != null) {
            RaftTextLink(
                text = attention,
                onClick = onFilterAttention,
                onClickLabel = stringResource(Res.string.settings_computers_readiness_attention_count_action),
                modifier = Modifier.testTag(COMPUTERS_RACK_COUNTS_ATTENTION_TAG),
                variant = RaftTextLinkVariant.Strong,
                style = style,
                maxLines = 1,
            )
        }
    }
}

/**
 * One computer as a web ComputersRack card (`view === "cards"`): the device icon with its light,
 * the name and the Low disk badge; the facts line under the name; then its agents on exactly one
 * line. The whole card opens the computer; each avatar opens its agent. An offline computer's card
 * sits on `fill-subtle` with its agents dimmed. Stretched to its grid row ([modifier] with a height),
 * it keeps its content at the top and its next step at the bottom.
 */
@Composable
private fun RaftComputerRackCard(
    row: RaftComputerRowModel,
    agents: List<RaftComputerCardAgent>,
    agentStatusResolver: RaftAgentStatusResolver,
    onClick: () -> Unit,
    onOpenAgent: (RaftComputerCardAgent) -> Unit,
    modifier: Modifier = Modifier,
    usageLoads: Map<RuntimeAccountUsageProvider, RuntimeAccountUsageLoad> = emptyMap(),
    runtimeCatalog: ServerRuntimeCatalog = BundledRuntimeCatalog,
    onOpenUsage: (RaftRackUsageColumn, String) -> Unit = { _, _ -> },
    action: RaftComputerRackAction? = null,
    onUpgrade: (String) -> Unit = {},
    onCopyCommand: (String) -> Unit = {},
    menu: RaftComputerCardMenu? = null,
    onCreateAgent: () -> Unit = {},
    onRestart: () -> Unit = {},
    /** What the list is sorted by: that metric's line leads the meters, bold (web `sortKey`); null: no sort (Mine first). */
    sortKey: ComputersRackSortKey? = null,
    nowMillis: Long = 0L,
    onDelete: () -> Unit = {},
    install: RaftComputerRackInstall? = null,
    members: List<MemberProfile> = emptyList(),
    currentUserId: String? = null,
) {
    RaftCard(modifier = modifier.testTag("rack-row-${row.id}"), onClick = onClick, inactive = !row.present) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RaftComputerDeviceIcon(row, runtimeCatalog, nowMillis)
            Spacer(Modifier.size(RaftComputerCardTitleGap))
            // The name and its badges stay together; the ⋯ (when offered) sits at the card's end.
            Row(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    row.name,
                    modifier = Modifier.weight(1f, fill = false),
                    style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.Bold),
                    color = RaftTheme.colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                RaftComputerAudience(
                    computerId = row.id,
                    isMemberOwnComputer = row.isMemberOwnComputer,
                    allowedUserIds = row.allowedUserIds,
                    creator = row.creator,
                    creatorUserId = row.creatorUserId,
                    members = members,
                    viewerUserId = currentUserId,
                )
                if (row.diskLow) {
                    RaftComputerDiskLowBadge(row.disk)
                }
            }
            if (menu != null) {
                Spacer(Modifier.size(8.dp))
                RaftComputerCardMenuButton(menu, onCreateAgent = onCreateAgent, onRestart = onRestart, onDelete = onDelete)
            }
        }
        RaftComputerCardFactsLine(
            row.cardFacts(),
            Modifier.padding(start = RaftComputerCardIconSize + RaftComputerCardTitleGap, top = 2.dp),
        )
        // slock #17228 (web ComputerRackRow cards): description sits under the facts from the card's left edge; no line without one.
        row.description?.let { description ->
            RaftComputerRackDescriptionLine(
                computerId = row.id,
                description = description,
                tooltipOnOverflow = true,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        // Computer owner v1 (web ComputerOwnerLabel): "Owner: <name>", "Public (no owner)", or "No owner".
        RaftComputerOwnerLine(
            owner = row.owner,
            modifier = Modifier.padding(start = RaftComputerCardIconSize + RaftComputerCardTitleGap, top = 2.dp),
            hasAllowedUsersList = row.hasAllowedUsersList,
        )
        Spacer(Modifier.height(12.dp))
        RaftComputerAgentStripRow(agents, dimmed = !row.present, agentStatusResolver = agentStatusResolver, onOpenAgent = onOpenAgent)
        // Online only: an offline computer's meters would be old (web `liveDiskStatus`), and it
        // reads no usage.
        if (row.online) {
            val columns = remember(row.runtimes, runtimeCatalog) { raftRackRuntimeColumns(row.runtimes, runtimeCatalog.runtimes.map { it.id }) }
            Spacer(Modifier.height(12.dp))
            RaftComputerRackMeters(row, columns, usageLoads, runtimeCatalog, onOpenUsage, sortKey, nowMillis)
            if (columns.other.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                RaftComputerRackOtherRuntimes(columns.other, runtimeCatalog)
            }
        }
        // The card's one next step ends its content (web: a card-level action, not a footer note),
        // at the bottom of a card stretched to its row (web `mt-auto` in `CardContent flex-1`).
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.weight(1f))
            RaftComputerRackActionRow(action, onUpgrade, onCopyCommand, install = install)
        }
    }
}

/**
 * Single-line Computer description on the Computers page (`slock #17228` web `ComputerRackRow`
 * `RACK_DESCRIPTION_TYPE`: `text-footnote font-normal text-foreground`, truncated to one line).
 * Cards show a plain [RaftTooltip] only when truncated; phone blocks render plain text without one.
 */
@Composable
private fun RaftComputerRackDescriptionLine(
    computerId: String,
    description: String,
    tooltipOnOverflow: Boolean,
    modifier: Modifier = Modifier,
) {
    var truncated by remember(description) { mutableStateOf(false) }
    val textNode: @Composable (Modifier) -> Unit = { textModifier ->
        RaftText(
            text = description,
            modifier = textModifier.fillMaxWidth().testTag("rack-row-description-$computerId"),
            style = RaftTheme.typography.footnote,
            color = RaftTheme.colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            onTextLayout =
                if (tooltipOnOverflow) {
                    { layoutResult -> truncated = layoutResult.hasVisualOverflow }
                } else {
                    null
                },
        )
    }
    if (tooltipOnOverflow && truncated) {
        RaftTooltip(text = description, modifier = modifier) { textNode(Modifier) }
    } else {
        textNode(modifier)
    }
}

/**
 * Web `RackRowMenu` (menu order v4, botiverse/slock #16225 / `563672da5`): Create agent first (the
 * app's create entry wording and Bot icon), a divider when followed by management actions, then
 * Restart and Delete computer together.
 */
@Composable
private fun RaftComputerCardMenuButton(menu: RaftComputerCardMenu, onCreateAgent: () -> Unit, onRestart: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(Res.string.common_more_actions)
    Box {
        RaftIconButton(
            onClick = { open = true },
            tooltip = label,
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Sm,
        ) {
            RaftComputersIcon(RaftLucideIconName.EllipsisVertical)
        }
        RaftDropdownMenu(expanded = open, onDismissRequest = { open = false }, alignEnd = true) {
            menu.entries().forEach { entry ->
                if (entry.dividerBefore) {
                    RaftMenuSeparator()
                }
                when (entry.action) {
                    RaftComputerCardMenuAction.CreateAgent ->
                        RaftMenuItem(
                            text = stringResource(Res.string.agent_create_action_create),
                            leadingIcon = { MembersMenuIcon(RaftLucideIconName.Bot) },
                            onClick = {
                                open = false
                                onCreateAgent()
                            },
                        )
                    RaftComputerCardMenuAction.Restart ->
                        RaftMenuItem(
                            text = stringResource(Res.string.settings_computers_restart),
                            leadingIcon = { MembersMenuIcon(RaftLucideIconName.RotateCcw) },
                            onClick = {
                                open = false
                                onRestart()
                            },
                        )
                    RaftComputerCardMenuAction.Delete ->
                        RaftMenuItem(
                            text = stringResource(Res.string.settings_computers_delete_menu),
                            leadingIcon = { MembersMenuIcon(RaftLucideIconName.Trash2) },
                            modifier = Modifier.testTag(RaftComputersRackTags.MenuDelete),
                            onClick = {
                                open = false
                                onDelete()
                            },
                        )
                }
            }
        }
    }
}

/** What a card's manual upgrade and hints show: the install command for this computer's platform. */
internal class RaftComputerRackInstall(
    val commands: RaftComputerCommandSet?,
    val platform: RaftComputerCommandPlatform,
    val onOpenInstallGuide: () -> Unit,
)

/**
 * Web `RackRowAction` on a card: online, the step sits at the end ("Upgrade to v1.0.53" as an
 * outline button with its circled arrow, and a ⚠ beside it when upgrading from the web may fail
 * or failed; "Upgrade to v1.0.53" with the terminal mark when it is upgraded on the machine
 * itself; "Upgrading…" disabled with its spinner; the restart's progress line; or Raft Desktop's
 * note); offline, the restart command with its copy button across the card. The ⚠ and the manual
 * upgrade open a sheet with what to do and the install command (web: a popover).
 */
@Composable
private fun RaftComputerRackActionRow(
    action: RaftComputerRackAction,
    onUpgrade: (String) -> Unit,
    onCopyCommand: (String) -> Unit,
    /** A card ends its step at its end; a phone list block starts it at the start. */
    alignEnd: Boolean = true,
    install: RaftComputerRackInstall? = null,
) {
    val arrangement = if (alignEnd) Arrangement.End else Arrangement.Start
    var sheet by remember(action) { mutableStateOf<RaftComputerRackSheet?>(null) }
    when (action) {
        is RaftComputerRackAction.OfflineRestart -> RaftComputerCommandLine(action.command, onCopyCommand)
        is RaftComputerRackAction.Upgrade ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, if (alignEnd) Alignment.End else Alignment.Start), verticalAlignment = Alignment.CenterVertically) {
                action.hint?.let { hint ->
                    val label =
                        stringResource(
                            if (hint is RaftComputerRackHint.UpgradeFailed) Res.string.settings_computers_upgrade_failure_hint_label else Res.string.settings_computers_installer_repair_hint_label
                        )
                    RaftIconButton(
                        onClick = { sheet = RaftComputerRackSheet.Hint(hint) },
                        tooltip = label,
                        variant = RaftButtonVariant.Ghost,
                        modifier = Modifier.testTag(RaftComputersRackTags.UpgradeHint),
                    ) {
                        CompositionLocalProvider(LocalRaftContentColor provides RaftTheme.colors.warningStrong) {
                            RaftComputersIcon(RaftLucideIconName.TriangleAlert)
                        }
                    }
                }
                RaftButton(
                    text = stringResource(Res.string.settings_computers_upgrade_to_version, action.version),
                    onClick = { onUpgrade(action.version) },
                    leadingIcon = { RaftComputersIcon(RaftLucideIconName.CircleArrowUp) },
                )
            }
        is RaftComputerRackAction.ManualUpgrade ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = arrangement) {
                // ▲ is the one-click upgrade that runs now; this one opens the command to run on that
                // machine, so it carries the terminal mark (web).
                RaftButton(
                    text = stringResource(Res.string.settings_computers_upgrade_to_version, action.version),
                    onClick = { sheet = RaftComputerRackSheet.Manual(action.version, action.systemService) },
                    leadingIcon = { RaftComputersIcon(RaftLucideIconName.Terminal) },
                    modifier = Modifier.testTag(RaftComputersRackTags.ManualUpgrade),
                )
            }
        RaftComputerRackAction.ManagedByDesktop ->
            RaftText(
                stringResource(Res.string.settings_computers_upgrade_status_managed_by_desktop),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundMuted,
            )
        is RaftComputerRackAction.Upgrading ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = arrangement) {
                // Web: the disabled button keeps its label beside the spinner; while the Computer
                // waits for this server's agents first, it says how many (slock #13506).
                RaftButton(
                    text =
                        when {
                            action.waitingAgents == 1 -> stringResource(Res.string.settings_computers_upgrading_draining_one, action.waitingAgents)
                            action.waitingAgents > 1 -> stringResource(Res.string.settings_computers_upgrading_draining_other, action.waitingAgents)
                            else -> stringResource(Res.string.settings_computers_upgrading)
                        },
                    onClick = {},
                    enabled = false,
                    leadingIcon = { RaftSpinner(size = RaftSpinnerSize.Sm) },
                )
            }
        is RaftComputerRackAction.Restarting ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = arrangement) {
                RaftComputerRestartProgressLine(action.progress)
            }
    }
    sheet?.let { open ->
        RaftComputerRackInstallSheet(open, install, onCopyCommand, onDismiss = { sheet = null })
    }
}

/** What the card's sheet explains: the manual upgrade, or the hint beside Upgrade. */
private sealed interface RaftComputerRackSheet {
    data class Manual(val version: String, val systemService: Boolean = false) : RaftComputerRackSheet

    data class Hint(val hint: RaftComputerRackHint) : RaftComputerRackSheet
}

/**
 * Web `RackRowAction`'s popovers as a sheet: the sentence (the manual upgrade's, the installer
 * repair's, or the failed upgrade's steps naming its systemd unit), then the install command for
 * this computer's platform and the install guide.
 */
@Composable
private fun RaftComputerRackInstallSheet(
    sheet: RaftComputerRackSheet,
    install: RaftComputerRackInstall?,
    onCopyCommand: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val title: String
    val sentence: String
    when (sheet) {
        is RaftComputerRackSheet.Manual -> {
            title = stringResource(Res.string.settings_computers_upgrade_to_version, sheet.version)
            sentence =
                stringResource(
                    if (sheet.systemService) Res.string.settings_computers_upgrade_status_system_service
                    else Res.string.settings_computers_upgrade_status_manual,
                    sheet.version,
                )
        }
        is RaftComputerRackSheet.Hint ->
            when (val hint = sheet.hint) {
                is RaftComputerRackHint.Repair -> {
                    title = stringResource(Res.string.settings_computers_installer_repair_hint_label)
                    sentence = stringResource(Res.string.settings_computers_upgrade_status_installer_repair_hint, hint.version)
                }
                is RaftComputerRackHint.UpgradeFailed -> {
                    title = stringResource(Res.string.settings_computers_upgrade_failure_hint_label)
                    sentence = raftComputerUpgradeFailureHintText(hint.hint)
                }
            }
    }
    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        closeLabel = stringResource(Res.string.common_close),
        modifier = Modifier.testTag(RaftComputersRackTags.InstallSheet),
    ) {
        RaftText(sentence, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
        RaftComputerManualInstallCommands(
            commands = install?.commands,
            platform = install?.platform ?: RaftComputerCommandPlatform.MacLinux,
            onCopy = onCopyCommand,
            onOpenInstallGuide = { install?.onOpenInstallGuide?.invoke() },
        )
    }
}

/**
 * Web `ComputerUpgradeFailureHintText`: stop the systemd unit, run the install command once, start
 * it again, naming the unit and its commands when the failure did (commands are the same in
 * every language).
 */
@Composable
internal fun raftComputerUpgradeFailureHintText(hint: SettingsComputerUpgradeFailureHintSnapshot): String {
    val killMode = hint.reason == "unsafe_kill_mode"
    val unit = hint.unit
    if (unit == null || (killMode && hint.killMode == null)) {
        return stringResource(
            if (killMode) Res.string.settings_computers_upgrade_failure_hint_unsafe_kill_mode_generic else Res.string.settings_computers_upgrade_failure_hint_installation_held_generic
        )
    }
    val systemctl =
        when (hint.scope) {
            "user" -> "systemctl --user"
            "system" -> "systemctl"
            else -> "systemctl [--user]"
        }
    val stop = "$systemctl stop $unit"
    val start = "$systemctl start $unit"
    return if (killMode) {
        stringResource(Res.string.settings_computers_upgrade_failure_hint_unsafe_kill_mode, unit, hint.killMode.orEmpty(), stop, start)
    } else {
        stringResource(Res.string.settings_computers_upgrade_failure_hint_installation_held, unit, stop, start)
    }
}

/** Web phone list block: `px-4 py-3`. */
private val RaftComputerBlockEdge = 16.dp

/** Web `phoneRuntimeGrid`'s 96dp usage cell, 8dp apart: a named cell's least width and its gap. */
private val RaftRackNamedCellMin = 96.dp
private val RaftRackPhoneCellGap = 8.dp

/**
 * How many named cells fit a line of [available] width, each at least web's 96dp cell, 8dp apart;
 * at least one. The cell's names and values are text, so a larger [fontScale] (system font size)
 * widens the cell with them: at 1.3 a phone gets two cells a line, not three cut to "Antigra…".
 */
internal fun raftRackLabeledCellColumns(available: Dp, fontScale: Float = 1f): Int {
    val cell = RaftRackNamedCellMin * fontScale.coerceAtLeast(1f)
    return ((available + RaftRackPhoneCellGap) / (cell + RaftRackPhoneCellGap)).toInt().coerceAtLeast(1)
}

/** A 1dp line along the bottom edge (web `border-b`). */
private fun Modifier.raftRackBottomLine(color: Color): Modifier =
    drawBehind {
        val stroke = 1.dp.toPx()
        drawRect(color, topLeft = Offset(0f, size.height - stroke), size = Size(size.width, stroke))
    }

/**
 * Web `ComputerRackRow` as a phone list block (`variant="phone" view="list"`): flat and full
 * width between seam lines (offline on `fill-subtle`). The device icon with its light, the name,
 * the agent count and Low disk, with the version (or Offline) at the right; the owner line; the
 * agents on one scrolling line; online, its runtime cells, each named (its "x% used" over its
 * meter, or "—", and Other's marks; [RaftComputerRackLabeledCells]); offline, "Last seen …"; then
 * the one next step. No Disk / Memory and no ⋯: the Computer page, one tap away, has both.
 */
@Composable
private fun RaftComputerRackBlock(
    row: RaftComputerRowModel,
    agents: List<RaftComputerCardAgent>,
    agentStatusResolver: RaftAgentStatusResolver,
    onClick: () -> Unit,
    onOpenAgent: (RaftComputerCardAgent) -> Unit,
    fleetColumns: RaftRackRuntimeColumns,
    usageLoads: Map<RuntimeAccountUsageProvider, RuntimeAccountUsageLoad>,
    runtimeCatalog: ServerRuntimeCatalog,
    onOpenUsage: (RaftRackUsageColumn, String) -> Unit,
    action: RaftComputerRackAction?,
    onUpgrade: (String) -> Unit,
    onCopyCommand: (String) -> Unit,
    nowMillis: Long,
    install: RaftComputerRackInstall? = null,
    /** The block's own runtimes, each named ([RaftComputerRackLabeledCells]), this many a line. */
    labeledCellColumns: Int,
    members: List<MemberProfile> = emptyList(),
    currentUserId: String? = null,
) {
    val colors = RaftTheme.colors
    val surface = if (row.present) colors.layerCard else colors.fillSubtle.compositeOver(colors.layerCard)
    val hint = colors.foregroundHint
    CompositionLocalProvider(LocalRaftSurfaceColor provides surface) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(surface)
                .raftClickable(onClick = onClick, onClickLabel = row.name)
                .raftRackBottomLine(colors.lineSeam)
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = RaftComputerBlockEdge, vertical = 12.dp)
                .testTag("rack-row-${row.id}"),
        ) {
            // The icon, name and count come first; a version that doesn't fit beside them (a staging
            // build's) goes whole onto the next line, under the name.
            RaftComputerWrapRow(
                gap = 8.dp,
                wrapIndent = RaftComputerCardIconSize + 8.dp,
                modifier = Modifier.fillMaxWidth(),
                lead = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RaftComputerDeviceIcon(row, runtimeCatalog, nowMillis)
                        RaftText(
                            row.name,
                            modifier = Modifier.weight(1f, fill = false),
                            style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.Bold),
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // The phone list has no header total: each block keeps its count.
                        RaftText(agents.size.toString(), style = RaftTheme.typography.monoMeta, color = hint, maxLines = 1)
                        // After the count, so the faces' "+2" and the agents' number don't read as one.
                        RaftComputerAudience(
                            computerId = row.id,
                            isMemberOwnComputer = row.isMemberOwnComputer,
                            allowedUserIds = row.allowedUserIds,
                            creator = row.creator,
                            creatorUserId = row.creatorUserId,
                            members = members,
                            viewerUserId = currentUserId,
                        )
                        if (row.diskLow) RaftComputerDiskLowBadge(row.disk)
                    }
                },
                trail = {
                    // The version (with what it may upgrade to), or Offline: the OS is on the Computer page.
                    RaftComputerCardFactsLine(
                        when (val facts = row.cardFacts()) {
                            is RaftComputerCardFacts.Online -> facts.copy(osName = null)
                            is RaftComputerCardFacts.Offline -> facts.copy(lastSeenAt = null)
                        },
                        Modifier.testTag("rack-row-version-${row.id}"),
                    )
                },
            )
            // slock #17228 (web ComputerRackRow phone block): plain single-line description under name/version, no tooltip.
            row.description?.let { description ->
                RaftComputerRackDescriptionLine(
                    computerId = row.id,
                    description = description,
                    tooltipOnOverflow = false,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            RaftComputerOwnerLine(
                owner = row.owner,
                modifier = Modifier.padding(top = 4.dp),
                hasAllowedUsersList = row.hasAllowedUsersList,
            )
            if (agents.isNotEmpty()) {
                RaftComputerAgentStripRow(
                    agents,
                    dimmed = !row.present,
                    agentStatusResolver = agentStatusResolver,
                    onOpenAgent = onOpenAgent,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (row.online && (fleetColumns.usage.isNotEmpty() || fleetColumns.other.isNotEmpty())) {
                RaftComputerRackLabeledCells(row, labeledCellColumns, usageLoads, runtimeCatalog, onOpenUsage, nowMillis, Modifier.padding(top = 8.dp))
            }
            if (!row.present) {
                row.lastSeenAt?.let { lastSeen ->
                    RaftText(
                        stringResource(Res.string.settings_computers_rack_last_seen, raftRelativeTimestampLabel(lastSeen)),
                        modifier = Modifier.padding(top = 8.dp),
                        style = RaftTheme.typography.monoMeta,
                        color = hint,
                    )
                }
            }
            if (action != null) {
                Box(Modifier.padding(top = 8.dp)) { RaftComputerRackActionRow(action, onUpgrade, onCopyCommand, alignEnd = false, install = install) }
            }
        }
    }
}

/**
 * A list block's runtime cells (the list has no runtime header): only this computer's runtimes,
 * in the fleet's order, each cell named by its runtime's mark and short name over the usual value
 * and meter, [columns] cells a line (each as wide as the rest: one row on a wide window); Other's
 * marks last, under "Other". A computer without a runtime has no blank cell for it.
 */
@Composable
private fun RaftComputerRackLabeledCells(
    row: RaftComputerRowModel,
    columns: Int,
    usageLoads: Map<RuntimeAccountUsageProvider, RuntimeAccountUsageLoad>,
    runtimeCatalog: ServerRuntimeCatalog,
    onOpenUsage: (RaftRackUsageColumn, String) -> Unit,
    nowMillis: Long,
    modifier: Modifier = Modifier,
) {
    val own = remember(row.runtimes, runtimeCatalog) { raftRackRuntimeColumns(row.runtimes, runtimeCatalog.runtimes.map { it.id }) }
    val cells: List<@Composable () -> Unit> =
        own.usage.filter { !usageLoads[it.provider].unsupportedRead }.map { column ->
            @Composable {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftRackCellLabel(
                        name = raftRackRuntimeShortName(column.runtimeId, runtimeCatalog),
                        runtimeId = column.runtimeId,
                        icon = runtimeCatalog.entry(column.runtimeId)?.icon,
                    )
                    val line = raftRackUsageLine(raftRackUsageCell(column, usageLoads[column.provider]), runtimeCatalog, row.canViewRuntimeUsage, onOpenUsage, row.id, nowMillis, raftRackLoginStep(row.runtimes, row.loginSteps, column.provider))
                    val card = line.usageCard
                    if (card != null) card { click -> RaftRackUsageCellContent(line, click = click) } else RaftRackUsageCellContent(line, click = line.onClick)
                }
            }
        } +
            listOfNotNull(
                own.other.takeIf { it.isNotEmpty() }?.let { others ->
                    @Composable {
                        val names = others.map { runtimeCatalog.entry(it)?.displayName ?: raftAgentRuntimeDisplayName(it) }.joinToString(", ")
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            RaftRackCellLabel(stringResource(Res.string.settings_computers_rack_col_other), runtimeId = null)
                            Row(
                                Modifier.height(18.dp).clipToBounds().semantics { contentDescription = names },
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                others.forEach {
                                    RaftRuntimeMark(
                                        runtimeId = it,
                                        color = RaftTheme.colors.foregroundHint,
                                        icon = runtimeCatalog.entry(it)?.icon,
                                    )
                                }
                            }
                        }
                    }
                },
            )
    if (cells.isEmpty()) return
    Column(modifier.fillMaxWidth().testTag("rack-metrics-${row.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cells.chunked(columns.coerceAtLeast(1)).forEach { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(RaftRackPhoneCellGap)) {
                line.forEach { cell -> Box(Modifier.weight(1f).testTag(RaftComputersRackTags.Cell)) { cell() } }
                repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A labeled cell's name: the runtime's mark (none for Other) and its short name, as the runtime cells' own line has them. */
@Composable
private fun RaftRackCellLabel(
    name: String,
    runtimeId: String?,
    icon: build.raft.app.model.BrandIcon? = null,
) {
    val muted = RaftTheme.colors.foregroundMuted
    // The cell under it already names its runtime to a screen reader; the label is for the eye only.
    Row(
        Modifier.testTag(RaftComputersRackTags.CellLabel).clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (runtimeId != null) RaftRuntimeMark(runtimeId, color = muted, icon = icon)
        RaftText(
            name,
            style = RaftTheme.typography.monoMeta,
            color = if (runtimeId != null) muted else RaftTheme.colors.foregroundHint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Web `RackUsageCell`'s face: the value (and the attention pixel) over the meter, or "—". */
@Composable
private fun RaftRackUsageCellContent(line: RaftRackLine, click: (() -> Unit)?) {
    line.pending?.let { pending ->
        // Web `PendingUsageCell`: the value's line over its track, twice when it last had a model line.
        Column(
            Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = line.semantics },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            RaftRackPendingText(56.dp, pending.animated)
            RaftRackPendingBar(pending.animated)
            if (pending.twoLines) {
                Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftRackPendingText(64.dp, pending.animated)
                    RaftRackPendingBar(pending.animated)
                }
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (line.dimmed) Modifier.alpha(0.6f) else Modifier)
            .then(if (click != null) Modifier.raftClickable(onClick = click, onClickLabel = line.semantics, tier = RaftHoverTier.Subtle) else Modifier)
            .clearAndSetSemantics { contentDescription = line.semantics },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftText(
                line.value,
                modifier = Modifier.weight(1f, fill = false),
                style = RaftTheme.typography.monoMeta,
                color = if (line.warn) RaftTheme.colors.warningStrong else if (line.bar != null) RaftTheme.colors.foregroundMuted else RaftTheme.colors.foregroundHint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (line.attention) RaftStatusDot(variant = RaftStatusVariant.Warning, size = RaftStatusSize.Sm)
        }
        line.bar?.invoke()
        line.model?.let { model ->
            // Web `ModelUsageLine`: "Fable · 40%" over a thin bar, the same Meter as the first line.
            Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val ink = if (model.warn) RaftTheme.colors.warningStrong else RaftTheme.colors.foregroundMuted
                    RaftText(
                        model.name,
                        modifier = Modifier.weight(1f, fill = false),
                        style = RaftTheme.typography.monoMeta,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RaftText(" · ${model.value}", style = RaftTheme.typography.monoMeta, color = ink, maxLines = 1, softWrap = false)
                }
                model.bar()
            }
        }
    }
}

/** Web rack card line's name column (`grid-cols-[76px_…]`). */
private val RaftRackLineLabelWidth = 76.dp
/** The widest a card's name column grows to fit a long runtime name ("Antigravity", #proj-mobile:#706). */
private val RaftRackLineLabelMaxWidth = 112.dp
private val RaftRackLineGap = 8.dp
/** 12dp runtime mark + 6dp spacing before the label text (web `pl-[18px]`). */
private val RaftRackLineMarkIndent = 18.dp

/**
 * One line of a card's meters: its name (with the runtime's mark for a usage line), its bar
 * (null: none), its value. [emphasized]: the line the cards are sorted by (web
 * `RackCardLine emphasized`), first and bold in ink.
 */
private class RaftRackLine(
    val label: String,
    val runtimeMark: String? = null,
    val bar: (@Composable () -> Unit)?,
    val value: String,
    val warn: Boolean,
    val attention: Boolean = false,
    val dimmed: Boolean = false,
    val semantics: String,
    val onClick: (() -> Unit)? = null,
    /**
     * A usage line wears its usage card: it is drawn as the card's trigger, with the card's click
     * (a mouse's pins the card, a finger's is [onClick]).
     */
    val usageCard: (@Composable (trigger: @Composable (onClick: (() -> Unit)?) -> Unit) -> Unit)? = null,
    val emphasized: Boolean = false,
    /** A usage line's model line (web `ModelUsageLine` / `ModelCardLine`, slock #14605); null: one line. */
    val model: RaftRackModelLineUi? = null,
    /** A usage line being read: placeholders instead of its bar and value (web `PendingUsageCell`); null when answered. */
    val pending: RaftRackLinePending? = null,
    /** A disk or memory line's "free of total", in a tooltip on a long press or hover (web `RackResource`'s `Tooltip`). */
    val tooltip: String? = null,
    /** Web `RackResource` `layout="page"`: draws the resource line with [inlineDetail] under the bar instead of a tooltip. */
    val pageLayout: Boolean = false,
    /** Free/total detail shown directly under the bar on the detail page in body ink. */
    val inlineDetail: String? = null,
    val testTag: String? = null,
    val detailTestTag: String? = null,
) {
    fun emphasize(): RaftRackLine =
        RaftRackLine(
            label = label,
            runtimeMark = runtimeMark,
            bar = bar,
            value = value,
            warn = warn,
            attention = attention,
            dimmed = dimmed,
            semantics = semantics,
            onClick = onClick,
            usageCard = usageCard,
            emphasized = true,
            model = model,
            pending = pending,
            tooltip = tooltip,
            pageLayout = pageLayout,
            inlineDetail = inlineDetail,
            testTag = testTag,
            detailTestTag = detailTestTag,
        )
}

/** A pending usage line's shape: two lines when it last had a model line; whether its placeholders pulse. */
private class RaftRackLinePending(val twoLines: Boolean, val animated: Boolean)

/** Web `SkeletonTextBar` on a mono-meta line: a bar [width] wide in a line as tall as the value's text. */
@Composable
private fun RaftRackPendingText(width: Dp, animated: Boolean, modifier: Modifier = Modifier, alignEnd: Boolean = false) {
    Box(modifier, contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart) {
        RaftText("\u00A0", style = RaftTheme.typography.monoMeta, maxLines = 1)
        RaftSkeleton(Modifier.width(width).height(9.dp), variant = RaftSkeletonVariant.Line, animated = animated)
    }
}

/** A pending value's track, as tall as the loaded Meter's (`RaftMeterSize.Sm`). */
@Composable
private fun RaftRackPendingBar(animated: Boolean) {
    RaftSkeleton(Modifier.fillMaxWidth().height(RaftMeterSize.Sm.track), animated = animated)
}

/** A model line as drawn: the model's name, its value ("40%", "6d", "Used up"), whether it warns, and its bar. */
private class RaftRackModelLineUi(
    val name: String,
    val value: String,
    val warn: Boolean,
    val bar: @Composable () -> Unit,
)

/** Web `RackCardLine`'s value: warning first, then ink and bold on the sorted line, else hint. */
@Composable
private fun RaftRackLine.valueStyle(): TextStyle =
    RaftTheme.typography.monoMeta.let { if (emphasized) it.copy(fontWeight = FontWeight.Bold) else it }

/**
 * Web rack card meters (`rack-card-meters`): Disk and Memory ("62% used" over a Progress bar,
 * "—" when not reported), then a separator and a line per usage provider. The lines share one
 * grid as on web: a 76dp name column, the bar, and a value column as wide as the widest value.
 *
 * The line the list is sorted by leads, bold (web `leadUsage` / `leadResource`): under
 * "{runtime} remaining" that runtime's line first with a separator under it (when this computer
 * has the runtime), under Memory used Memory before Disk, under Disk used Disk in bold.
 */
@Composable
private fun RaftComputerRackMeters(
    row: RaftComputerRowModel,
    columns: RaftRackRuntimeColumns,
    usageLoads: Map<RuntimeAccountUsageProvider, RuntimeAccountUsageLoad>,
    runtimeCatalog: ServerRuntimeCatalog,
    onOpenUsage: (RaftRackUsageColumn, String) -> Unit,
    sortKey: ComputersRackSortKey?,
    nowMillis: Long,
) {
    val diskLabel = stringResource(Res.string.agent_migration_target_disk)
    val memoryLabel = stringResource(Res.string.agent_migration_target_memory)
    val disk = raftRackResourceLine(diskLabel, row.disk, RaftComputerResourceKind.Disk).let { if (sortKey == ComputersRackSortKey.Disk) it.emphasize() else it }
    val memory = raftRackResourceLine(memoryLabel, row.memory, RaftComputerResourceKind.Memory).let { if (sortKey == ComputersRackSortKey.Memory) it.emphasize() else it }
    val leadProvider = (sortKey as? ComputersRackSortKey.Remaining)?.provider
    val usage =
        columns.usage.filter { !usageLoads[it.provider].unsupportedRead }.map { column ->
            val line = raftRackUsageLine(raftRackUsageCell(column, usageLoads[column.provider]), runtimeCatalog, row.canViewRuntimeUsage, onOpenUsage, row.id, nowMillis, raftRackLoginStep(row.runtimes, row.loginSteps, column.provider))
            if (column.provider == leadProvider) line.emphasize() else line
        }
    val lead = usage.firstOrNull { it.emphasized }
    val rest = usage.filter { !it.emphasized }
    val resources = if (sortKey == ComputersRackSortKey.Memory) listOf(memory, disk) else listOf(disk, memory)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val baseValueStyle = RaftTheme.typography.monoMeta
    val lines = resources + usage
    val measureInputs =
        lines.map { line ->
            RaftRackValueMeasureKey(
                value = line.value,
                modelValue = line.model?.value,
                emphasized = line.emphasized,
                attention = line.attention,
            )
        }
    val valueWidth =
        remember(measureInputs, baseValueStyle, density, measurer) {
            val boldValueStyle = baseValueStyle.copy(fontWeight = FontWeight.Bold)
            with(density) {
                measureInputs.maxOf { entry ->
                    val style = if (entry.emphasized) boldValueStyle else baseValueStyle
                    val text = measurer.measure(entry.value, style = style, maxLines = 1, softWrap = false).size.width.toDp()
                    val own = text + if (entry.attention) RaftStatusSize.Sm.edge + 4.dp else 0.dp
                    val model = entry.modelValue?.let { measurer.measure(it, style = style, maxLines = 1, softWrap = false).size.width.toDp() } ?: 0.dp
                    maxOf(own, model)
                } + 1.dp
            }
        }
    // The name column starts at web's 76dp and widens (up to RaftRackLineLabelMaxWidth) so a long
    // runtime name, with its mark, shows whole instead of "Antigra…" (#proj-mobile:#706).
    val footnoteStyle = RaftTheme.typography.footnote
    val labelInputs = lines.map { Triple(it.label, it.emphasized, it.runtimeMark != null) }
    val labelWidth =
        remember(labelInputs, footnoteStyle, density, measurer) {
            val boldStyle = footnoteStyle.copy(fontWeight = FontWeight.Bold)
            with(density) {
                val widest =
                    labelInputs.maxOf { (label, emphasized, marked) ->
                        val text = measurer.measure(label, style = if (emphasized) boldStyle else footnoteStyle, maxLines = 1, softWrap = false).size.width.toDp()
                        text + (if (marked) RaftRackLineMarkIndent else 0.dp) + 1.dp
                    }
                widest.coerceIn(RaftRackLineLabelWidth, RaftRackLineLabelMaxWidth)
            }
        }
    Column(Modifier.testTag("${RaftComputersRackTags.CardMeters}-${row.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (lead != null) {
            RaftRackLineRow(lead, valueWidth, labelWidth = labelWidth)
            RaftSeparator()
        }
        resources.forEach { RaftRackLineRow(it, valueWidth, labelWidth = labelWidth) }
        if (rest.isNotEmpty()) {
            RaftSeparator()
            rest.forEach { RaftRackLineRow(it, valueWidth, labelWidth = labelWidth) }
        }
    }
}

@Composable
private fun RaftRackLineRow(
    line: RaftRackLine,
    valueWidth: Dp,
    labelWidth: Dp = RaftRackLineLabelWidth,
) {
    val card = line.usageCard
    val tooltip = line.tooltip
    if (card != null) {
        card { click -> RaftRackLineRowContent(line, valueWidth, labelWidth = labelWidth, click = click) }
    } else if (tooltip != null) {
        RaftTooltip(tooltip) { RaftRackLineRowContent(line, valueWidth, labelWidth = labelWidth, click = line.onClick) }
    } else {
        RaftRackLineRowContent(line, valueWidth, labelWidth = labelWidth, click = line.onClick)
    }
}

@Composable
private fun RaftRackLineRowContent(
    line: RaftRackLine,
    valueWidth: Dp,
    labelWidth: Dp = RaftRackLineLabelWidth,
    click: (() -> Unit)?,
) {
    line.pending?.let { pending ->
        RaftRackPendingLineRow(line, pending, valueWidth, labelWidth)
        return
    }
    if (line.pageLayout) {
        // Web `RackResource` `layout="page"`: card line plus free/total under column 2 in body ink (data, not helper text).
        val rowModifier =
            Modifier
                .fillMaxWidth()
                .then(if (line.testTag != null) Modifier.testTag(line.testTag) else Modifier)
        Column(rowModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RaftRackLineRowFace(line, valueWidth, labelWidth, Modifier)
            line.inlineDetail?.let { detail ->
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(labelWidth + RaftRackLineGap))
                    RaftText(
                        detail,
                        modifier =
                            Modifier
                                .weight(1f)
                                .then(if (line.detailTestTag != null) Modifier.testTag(line.detailTestTag) else Modifier),
                        style = RaftTheme.typography.caption,
                        color = RaftTheme.colors.foreground,
                    )
                }
            }
        }
        return
    }
    val model = line.model
    if (model == null) {
        RaftRackLineRowFace(line, valueWidth, labelWidth, Modifier.raftRackLineTarget(line, click))
        return
    }
    // Web `ModelCardLine`: the model's name (under the provider's), its bar and its value, a second row of the line.
    Column(Modifier.raftRackLineTarget(line, click), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftRackLineRowFace(line, valueWidth, labelWidth, Modifier)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(labelWidth).padding(start = RaftRackLineMarkIndent)) {
                RaftText(
                    model.name,
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(RaftRackLineGap))
            Box(Modifier.weight(1f)) { model.bar() }
            Spacer(Modifier.width(RaftRackLineGap))
            Box(Modifier.width(valueWidth), contentAlignment = Alignment.CenterEnd) {
                RaftText(
                    model.value,
                    style = RaftTheme.typography.monoMeta,
                    color = if (model.warn) RaftTheme.colors.warningStrong else RaftTheme.colors.foregroundHint,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Web `PendingUsageCardLine` (slock #14650, #14662): the line's name, then a bar and a value
 * placeholder in the grid's columns; a second row (name, bar, value) when it last had a model line.
 */
@Composable
private fun RaftRackPendingLineRow(
    line: RaftRackLine,
    pending: RaftRackLinePending,
    valueWidth: Dp,
    labelWidth: Dp = RaftRackLineLabelWidth,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (line.testTag != null) Modifier.testTag(line.testTag) else Modifier)
            .clearAndSetSemantics { contentDescription = line.semantics },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(labelWidth)) { RaftRackLineLabel(line) }
            Spacer(Modifier.width(RaftRackLineGap))
            Box(Modifier.weight(1f)) { RaftRackPendingBar(pending.animated) }
            Spacer(Modifier.width(RaftRackLineGap))
            RaftRackPendingText(48.dp, pending.animated, Modifier.width(valueWidth), alignEnd = true)
        }
        if (pending.twoLines) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(labelWidth).padding(start = RaftRackLineMarkIndent)) {
                    RaftSkeleton(Modifier.width(40.dp).height(9.dp), variant = RaftSkeletonVariant.Line, animated = pending.animated)
                }
                Spacer(Modifier.width(RaftRackLineGap))
                Box(Modifier.weight(1f)) { RaftRackPendingBar(pending.animated) }
                Spacer(Modifier.width(RaftRackLineGap))
                RaftRackPendingText(32.dp, pending.animated, Modifier.width(valueWidth), alignEnd = true)
            }
        }
    }
}

private fun Modifier.raftRackLineTarget(line: RaftRackLine, click: (() -> Unit)?): Modifier =
    fillMaxWidth()
        .then(if (line.testTag != null) Modifier.testTag(line.testTag) else Modifier)
        .then(if (line.dimmed) Modifier.alpha(0.6f) else Modifier)
        .then(if (click != null) Modifier.raftClickable(onClick = click, onClickLabel = line.semantics, tier = RaftHoverTier.Subtle) else Modifier)
        .clearAndSetSemantics { contentDescription = line.semantics }

@Composable
private fun RaftRackLineRowFace(
    line: RaftRackLine,
    valueWidth: Dp,
    labelWidth: Dp = RaftRackLineLabelWidth,
    modifier: Modifier,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(labelWidth)) { RaftRackLineLabel(line) }
        Spacer(Modifier.width(RaftRackLineGap))
        Box(Modifier.weight(1f)) { line.bar?.invoke() }
        Spacer(Modifier.width(RaftRackLineGap))
        Row(Modifier.width(valueWidth), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            if (line.attention) RaftStatusDot(variant = RaftStatusVariant.Warning, size = RaftStatusSize.Sm)
            RaftText(
                line.value,
                style = line.valueStyle(),
                color =
                    when {
                        line.warn -> RaftTheme.colors.warningStrong
                        line.emphasized -> RaftTheme.colors.foreground
                        else -> RaftTheme.colors.foregroundHint
                    },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** Web `LINE_LABEL_CLASS` (footnote, muted; bold in ink on the sorted line), after the runtime's mark. */
@Composable
private fun RaftRackLineLabel(line: RaftRackLine) {
    val ink = if (line.emphasized) RaftTheme.colors.foreground else RaftTheme.colors.foregroundMuted
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        line.runtimeMark?.let { RaftRuntimeMark(it, color = ink) }
        RaftText(
            line.label,
            style = RaftTheme.typography.footnote.let { if (line.emphasized) it.copy(fontWeight = FontWeight.Bold) else it },
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Web `RackResource` as a card line (or Computer detail page line when [pageLayout] is true): a
 * Progress (orange when it warns), or "—" when not reported. Its free of total (a disk in decimal
 * units, memory in binary ones; botiverse/slock #14306) is a long-press/hover tooltip on cards and
 * written directly under the bar in body ink on the detail page (botiverse/slock #17335).
 */
@Composable
private fun raftRackResourceLine(
    label: String,
    meter: RaftComputerResourceMeter?,
    kind: RaftComputerResourceKind,
    pageLayout: Boolean = false,
    testTag: String? = null,
    detailTestTag: String? = null,
): RaftRackLine {
    if (meter == null) {
        return RaftRackLine(
            label = label,
            bar = null,
            value = "—",
            warn = false,
            semantics = "$label —",
            pageLayout = pageLayout,
            testTag = testTag,
        )
    }
    val value = stringResource(Res.string.settings_computers_rack_percent_used, "${meter.percentUsed}%")
    val (free, total) = meter.freeAndTotal(kind)
    val detail = stringResource(Res.string.settings_computers_rack_resource_detail, free, total)
    return RaftRackLine(
        label = label,
        // A raft-ui Meter, as the runtime usage beside it (slock #19212): how much of a capacity is
        // used (meter.md names a disk), never a task's progress. The disk warns from the shared
        // low-disk rule ([RaftComputerResourceMeter.warn]: its warning share from 0); memory warns
        // only once it is all used, a Meter's full state.
        bar = {
            RaftMeter(
                used = meter.percentUsed.toFloat(),
                valueText = value,
                modifier = if (pageLayout && meter.warn && testTag != null) Modifier.testTag("$testTag-bar-warning") else Modifier,
                size = RaftMeterSize.Sm,
                warnAt = if (meter.warn) 0f else 1f,
                showValue = false,
            )
        },
        value = value,
        warn = meter.warn,
        semantics = "$label $value, $detail",
        tooltip = if (pageLayout) null else detail,
        pageLayout = pageLayout,
        inlineDetail = if (pageLayout) detail else null,
        testTag = testTag,
        detailTestTag = if (pageLayout) detailTestTag else null,
    )
}

/**
 * Web `machine.diskLow.chip` with its `title` (`machine.diskLow.chipTitle`, what is free of the
 * whole in decimal units, #14306): the title opens on a long press or a hover.
 */
@Composable
private fun RaftComputerDiskLowBadge(disk: RaftComputerResourceMeter?) {
    val label = stringResource(Res.string.settings_computers_disk_low)
    val badge: @Composable () -> Unit = {
        RaftBadge(label, appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Warning)
    }
    if (disk == null) {
        badge()
        return
    }
    val (free, total) = disk.freeAndTotal(RaftComputerResourceKind.Disk)
    val detail = stringResource(Res.string.settings_computers_disk_low_detail, free, total)
    RaftTooltip(detail, modifier = Modifier.clearAndSetSemantics { contentDescription = "$label, $detail" }) { badge() }
}

/**
 * Web `RackUsageCardLine`: the runtime's mark and short name, then a Meter and "x% used" (warning
 * from 80%); used up, when it is back ("Back in 3h", slock #14058) or "Used up" when that isn't
 * known; or "—"; the attention pixel when an account needs it; a stale read dimmed. A tap opens
 * the provider's usage sheet when the viewer may see the usage.
 */
@Composable
private fun raftRackUsageLine(
    cell: RaftRackUsageCell,
    runtimeCatalog: ServerRuntimeCatalog,
    canView: Boolean,
    onOpenUsage: (RaftRackUsageColumn, String) -> Unit,
    machineId: String,
    nowMillis: Long,
    step: ComputerLoginStepAction? = null,
): RaftRackLine {
    val runtimeId = cell.column.runtimeId
    val name = runtimeCatalog.entry(runtimeId)?.displayName ?: raftAgentRuntimeDisplayName(runtimeId)
    val label = raftRackRuntimeShortName(runtimeId, runtimeCatalog)
    val onClick = if (canView) ({ onOpenUsage(cell.column, name) }) else null
    val cardHost = LocalRaftRackUsageCard.current
    val pending = LocalRaftRackUsagePending.current
    val usageCard: (@Composable (@Composable (onClick: (() -> Unit)?) -> Unit) -> Unit)? =
        if (onClick != null && cardHost != null) {
            { trigger -> cardHost.card(machineId, cell.column, name, onClick, trigger) }
        } else {
            null
        }
    if (step != null) {
        // Web `StepText` (slock #14602): the login's step instead of the bar, in warning-strong; no attention pixel.
        val stepText =
            stringResource(
                when (step) {
                    ComputerLoginStepAction.VerifyAccount -> Res.string.settings_computers_rack_step_verify_account
                    ComputerLoginStepAction.SignIn -> Res.string.settings_computers_rack_step_sign_in
                },
            )
        val spoken =
            stringResource(
                when (step) {
                    ComputerLoginStepAction.VerifyAccount -> Res.string.settings_computers_readiness_do_verify_account
                    ComputerLoginStepAction.SignIn -> Res.string.settings_computers_readiness_do_sign_in
                },
            )
        return RaftRackLine(
            label = label,
            runtimeMark = runtimeId,
            bar = null,
            value = stepText,
            warn = true,
            semantics = stringResource(Res.string.settings_computers_rack_usage_meter, name, spoken),
            onClick = onClick,
            usageCard = usageCard,
        )
    }
    return when (cell) {
        is RaftRackUsageCell.Unavailable ->
            if (pending?.isPending(machineId, cell.column.provider) == true) {
                // Web `PendingUsageCell` / `PendingUsageCardLine` (slock #14650): bars in the value's
                // shape, two lines when the last answer had a model line; a screen reader hears it is loading.
                RaftRackLine(
                    label = label,
                    runtimeMark = runtimeId,
                    bar = null,
                    value = "",
                    warn = false,
                    semantics = stringResource(Res.string.settings_computers_rack_usage_meter, name, stringResource(Res.string.common_loading)),
                    pending = RaftRackLinePending(twoLines = pending.twoLines(machineId, cell.column.provider), animated = pending.animated),
                )
            } else {
                RaftRackLine(
                    label = label,
                    runtimeMark = runtimeId,
                    bar = null,
                    value = "—",
                    warn = false,
                    attention = cell.attention,
                    semantics = stringResource(Res.string.settings_computers_rack_usage_unavailable, name),
                    onClick = onClick,
                    usageCard = usageCard,
                )
            }
        is RaftRackUsageCell.Value -> {
            val words = raftRackUsageWords(cell, nowMillis)
            val value = words.value
            val model = cell.model?.let { raftRackModelLineUi(it, nowMillis) }
            RaftRackLine(
                label = label,
                runtimeMark = runtimeId,
                bar = {
                    RaftMeter(
                        used = if (cell.usedUp) 100f else cell.used.toFloat(),
                        valueText = value,
                        size = RaftMeterSize.Sm,
                        warnAt = RAFT_RACK_USAGE_WARN_PERCENT / 100f,
                        showValue = false,
                    )
                },
                value = value,
                warn = cell.warn,
                attention = cell.attention,
                dimmed = cell.stale,
                semantics =
                    stringResource(
                        if (cell.stale) Res.string.settings_computers_rack_usage_meter_stale else Res.string.settings_computers_rack_usage_meter,
                        name,
                        listOfNotNull(words.spoken, model?.spoken).joinToString(" · "),
                    ),
                onClick = onClick,
                usageCard = usageCard,
                model = model?.ui,
            )
        }
    }
}

/** A runtime's short name on a card line or a list cell's name ("Claude", "Codex"): the first word of its name. */
internal fun raftRackRuntimeShortName(runtimeId: String, runtimeCatalog: ServerRuntimeCatalog): String {
    val name = runtimeCatalog.entry(runtimeId)?.displayName ?: raftAgentRuntimeDisplayName(runtimeId)
    return name.substringBefore(' ').ifBlank { runtimeId }
}

/** A usage value's words: [value] as shown, [spoken] for its name (the reset in full). */
private data class RaftRackUsageWords(val value: String, val spoken: String)

/**
 * Web `usedText` / `cellLabel` (slock #14058): "62% used"; used up, when it is back ("Back in
 * 3h", "3h 后重置") and, for its name, the plan and "used up, resets in 3 hours"; "Used up" when
 * the reset isn't known or has passed; full but running on credits, "On credits" (slock #15374).
 * Counted from [nowMillis] on each composition.
 */
@Composable
private fun raftRackUsageWords(cell: RaftRackUsageCell.Value, nowMillis: Long): RaftRackUsageWords {
    if (!cell.usedUp) {
        val value = stringResource(Res.string.settings_computers_rack_percent_used, "${cell.used}%")
        return RaftRackUsageWords(value, value)
    }
    val reset = raftRackReset(cell.resetsAt, nowMillis)
    if (cell.onCredits) {
        // Full, but running on credits (slock #15374): never "Used up" or when it is back.
        val plan = cell.plan ?: stringResource(Res.string.settings_computers_runtime_usage_account_fallback)
        val full =
            if (reset == null) {
                stringResource(Res.string.settings_computers_runtime_usage_window_on_credits_reset_unavailable)
            } else {
                stringResource(Res.string.settings_computers_runtime_usage_window_on_credits, RaftRelativeTimeLabel.Relative(reset.count, reset.unit).localized())
            }
        return RaftRackUsageWords(stringResource(Res.string.settings_computers_rack_on_credits), "$plan · $full")
    }
    if (reset == null) {
        val value = stringResource(Res.string.settings_computers_rack_used_up)
        return RaftRackUsageWords(value, value)
    }
    val short =
        when (reset.unit) {
            RaftRelativeTimeUnit.Minute -> stringResource(Res.string.settings_computers_rack_resets_in_minutes, reset.count)
            RaftRelativeTimeUnit.Hour -> stringResource(Res.string.settings_computers_rack_resets_in_hours, reset.count)
            RaftRelativeTimeUnit.Day -> stringResource(Res.string.settings_computers_rack_resets_in_days, reset.count)
        }
    val full = stringResource(Res.string.settings_computers_rack_used_up_resets, RaftRelativeTimeLabel.Relative(reset.count, reset.unit).localized())
    val plan = cell.plan ?: stringResource(Res.string.settings_computers_runtime_usage_account_fallback)
    return RaftRackUsageWords(short, "$plan · $full")
}

private class RaftRackModelWords(val ui: RaftRackModelLineUi, val spoken: String)

/**
 * Web `modelValueText` / `modelLabel` (slock #14605): the model line's value after its name, "40%",
 * or once used up when it resets ("6d") or "Used up"; and for the cell's name "Fable: 40% used",
 * "Fable: Used up · resets in 6 days".
 */
@Composable
private fun raftRackModelLineUi(model: RaftRackModelLine, nowMillis: Long): RaftRackModelWords {
    val reset = if (model.usedUp) raftRackReset(model.resetsAt, nowMillis) else null
    val value =
        when {
            !model.usedUp -> "${model.used}%"
            reset == null -> stringResource(Res.string.settings_computers_rack_used_up)
            else ->
                when (reset.unit) {
                    RaftRelativeTimeUnit.Minute -> stringResource(Res.string.settings_computers_rack_model_resets_in_minutes, reset.count)
                    RaftRelativeTimeUnit.Hour -> stringResource(Res.string.settings_computers_rack_model_resets_in_hours, reset.count)
                    RaftRelativeTimeUnit.Day -> stringResource(Res.string.settings_computers_rack_model_resets_in_days, reset.count)
                }
        }
    val usage =
        when {
            !model.usedUp -> stringResource(Res.string.settings_computers_rack_percent_used, "${model.used}%")
            reset == null -> stringResource(Res.string.settings_computers_rack_used_up)
            else -> stringResource(Res.string.settings_computers_rack_used_up_resets, RaftRelativeTimeLabel.Relative(reset.count, reset.unit).localized())
        }
    val spoken = stringResource(Res.string.settings_computers_rack_model_usage, model.name, usage)
    val ui =
        RaftRackModelLineUi(
            name = model.name,
            value = value,
            warn = model.used >= RAFT_RACK_USAGE_WARN_PERCENT,
            bar = {
                RaftMeter(
                    used = model.used.toFloat(),
                    valueText = spoken,
                    size = RaftMeterSize.Sm,
                    warnAt = RAFT_RACK_USAGE_WARN_PERCENT / 100f,
                    showValue = false,
                )
            },
        )
    return RaftRackModelWords(ui, spoken)
}

/** Web `RackOtherCardLine`: "Other runtimes", then each runtime's mark and name (with its status). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RaftComputerRackOtherRuntimes(runtimeIds: List<String>, runtimeCatalog: ServerRuntimeCatalog) {
    val hint = RaftTheme.colors.foregroundHint
    val deprecated = stringResource(Res.string.runtime_suffix_deprecated)
    // Each item is one line, so it is as wide as its whole text at its narrowest too
    // (`width(IntrinsicSize.Max)`): FlowRow predicts its height from its items' narrowest widths (a
    // text's longest word), and the card row that matches its cards' heights asks for that height.
    val item = Modifier.width(IntrinsicSize.Max)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftText(stringResource(Res.string.settings_computers_rack_other_runtimes), modifier = item, style = RaftTheme.typography.footnote, color = hint, maxLines = 1)
        runtimeIds.forEach { runtimeId ->
            val entry = runtimeCatalog.entry(runtimeId)
            val name = entry?.displayName ?: raftAgentRuntimeDisplayName(runtimeId)
            val suffix = if (isRuntimeDeprecatedOnServer(runtimeId, runtimeCatalog)) deprecated else ""
            Row(item, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftRuntimeMark(runtimeId, color = hint, icon = entry?.icon)
                RaftText(name + suffix, style = RaftTheme.typography.footnote, color = hint, maxLines = 1)
            }
        }
    }
}

private val RaftComputerCardIconSize = 20.dp
private val RaftComputerCardTitleGap = 12.dp
private val RaftComputerCardAvatarSize = RaftAvatarSize.Sm
private val RaftComputerCardAvatarGap = 4.dp

/** The device shape with the row's light on its corner (web `rack-row-icon` + `ComputerRowStatusDot`). */
@Composable
private fun RaftComputerDeviceIcon(
    row: RaftComputerRowModel,
    runtimeCatalog: ServerRuntimeCatalog = BundledRuntimeCatalog,
    nowMillis: Long = 0L,
) {
    val attention = row.attention
    val showAttentionDot = row.dot == RaftComputerDot.Attention && attention != null && attention.count > 0
    val attentionLines =
        if (showAttentionDot) {
            raftAttentionItemLines(attention, runtimeCatalog, nowMillis)
        } else {
            emptyList()
        }
    val dotTag = computerStatusDotTag(row.id)
    val dotPresence =
        when (row.dot) {
            RaftComputerDot.Online -> RaftPresence.Online
            RaftComputerDot.Offline -> RaftPresence.Offline
            RaftComputerDot.Upgrade,
            RaftComputerDot.Attention -> RaftPresence.Error
            RaftComputerDot.Updating,
            RaftComputerDot.Restarting -> RaftPresence.Busy
        }
    val dotContentDescription =
        when {
            showAttentionDot -> attentionLines.joinToString("; ").takeIf { it.isNotEmpty() }
            row.dot == RaftComputerDot.Updating -> stringResource(Res.string.settings_computers_status_updating)
            row.dot == RaftComputerDot.Restarting -> stringResource(Res.string.settings_computers_readiness_computer_restarting_title)
            else -> null
        }
    Box(Modifier.size(RaftComputerCardIconSize)) {
        CompositionLocalProvider(LocalRaftContentColor provides RaftTheme.colors.foregroundMuted) {
            RaftComputersIcon(
                raftComputerDeviceIconName(row.kind, row.hostProvider, row.deviceClass),
                size = RaftComputerCardIconSize,
            )
        }
        val dotModifier = Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp)
        val tooltipText = attentionLines.joinToString("\n").takeIf { showAttentionDot && it.isNotEmpty() }
        if (tooltipText != null) {
            RaftTooltip(tooltipText, modifier = dotModifier) {
                RaftStatusDot(
                    modifier = Modifier.testTag(dotTag),
                    presence = dotPresence,
                    contentDescription = dotContentDescription,
                )
            }
        } else {
            RaftStatusDot(
                modifier = dotModifier.testTag(dotTag),
                presence = dotPresence,
                contentDescription = dotContentDescription,
            )
        }
    }
}

/**
 * The facts line (web card `CardDescription`, Space Mono `foreground-hint`). Online, as on the web it
 * keeps to one line where it can, "Ubuntu 24.04 · v1.0.49 · Update available", with the OS giving way
 * first down to [RaftComputerFactsOsInlineStepFloor] so short OS names are not crushed to a couple of
 * characters beside the step; the step is bold `warning-strong` (Update available and
 * Update required alike, raft-design patterns/status.md), "· Updating to v1.0.50" bold ink while an
 * update is in flight. A step that doesn't fit beside the version even then goes whole onto the next
 * line, and the OS keeps its room on the first ([raftComputerFactsLinePlan]): the version and the
 * step are never cut (a staging build's long version wraps). Offline: "Offline · Last seen 2 days
 * ago.".
 */
@Composable
private fun RaftComputerCardFactsLine(facts: RaftComputerCardFacts, modifier: Modifier = Modifier) {
    val style = RaftTheme.typography.monoMeta
    val hint = RaftTheme.colors.foregroundHint
    when (facts) {
        is RaftComputerCardFacts.Offline -> {
            val statusLabel =
                stringResource(
                    when (facts.cloudState?.trim()?.lowercase()) {
                        "asleep" -> Res.string.member_machine_run_computer_asleep
                        "waking" -> Res.string.member_machine_run_computer_waking
                        else -> Res.string.settings_computers_status_offline
                    }
                )
            val text =
                facts.lastSeenAt?.let { "$statusLabel · " + stringResource(Res.string.settings_computers_rack_offline_last_seen, raftRelativeTimestampLabel(it)) }
                    ?: statusLabel
            RaftText(text, modifier = modifier, style = style, color = hint)
        }
        is RaftComputerCardFacts.Online -> {
            val version =
                if (facts.kind == RaftComputerKind.Computer && facts.version != null) {
                    stringResource(Res.string.settings_computers_rack_version, facts.version.removePrefix("v"))
                } else {
                    raftComputerKindVersion(facts.kind, facts.version)
                }
            val step =
                when (val notice = facts.notice) {
                    is RaftComputerVersionNotice.Available ->
                        stringResource(Res.string.settings_computers_update_available) to RaftTheme.colors.warningStrong
                    is RaftComputerVersionNotice.BelowFloor ->
                        stringResource(Res.string.settings_computers_update_required) to RaftTheme.colors.warningStrong
                    is RaftComputerVersionNotice.Updating -> {
                        val targetVersion = notice.version.removePrefix("v").trim()
                        val updatingText =
                            if (targetVersion.isNotEmpty()) {
                                stringResource(Res.string.settings_computers_rack_updating_to, targetVersion)
                            } else {
                                stringResource(Res.string.settings_computers_readiness_computer_updating_title)
                            }
                        updatingText to RaftTheme.colors.foreground
                    }
                    RaftComputerVersionNotice.Restarting ->
                        stringResource(Res.string.settings_computers_readiness_computer_restarting_title) to RaftTheme.colors.foreground
                    null -> null
                }
            val versionText = version?.let { if (facts.osName != null) " · $it" else it }
            val stepStyle = style.copy(fontWeight = FontWeight.Bold)
            RaftComputerFactsRow(
                modifier = modifier,
                os = facts.osName?.let { os -> { RaftText(os, style = style, color = hint, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                version = versionText?.let { text -> { RaftText(text, style = style, color = hint) } },
                // On the line, after the version: " · Update available"; on a line of its own, the words
                // alone (screen readers read the line's one, below).
                stepOnLine =
                    step?.let { (text, color) ->
                        { RaftText(if (facts.osName != null || version != null) " · $text" else text, style = stepStyle, color = color) }
                    },
                stepAlone = step?.let { (text, color) -> { RaftText(text, modifier = Modifier.clearAndSetSemantics {}, style = stepStyle, color = color) } },
            )
        }
    }
}

/** Where a card's facts line puts its parts ([raftComputerFactsLinePlan]). */
internal data class RaftComputerFactsLinePlan(
    /** The room the OS name gets: its own width, or less (cut with an ellipsis). */
    val osWidth: Int,
    /** The step stays on the line after the version; false: it goes whole onto the next line. */
    val stepOnLine: Boolean,
)

/**
 * The facts line's layout, in px: the line is [width] wide ([Constraints.Infinity]: unbounded); the OS
 * name wants [os] (0: none) and gives way down to [osFloor]; the version (" · v1.0.49") wants
 * [version]; the step (" · Update available") [step] (0: none). Web ComputerRackRow `onlineFacts`: one
 * line, the OS gives way first, the version and the step never. So the step stays on the line only when
 * it fits there without squeezing the OS below [osInlineStepFloor]. Otherwise (its words are longer than
 * the web's "→ v1.0.50") it goes whole onto the next line, and the OS gives way only as far as the
 * version needs (down to [osFloor]).
 */
internal fun raftComputerFactsLinePlan(
    width: Int,
    os: Int,
    osFloor: Int,
    version: Int,
    step: Int,
    osInlineStepFloor: Int = osFloor,
): RaftComputerFactsLinePlan {
    val floor = minOf(os, osFloor)
    val stepFloor = minOf(os, maxOf(osFloor, osInlineStepFloor))
    if (width == Constraints.Infinity || os + version + step <= width) return RaftComputerFactsLinePlan(os, stepOnLine = true)
    if (step > 0 && stepFloor + version + step <= width) return RaftComputerFactsLinePlan(width - version - step, stepOnLine = true)
    val osWidth = if (os + version <= width) os else maxOf(width - version, floor)
    return RaftComputerFactsLinePlan(osWidth, stepOnLine = step == 0)
}

private val RaftComputerFactsOsFloor = 24.dp

/** Minimum readable OS width before dropping the update step onto the next line (avoids "Ubuntu 2..."). */
internal val RaftComputerFactsOsInlineStepFloor = 88.dp

/**
 * The online facts line laid out as [raftComputerFactsLinePlan] says: [os], then [version] right after
 * it, then [stepOnLine] after the version or, when it doesn't fit there, [stepAlone] on the next line.
 * The first line's parts are centred on it.
 */
@Composable
private fun RaftComputerFactsRow(
    modifier: Modifier,
    os: (@Composable () -> Unit)?,
    version: (@Composable () -> Unit)?,
    stepOnLine: (@Composable () -> Unit)?,
    stepAlone: (@Composable () -> Unit)?,
) {
    Layout(contents = listOf(os ?: {}, version ?: {}, stepOnLine ?: {}, stepAlone ?: {}), modifier = modifier) { measurables, constraints ->
        val (osMeasurable, versionMeasurable, inlineMeasurable, aloneMeasurable) = measurables.map { it.firstOrNull() }
        val width = constraints.maxWidth
        val osWant = osMeasurable?.maxIntrinsicWidth(constraints.maxHeight) ?: 0
        val versionWant = versionMeasurable?.maxIntrinsicWidth(constraints.maxHeight) ?: 0
        val stepWant = inlineMeasurable?.maxIntrinsicWidth(constraints.maxHeight) ?: 0
        val plan =
            raftComputerFactsLinePlan(
                width = width,
                os = osWant,
                osFloor = RaftComputerFactsOsFloor.roundToPx(),
                version = versionWant,
                step = stepWant,
                osInlineStepFloor = RaftComputerFactsOsInlineStepFloor.roundToPx(),
            )
        val osPlaceable = osMeasurable?.measure(Constraints(maxWidth = plan.osWidth, maxHeight = constraints.maxHeight))
        val osWidth = osPlaceable?.width ?: 0
        val stepOnLine = plan.stepOnLine && inlineMeasurable != null
        val versionRoom = if (width == Constraints.Infinity || stepOnLine) versionWant else minOf(versionWant, (width - osWidth).coerceAtLeast(0))
        val versionPlaceable = versionMeasurable?.measure(Constraints(maxWidth = versionRoom, maxHeight = constraints.maxHeight))
        val inlinePlaceable = if (stepOnLine) inlineMeasurable?.measure(Constraints(maxWidth = stepWant, maxHeight = constraints.maxHeight)) else null
        val alonePlaceable =
            if (!stepOnLine && inlineMeasurable != null) {
                aloneMeasurable?.measure(Constraints(maxWidth = width))
            } else {
                null
            }
        val firstLine = listOfNotNull(osPlaceable, versionPlaceable, inlinePlaceable)
        val firstHeight = firstLine.maxOfOrNull { it.height } ?: 0
        val firstWidth = firstLine.sumOf { it.width }
        val natural = maxOf(firstWidth, alonePlaceable?.width ?: 0)
        val lineWidth = natural.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (firstHeight + (alonePlaceable?.height ?: 0)).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(lineWidth, height) {
            var x = 0
            firstLine.forEach { placeable ->
                placeable.placeRelative(x, (firstHeight - placeable.height) / 2)
                x += placeable.width
            }
            alonePlaceable?.placeRelative(0, firstHeight)
        }
    }
}

/**
 * A lead and a trail on one line, the trail at its end; when they don't both fit, the trail goes
 * onto the next line, [wrapIndent] in, where it may wrap further. The lead keeps the full width.
 */
@Composable
private fun RaftComputerWrapRow(
    gap: Dp,
    wrapIndent: Dp,
    modifier: Modifier = Modifier,
    lead: @Composable () -> Unit,
    trail: @Composable () -> Unit,
) {
    Layout(contents = listOf(lead, trail), modifier = modifier) { (leadMeasurables, trailMeasurables), constraints ->
        val leadMeasurable = leadMeasurables.first()
        val trailMeasurable = trailMeasurables.first()
        val gapPx = gap.roundToPx()
        val width = constraints.maxWidth
        val leadWant = leadMeasurable.maxIntrinsicWidth(Constraints.Infinity)
        val trailWant = trailMeasurable.maxIntrinsicWidth(Constraints.Infinity)
        val oneLine = width == Constraints.Infinity || leadWant + gapPx + trailWant <= width
        val leadPlaceable = leadMeasurable.measure(Constraints(maxWidth = width))
        if (oneLine) {
            val trailPlaceable = trailMeasurable.measure(Constraints(maxWidth = trailWant))
            val lineWidth = if (constraints.hasBoundedWidth) width else leadPlaceable.width + gapPx + trailPlaceable.width
            val height = maxOf(leadPlaceable.height, trailPlaceable.height).coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(lineWidth, height) {
                leadPlaceable.placeRelative(0, (height - leadPlaceable.height) / 2)
                trailPlaceable.placeRelative(lineWidth - trailPlaceable.width, (height - trailPlaceable.height) / 2)
            }
        } else {
            val indent = wrapIndent.roundToPx().coerceAtMost(width)
            val trailPlaceable = trailMeasurable.measure(Constraints(maxWidth = width - indent))
            val height = (leadPlaceable.height + trailPlaceable.height).coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(width, height) {
                leadPlaceable.placeRelative(0, 0)
                trailPlaceable.placeRelative(indent, leadPlaceable.height)
            }
        }
    }
}

/**
 * Web `RackSlotStrip`: the computer's agents on exactly one line, so every card's sections keep
 * their height; more than fit scroll sideways, and a side with more beyond it fades out (raft-ui
 * `mask-fade-x`, 24dp). The strip reaches 4dp past its line on every side (web `-m-1 p-1`), so the
 * activity lights are not cut and the first avatar stays on the edge. A computer with none keeps
 * the line's height (on a card; a list block leaves the line out).
 */
@Composable
private fun RaftComputerAgentStripRow(
    agents: List<RaftComputerCardAgent>,
    dimmed: Boolean,
    agentStatusResolver: RaftAgentStatusResolver,
    onOpenAgent: (RaftComputerCardAgent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val slot = RaftComputerCardAvatarSize.edge
    if (agents.isEmpty()) {
        Spacer(modifier.fillMaxWidth().height(slot))
        return
    }
    val visibleAgents =
        if (agents.size <= RAFT_COMPUTER_AGENT_STRIP_MOTION_CAP || rememberComputersRackMotionSettled()) {
            agents
        } else {
            agents.take(RAFT_COMPUTER_AGENT_STRIP_MOTION_CAP)
        }
    val scroll = rememberScrollState()
    Row(
        modifier
            .fillMaxWidth()
            .raftRackStripOutset(RaftComputerStripInset)
            .raftMaskFadeX(scroll)
            .horizontalScroll(scroll)
            .padding(RaftComputerStripInset),
        horizontalArrangement = Arrangement.spacedBy(RaftComputerCardAvatarGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        visibleAgents.forEach { agent ->
            key(agent.id) { RaftComputerCardAgentSlot(agent, dimmed, agentStatusResolver, onClick = { onOpenAgent(agent) }) }
        }
    }
}

private val RaftComputerStripInset = 4.dp

/** Lays the strip out [outset] bigger on every side than its slot in the card (CSS `-m-1`). */
private fun Modifier.raftRackStripOutset(outset: Dp): Modifier =
    layout { measurable, constraints ->
        val edge = outset.roundToPx()
        val placeable = measurable.measure(constraints.offset(edge * 2, edge * 2))
        layout((placeable.width - edge * 2).coerceAtLeast(0), (placeable.height - edge * 2).coerceAtLeast(0)) {
            placeable.place(-edge, -edge)
        }
    }

/** One agent (web `AgentRackSlot`): its avatar with the activity light; a tap opens its profile. */
@Composable
private fun RaftComputerCardAgentSlot(
    agent: RaftComputerCardAgent,
    dimmed: Boolean,
    agentStatusResolver: RaftAgentStatusResolver,
    onClick: () -> Unit,
) {
    val live =
        projectHomeAgentStatusIndicatorState(
            showPresence = true,
            memberId = agent.id,
            canonicalState = rememberRaftAgentStatusIndicatorState(agentStatusResolver, agent.id),
        )
    val holdingReadiness = effectiveHoldingReadiness(live)
    val attentionParts = rememberAgentAttentionParts(live)
    val size = RaftComputerCardAvatarSize
    RaftAvatarWithStatus(
        statusColor = holdingReadiness?.dotColor() ?: live?.color,
        statusDescription = attentionParts?.fullText,
        avatarSize = size.edge,
        cutoutColor = LocalRaftSurfaceColor.current,
        modifier =
            Modifier
                .then(if (dimmed) Modifier.raftGrayscale(outset = 6.dp) else Modifier)
                // raw-click: an avatar face; the app's press wash draws over it, where raftClickable's
                // overlay would sit behind the opaque avatar.
                .clickable(role = Role.Button, onClickLabel = agent.name, onClick = onClick)
                .semantics { contentDescription = agent.name },
    ) {
        // web AgentRackSlot -> AgentAvatar: an agent without a face, or whose image fails, wears the robot.
        RaftAppAvatarSticker(
            kind = RaftAvatarKind.Agent,
            avatarWireValue = agent.avatarWireValue,
            label = agent.name,
            size = size,
            cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Agent, agent.id),
        )
    }
}

// endregion

// region Detail

@Composable
private fun RaftSettingsComputerDetailScreen(pager: Pager, target: RaftComputerPageTarget, pageVisible: Boolean) {
    val bridge = Utils.bridgeModule(pager.pagerId)
    val environment = rememberStandaloneSettingsEnvironment(pager, bridge)
    val settingsViewModel: SharedSettingsViewModel =
        viewModel(key = "standalone-settings-computer-${target.machineId}") {
            SharedSettingsViewModel(environment.dataSource) { bridge.log("settings_computer_detail $it") }
        }
    val settingsState by settingsViewModel.state.collectAsState()
    val firstFrame = rememberRaftComputersFirstFrame(bridge, environment.storeScope)
    val cachedDetail =
        remember(firstFrame, target) {
            (target.serverId ?: firstFrame.serverId)?.let { serverId ->
                firstFrame.computersStore.cachedSettingsComputerDetail(serverId, target.machineId)
            }
        }
    LaunchedEffect(target) {
        bridge.log("settings_computers_open target=detail")
        settingsViewModel.dispatch(
            SharedSettingsIntent.LoadPageContent(SharedSettingsDestination.ComputerDetail, target.machineId)
        )
    }
    StandaloneSettingsEffectHandler(pager, environment, settingsState, settingsViewModel::dispatch)
    fun closePage() = pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
    val deleted = raftComputerDeleteCompleted(settingsState, target.machineId)
    LaunchedEffect(deleted) {
        if (deleted) {
            bridge.log("settings_computers_deleted close_page=true")
            closePage()
        }
    }
    // The target server is checked against the shell's current server, which may change while open.
    val session by rememberRaftComputersSession(environment.authStore, firstFrame.serverId)
    val model =
        when (val read = session) {
            RaftComputersSessionRead.Pending -> RaftComputerDetailModel.Loading
            is RaftComputersSessionRead.Read ->
                raftComputerDetailModel(
                    state =
                        raftComputersFirstFrameState(
                            settingsState.computerDetail,
                            cachedDetail?.takeIf { firstFrame.serverId == read.currentServerId },
                        ),
                    machineId = target.machineId,
                    targetServerId = target.serverId,
                    currentServerId = read.currentServerId,
                )
        }
    val currentServerId = (session as? RaftComputersSessionRead.Read)?.currentServerId
    val procJobsServerId = currentServerId?.takeIf { target.serverId == null || target.serverId == it }
    val procJobsScope = rememberCoroutineScope()
    var procJobsRefreshTick by remember(target.machineId) { mutableStateOf(0) }
    RaftComputerRestartDoneEffect(
        pager = pager,
        storeScope = environment.storeScope,
        // Only the machine's own server: a target on another server renders Unavailable anyway.
        serverId = procJobsServerId,
        visible = pageVisible,
        dispatch = settingsViewModel::dispatch,
    )
    val refreshing = settingsState.isRefreshing(SharedSettingsDestination.ComputerDetail)
    val refreshErrorCode =
        raftComputersRefreshErrorCode(
            hasContent = model is RaftComputerDetailModel.Content,
            routeErrorCode = settingsState.routeErrorCode,
            refreshing = refreshing,
        )
    fun refresh() {
        settingsViewModel.dispatch(SharedSettingsIntent.Refresh)
        procJobsRefreshTick += 1
    }
    // Transfer owner offers the server's people: the members store's roster, no new API.
    // Also project live agents for this computer from SharedServerMembersStore so agent creates,
    // edits, deletes, and migrations appear live without manual reload (dm:@artin:#193).
    val ownerMembersServerId = currentServerId?.let(::ServerId)
    val ownerMembersEntry by
        remember(environment.serverMembersStore, ownerMembersServerId) {
            ownerMembersServerId?.let { environment.serverMembersStore.serverMembersEntryFlow(it) } ?: kotlinx.coroutines.flow.flowOf(null)
        }.collectAsState(ownerMembersServerId?.let { environment.serverMembersStore.currentServerMembersEntry(it) })
    val deletedAgentIds by
        remember(environment.serverMembersStore, ownerMembersServerId) {
            ownerMembersServerId?.let { environment.serverMembersStore.deletedAgentIdsFlow(it) } ?: kotlinx.coroutines.flow.flowOf(emptySet())
        }.collectAsState(emptySet())
    val liveModel =
        remember(model, target.machineId, ownerMembersEntry?.members, deletedAgentIds) {
            resolveLiveComputerDetailModel(model, target.machineId, ownerMembersEntry?.members, deletedAgentIds)
        }
    val agentStatusResolver =
        rememberRaftScopedAgentStatusResolver(environment.serverMembersStore, currentServerId)
    // The runtime chips name the runtimes of this computer's own server: its cached catalog on a
    // cold start, then the server's; never the catalog another server read last.
    val runtimeCatalog =
        rememberServerRuntimeCatalog(
            remember(bridge, environment.storeScope) {
                RaftSharedStoreRegistry.get(bridge).serverRuntimeCatalogRepository(environment.storeScope)
            },
            target.serverId ?: currentServerId,
        )
    // Agents header → Create agent: the canonical create form with this computer preselected, as
    // the signed-in owner of this computer's server (web `MachineAgentList` → `CreateAgentDialog`).
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val procJobsApi =
        remember(sharedStores, environment.storeScope) {
            RaftComputersApiClient(RaftComputersNetworkApi(sharedStores.networkClient(environment.storeScope)))
        }
    val procJobsController =
        remember(procJobsApi, procJobsServerId, target.machineId) {
            RaftComputerProcJobsController(
                loadProcJobs = { serverId, machineId, priority -> procJobsApi.machineProcJobs(serverId, machineId, priority) },
                stopProcJobApi = procJobsApi::stopMachineProcJob,
            )
        }
    val computerOnline = (model as? RaftComputerDetailModel.Content)?.computer?.online == true
    rememberComputerProcJobsEffect(
        controller = procJobsController,
        serverId = procJobsServerId?.let(::ServerId),
        machineId = target.machineId,
        online = computerOnline,
        pageVisible = pageVisible,
        refreshTick = procJobsRefreshTick,
    )
    // Hand over a Computer (slock #16435 / #16445 / #16452): read for managed Computers only.
    val handoverRepository =
        remember(sharedStores, environment.storeScope) {
            NetworkComputerHandoverRepository(sharedStores.networkClient(environment.storeScope))
        }
    val handoverController =
        remember(handoverRepository, procJobsServerId, target.machineId) {
            RaftComputerHandoverController(repository = handoverRepository)
        }
    val computerSnapshot = (model as? RaftComputerDetailModel.Content)?.snapshot?.computer
    val computerIsManaged = computerSnapshot?.isComputer == true
    val computerIsMemberOwn = computerSnapshot?.isMemberOwnComputer == true
    val computerOwnerUserId = computerSnapshot?.ownerUserId?.trim()?.takeIf { it.isNotEmpty() }
    rememberComputerHandoverEffect(
        controller = handoverController,
        serverId = procJobsServerId?.let(::ServerId),
        machineId = target.machineId,
        enabled = computerIsManaged,
        refreshTick = procJobsRefreshTick,
    )
    // Private network access (slock #19057, #19081, #proj-apps:#169, #proj-apps:#173, #20326):
    // read-only grants in force on this server and whether they apply to this Computer, re-read on
    // Owner change, shown for non-member managed Computers only (no grant reaches a member's own).
    val privateNetworkGrantsRepository =
        remember(sharedStores, environment.storeScope) {
            NetworkComputerPrivateNetworkGrantsRepository(sharedStores.networkClient(environment.storeScope))
        }
    val privateNetworkGrantsController =
        remember(privateNetworkGrantsRepository, procJobsServerId, target.machineId, computerOwnerUserId) {
            RaftComputerPrivateNetworkGrantsController(repository = privateNetworkGrantsRepository)
        }
    rememberComputerPrivateNetworkGrantsEffect(
        controller = privateNetworkGrantsController,
        serverId = procJobsServerId?.let(::ServerId),
        machineId = target.machineId,
        ownerUserId = computerOwnerUserId,
        enabled = computerIsManaged && !computerIsMemberOwn,
        refreshTick = procJobsRefreshTick,
    )
    val routeOwner by
        remember(sharedStores, environment.storeScope) {
            sharedStores.authenticatedRouteOwnerFlow(environment.storeScope)
        }.collectAsState(sharedStores.currentAuthenticatedRouteOwner(environment.storeScope))
    val createAgentOwner =
        routeOwner?.takeIf { currentServerId != null && it.serverId == currentServerId && (target.serverId == null || target.serverId == it.serverId) }
    var createAgentOpen by remember(target) { mutableStateOf(false) }
    var createAgentServerPlan by remember { mutableStateOf<String?>(null) }
    // The viewer's role on this computer's own server: owners and admins see its migration log.
    var viewerServerRole by remember { mutableStateOf<String?>(null) }
    val createAgentScope = rememberCoroutineScope()
    LaunchedEffect(createAgentOwner) {
        if (createAgentOwner == null) createAgentOpen = false
        val server =
            createAgentOwner?.let { owner ->
                runCatchingPreservingCancellation {
                    environment.authStore.readSession()?.servers?.firstOrNull { it.id == owner.serverId }?.toServerSummary()
                }.getOrNull()
            }
        createAgentServerPlan = server?.plan
        viewerServerRole = server?.role
    }
    fun openAgentProfile(agentId: String) {
        val pageData =
            RaftMembersPayload(instanceId = "settings-computer-agent").toMemberDetailPageData(
                MemberDetailIdentity(MemberId(agentId), MemberKind.Agent, currentServerId?.let(::ServerId))
            )
        if (pageData == null) {
            bridge.log("settings_computers_open_agent_skip reason=invalid_agent")
        } else {
            pager.openRaftPage(
                pageName = MEMBER_DETAIL_PAGE,
                pageData = pageData,
                storeScopeOverride = environment.storeScope,
                onMissingScope = { bridge.log("settings_computers_open_agent_skip reason=missing_shell_scope") },
            )
        }
    }
    // Web MachineAgentList bulk selection: each selected agent gets the requests its own page
    // sends (start / stop / reset, `PATCH /agents/:id`), on this computer's own server only.
    val bulkAgentActions =
        remember(sharedStores, environment.authStore, environment.storeScope, createAgentOwner?.serverId, target.machineId) {
            createAgentOwner?.let { owner ->
                val client = sharedStores.networkClient(environment.storeScope)
                val agentsApi = RaftAgentsApiClient(RaftAgentsNetworkApi(client))
                RaftComputerBulkAgentActions(
                    memberRepository =
                        RealMemberRepository(
                            sessionStore = environment.authStore,
                            networkClient = client,
                            logger = { message -> bridge.log("settings_computers_bulk $message") },
                        ),
                    agentsApi = agentsApi,
                    modelCatalog =
                        SharedCreateAgentCoordinator(
                            agentsApiClient = agentsApi,
                            computersApiClient = RaftComputersApiClient(RaftComputersNetworkApi(client)),
                            onLiveModelDetect = { sid ->
                                sharedStores.serverModelLabelCatalogRepository(environment.storeScope).refreshAfterLiveDetect(sid.value)
                            },
                        ),
                    serverId = owner.serverId,
                    machineId = target.machineId,
                )
            }
        }
    // A created agent stays on this page with a "Created <name>" toast whose View opens its DM; an
    // external agent opens its profile (setup guide), as web CreateAgentDialog.
    val createdAgentReceipt =
        rememberRaftCreatedAgentReceipt(
            pager = pager,
            bridge = bridge,
            storeScope = environment.storeScope,
            openSetupGuide = { agent -> openAgentProfile(agent.id.value) },
        )
    val rescanServerId = target.serverId ?: currentServerId
    val workerV1FlagServerId = rescanServerId?.let(::ServerId)
    val workerV1FlagRevision by sharedStores.serverFeatureFlags.snapshotRevision.collectAsState()
    val workerV1Enabled =
        remember(sharedStores.serverFeatureFlags, workerV1FlagServerId, workerV1FlagRevision) {
            sharedStores.serverFeatureFlags.isWorkerV1Enabled(workerV1FlagServerId)
        }
    val computerAllowedUsersEnabled =
        rememberComputerAllowedUsersFlag(
            serverFeatureFlags = sharedStores.serverFeatureFlags,
            environmentId = sharedStores.apiEnvironmentStore.current().apiBaseUrl,
            accountId = routeOwner?.accountId.orEmpty(),
            serverId = rescanServerId,
        )
    val placementRepository =
        remember(sharedStores, environment.storeScope) {
            NetworkComputerPlacementRepository(sharedStores.networkClient(environment.storeScope))
        }
    val placementController =
        remember(placementRepository, procJobsServerId, target.machineId) {
            RaftComputerPlacementController(repository = placementRepository)
        }
    val placementRealtimeOwner =
        remember(sharedStores, environment.storeScope) {
            sharedStores.realtimeDomainEventOwner(environment.storeScope)
        }
    val computerMembersOwn = computerSnapshot?.isMemberOwnComputer == true
    val computerPlacementEnabled = computerAllowedUsersEnabled || computerMembersOwn
    rememberComputerPlacementEffect(
        controller = placementController,
        serverId = procJobsServerId?.let(::ServerId),
        machineId = target.machineId,
        enabled = computerPlacementEnabled && computerIsManaged,
        refreshTick = procJobsRefreshTick,
        realtimeOwner = placementRealtimeOwner,
    )
    val placementChangeFailedFallback = stringResource(Res.string.settings_computers_placement_change_failed)
    val placementBinding =
        RaftComputerPlacementBinding(
            enabled = computerPlacementEnabled,
            placement = placementController.placement,
            membersOwn = computerMembersOwn,
            choosingMode = placementController.choosingMode,
            saving = placementController.saving,
            modeError = placementController.modeError,
            listError = placementController.listError,
            onSetMode = { mode ->
                procJobsScope.launch {
                    placementController.setMode(
                        serverId = procJobsServerId?.let(::ServerId),
                        machineId = target.machineId,
                        mode = mode,
                        fallbackError = placementChangeFailedFallback,
                    )
                }
            },
            onAddUser = { userId ->
                procJobsScope.launch {
                    placementController.addUser(
                        serverId = procJobsServerId?.let(::ServerId),
                        machineId = target.machineId,
                        userId = userId,
                        fallbackError = placementChangeFailedFallback,
                    )
                }
            },
            onRemoveUser = { userId ->
                procJobsScope.launch {
                    placementController.removeUser(
                        serverId = procJobsServerId?.let(::ServerId),
                        machineId = target.machineId,
                        userId = userId,
                        fallbackError = placementChangeFailedFallback,
                    )
                }
            },
            onOpenAgentById = ::openAgentProfile,
        )
    val rescanComputersApi =
        remember(sharedStores, environment.storeScope) {
            RaftComputersApiClient(RaftComputersNetworkApi(sharedStores.networkClient(environment.storeScope)))
        }
    val othersAgentsRepository =
        remember(sharedStores, environment.storeScope) {
            NetworkComputerOthersAgentsRepository(sharedStores.networkClient(environment.storeScope))
        }
    val phonePullWorkspaces = raftPlatformPullToRefreshStyle() != RaftPullToRefreshStyle.None && !raftWindowWide()
    val detailAuxiliaryFreshnessGate =
        remember(rescanServerId, target.machineId) {
            build.raft.app.data.RaftFreshnessGate(
                nowMillis = { build.raft.app.data.raftForegroundGateNowMillis() },
                trackOutcome = true,
            )
        }
    val latestDetailPageVisible by rememberUpdatedState(pageVisible)
    val latestDetailOnline by rememberUpdatedState(computerOnline)
    fun runDetailAuxiliaryCatchUp(serverId: String) {
        procJobsRefreshTick += 1
        if (phonePullWorkspaces && latestDetailOnline) {
            settingsViewModel.dispatch(SharedSettingsIntent.ScanComputerWorkspaces(target.machineId))
        }
        procJobsScope.launch {
            var succeeded = false
            try {
                val result =
                    environment.serverMembersStore.refreshMembers(
                        serverId = ServerId(serverId),
                        priority = build.raft.app.data.DataRequestPriority.Background,
                        force = false,
                    )
                succeeded = result is DataResult.Content
            } finally {
                val followUp = detailAuxiliaryFreshnessGate.onCatchUpCompleted(succeeded = succeeded, visible = latestDetailPageVisible)
                if (followUp != null) {
                    runDetailAuxiliaryCatchUp(serverId)
                }
            }
        }
    }
    LaunchedEffect(rescanServerId, target.machineId) {
        val serverId = rescanServerId ?: return@LaunchedEffect
        build.raft.app.data.RaftFreshnessSignal.events.collect { event ->
            if (detailAuxiliaryFreshnessGate.onEvent(event, serverId = serverId, visible = latestDetailPageVisible) != null) {
                runDetailAuxiliaryCatchUp(serverId)
            }
        }
    }
    LaunchedEffect(pageVisible, rescanServerId, target.machineId) {
        val serverId = rescanServerId ?: return@LaunchedEffect
        if (pageVisible && detailAuxiliaryFreshnessGate.onVisibilityChanged(visible = true, serverId = serverId) != null) {
            runDetailAuxiliaryCatchUp(serverId)
        }
    }
    val workspacesScanning =
        settingsState.actionState?.let {
            it.action == COMPUTER_ACTION_SCAN_WORKSPACES && it.itemId == target.machineId && it.inProgress
        } == true
    val detailBackState = remember(target.machineId) { RaftComputerDetailBackState() }
    SettingsDetailShell(
        title = (liveModel as? RaftComputerDetailModel.Content)?.computer?.name
            ?: stringResource(Res.string.settings_computers_detail_computer),
        subtitle = "",
        onBack = {
            if (!detailBackState.handleBack()) closePage()
        },
        nativeInterceptsBack = detailBackState.interceptsBack,
    ) {
        CompositionLocalProvider(LocalRaftComputerDetailBackState provides detailBackState) {
        val detailPullMode =
            rememberRaftRealtimePagePullToRefreshMode(pageEnabled = liveModel !is RaftComputerDetailModel.Loading)
        RaftStorePullToRefreshBox(
            refreshing = refreshing || (phonePullWorkspaces && workspacesScanning),
            onRefresh = {
                refresh()
                // #587 site 7 (slock #16502): on a phone, pulling the Computer page also reads
                // Agent workspaces when the Computer is online; in-flight scans dedupe in the store.
                if (phonePullWorkspaces && (liveModel as? RaftComputerDetailModel.Content)?.snapshot?.computer?.online == true) {
                    settingsViewModel.dispatch(SharedSettingsIntent.ScanComputerWorkspaces(target.machineId))
                }
            },
            enabled = detailPullMode.enabled,
            silent = detailPullMode.silent,
            onSilentRefresh = {
                rescanServerId?.let { serverId ->
                    sharedStores.requestComputersSilentPull(serverId)
                    if (detailAuxiliaryFreshnessGate.tryStartSilentPull(serverId)) {
                        runDetailAuxiliaryCatchUp(serverId)
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
        RaftComputersTheme {
            RaftSettingsComputerDetailContent(
                model = liveModel,
                actionState = settingsState.actionState,
                refreshErrorCode = refreshErrorCode,
                bottomContentPadding = raftBottomSafeAreaPadding() + RaftAppSpacing.Lg,
                onRetry = ::refresh,
                onIntent = settingsViewModel::dispatch,
                agentStatusResolver = agentStatusResolver,
                computerControl = settingsState.computerControl,
                runtimeCatalog = runtimeCatalog,
                ownerMembers = ownerMembersEntry?.members.orEmpty(),
                onOpenAgent = { agent -> openAgentProfile(agent.id) },
                onRescanRuntimes =
                    rescanServerId?.let { sid ->
                        { rescanComputersApi.rescanMachineRuntimes(ServerId(sid), target.machineId) }
                    },
                bulkAgentActions = bulkAgentActions,
                onBulkAgentsChanged = {
                    createAgentOwner?.let { owner ->
                        createAgentScope.launch { environment.serverMembersStore.refreshAgents(ServerId(owner.serverId), "computer_detail_bulk") }
                    }
                    refresh()
                },
                onCreateAgent =
                    if (createAgentOwner != null) {
                        {
                            RaftProductEvents.agentCreateOpened(RaftAgentCreateEntry.ComputerDetail)
                            createAgentOpen = true
                        }
                    } else {
                        null
                    },
                onOpenCreator = { creator ->
                    val serverId = currentServerId
                    val pageData =
                        RaftMembersPayload(instanceId = "settings-computer-creator").toMemberDetailPageData(
                            MemberDetailIdentity(MemberId(creator.id), MemberKind.Human, serverId?.let(::ServerId))
                        )
                    if (pageData == null) {
                        bridge.log("settings_computers_open_creator_skip reason=invalid_creator")
                    } else {
                        pager.openRaftPage(
                            pageName = MEMBER_DETAIL_PAGE,
                            pageData = pageData,
                            storeScopeOverride = environment.storeScope,
                            onMissingScope = { bridge.log("settings_computers_open_creator_skip reason=missing_shell_scope") },
                        )
                    }
                },
                procJobsByAgent = procJobsController.jobsByAgent,
                onStopProcJob = { job, onOutcome ->
                    procJobsController.stopJob(
                        job = job,
                        scope = procJobsScope,
                        serverId = procJobsServerId?.let(::ServerId),
                        machineId = target.machineId,
                        onOutcome = onOutcome,
                    )
                },
                serverId = target.serverId ?: currentServerId,
                onOpenMigrationLog =
                    if (canSeeAgentMigrationLog(viewerServerRole)) {
                        { pager.openAgentMigrationLogPage(environment.storeScope, computerId = target.machineId) }
                    } else {
                        null
                    },
                handoverState = handoverController.state,
                onDesignateHandover = { toUserId ->
                    handoverController.designate(procJobsServerId?.let(::ServerId), target.machineId, toUserId)
                },
                onCancelHandover = {
                    handoverController.cancel(procJobsServerId?.let(::ServerId), target.machineId)
                },
                othersAgentsRepository = othersAgentsRepository,
                workerV1Enabled = workerV1Enabled,
                privateNetworkGrants = privateNetworkGrantsController.state,
                placementBinding = placementBinding,
                onCopyCommand = environment.settingsCapabilities::tryBridgeCopyToClipboard,
            )
        }
        }
        }
    }
    if (createAgentOwner != null && createAgentOpen) {
        val viewerCanCreateAgentsByRole =
            viewerServerRole?.trim()?.lowercase()?.let { it == "owner" || it == "admin" } == true
        RaftComputerCreateAgentDialog(
            owner = createAgentOwner,
            machineId = target.machineId,
            authority = remember(sharedStores, environment.storeScope) { sharedStores.authenticatedRouteAuthorityGateway(environment.storeScope) },
            computersStore = remember(sharedStores, environment.storeScope) { sharedStores.computersStore(environment.storeScope) },
            formStore = remember(sharedStores, environment.storeScope) { sharedStores.createAgentFormStore(environment.storeScope) },
            membersStore = environment.serverMembersStore,
            onDismiss = { createAgentOpen = false },
            onCreated = { landing ->
                bridge.log("settings_computers_detail_create_agent_done agentId=${landing.agent.id.value}")
                createAgentOpen = false
                createdAgentReceipt.land(landing)
                // The new agent joins this computer's list: the roster and the detail.
                createAgentScope.launch {
                    environment.serverMembersStore.refreshAgents(ServerId(createAgentOwner.serverId), "computer_detail_create_agent")
                }
                refresh()
            },
            serverPlan = createAgentServerPlan,
            onUpgradeWithAgentName = { agentName ->
                pager.openRaftUpgradeDialog(
                    RaftUpgradeGate.SeatLimitAgentCreate,
                    environment.storeScope,
                    seatRequestPurpose =
                        agentName.trim().takeIf { it.isNotEmpty() }?.let { build.raft.app.data.SeatRequestPurpose.AgentCreate(it) },
                )
            },
            canCreateAgentsByRole = viewerCanCreateAgentsByRole,
        )
    }
    // A new machine key with two-step verification on (RotateComputerKey): "Verify it's you".
    SettingsSecondFactorStepUpHost(settingsState.secondFactorStepUp, settingsViewModel::dispatch)
}

private class RaftComputerDetailBackState {
    var clearBulkSelection by mutableStateOf<(() -> Unit)?>(null)
    var cancelInlineEdit by mutableStateOf<(() -> Unit)?>(null)

    val interceptsBack: Boolean
        get() = clearBulkSelection != null || cancelInlineEdit != null

    fun handleBack(): Boolean {
        cancelInlineEdit?.let {
            it()
            return true
        }
        clearBulkSelection?.let {
            it()
            return true
        }
        return false
    }
}

private val LocalRaftComputerDetailBackState =
    staticCompositionLocalOf<RaftComputerDetailBackState?> { null }

@Composable
internal fun RaftSettingsComputerDetailContent(
    model: RaftComputerDetailModel,
    actionState: SharedSettingsActionState?,
    refreshErrorCode: String? = null,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    onRetry: () -> Unit,
    onIntent: (SharedSettingsIntent) -> Unit,
    onOpenAgent: (SettingsComputerAgentSnapshot) -> Unit,
    /** Opens the profile of a managed Computer's creator. */
    onOpenCreator: (RaftComputerCreatorModel) -> Unit = {},
    /** Live agent activity for the agent rows (the members store); empty in fixtures. */
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    /** Restart / upgrade progress of the open Computer (the settings store's `computerControl`). */
    computerControl: SettingsComputerControlState = SettingsComputerControlState(),
    /** The computer's server's runtime catalog ([rememberServerRuntimeCatalog]): the runtime chips. */
    runtimeCatalog: ServerRuntimeCatalog = BundledRuntimeCatalog,
    /** The server's members (the members store's roster), for the Transfer owner dialog's people. */
    ownerMembers: List<MemberProfile> = emptyList(),
    /** The agents header's Create agent (web `machine.detail.create`); null hides it. */
    onCreateAgent: (() -> Unit)? = null,
    /** The agents' bulk Select (web `MachineAgentList`); null hides it. */
    bulkAgentActions: RaftComputerBulkAgentActions? = null,
    /** After a bulk action: the agents' state changed on the server. */
    onBulkAgentsChanged: () -> Unit = {},
    /** Each agent's `raft proc` jobs on this Computer (web `useMachineProcJobs`); empty hides the block. */
    procJobsByAgent: Map<String, List<ComputerProcJobSnapshot>> = emptyMap(),
    /** Stops one running `raft proc` job (web `POST …/proc-jobs/stop`); null hides Stop. */
    onStopProcJob: (suspend (ComputerProcJobSnapshot, (ComputerProcJobStopResult) -> Unit) -> Unit)? = null,
    /** Owning server id for server model-label catalog lookup on agent rows. */
    serverId: String? = null,
    /** The server's migration log, opened on this computer (owners and admins); null shows no link. */
    onOpenMigrationLog: (() -> Unit)? = null,
    /** Pending handover state and permissions (`GET …/machines/:machineId/handover`); null hides handover UI. */
    handoverState: ComputerHandoverState? = null,
    /** Designates a new attacher (`POST …/handover`); null hides Hand over. */
    onDesignateHandover: (suspend (String) -> DataResult<ComputerHandoverState>)? = null,
    /** Cancels or declines a pending handover (`DELETE …/handover`); null hides Cancel/Decline. */
    onCancelHandover: (suspend () -> DataResult<ComputerHandoverState>)? = null,
    /** Retries runtime detection on the Computer (`POST …/runtimes/rescan`, slock #16477); null hides Retry. */
    onRescanRuntimes: (suspend () -> ComputerRuntimeRescanResult)? = null,
    /** Revoke-and-delete / notify-agent-owners repository for Delete Computer (#wg-mobile-sync:#63). */
    othersAgentsRepository: ComputerOthersAgentsRepository? = null,
    /** Whether `worker_v1` is enabled for this server (`#wg-mobile-sync:#284`); gates Runtimes for Workers. */
    workerV1Enabled: Boolean = false,
    /** Private-network grants in force on this server (`GET /api/integrations/private-network-grants?machineId=<id>`, slock #19057/#19081). */
    privateNetworkGrants: ComputerPrivateNetworkGrants = ComputerPrivateNetworkGrants.Empty,
    /** Who can put agents on this Computer (`computer_allowed_users_v0`, slock #19911); null hides the section. */
    placementBinding: RaftComputerPlacementBinding? = null,
    /** Copies a Computer command directly and reports whether the clipboard write succeeded. */
    onCopyCommand: ((String) -> Boolean)? = null,
) {
    build.raft.app.data.EnsureServerModelLabelCatalog(serverId)
    Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        when (model) {
            RaftComputerDetailModel.Loading ->
                RaftComputersStateBlock(title = stringResource(Res.string.settings_computers_detail_loading), loading = true)
            RaftComputerDetailModel.Unavailable ->
                RaftComputersStateBlock(
                    title = stringResource(Res.string.settings_computers_detail_unavailable),
                    iconName = RaftLucideIconName.Monitor,
                )
            is RaftComputerDetailModel.Failed ->
                if (model.failure.noAccess) {
                    RaftComputersStateBlock(
                        title = stringResource(Res.string.settings_computers_detail_no_access),
                        detail = raftComputerFailureMessage(model.failure),
                        iconName = RaftLucideIconName.Lock,
                    )
                } else {
                    RaftComputersStateBlock(
                        title = stringResource(Res.string.settings_computers_detail_error_load),
                        detail = raftComputerFailureMessage(model.failure),
                        iconName = RaftLucideIconName.TriangleAlert,
                        actionLabel = stringResource(Res.string.common_retry).takeIf { model.failure.retryable },
                        onAction = onRetry,
                    )
                }
            is RaftComputerDetailModel.Content ->
                RaftComputerDetailBody(
                    model = model,
                    actionState = actionState,
                    computerControl = computerControl,
                    refreshErrorCode = refreshErrorCode,
                    bottomContentPadding = bottomContentPadding,
                    agentStatusResolver = agentStatusResolver,
                    onIntent = onIntent,
                    onOpenAgent = onOpenAgent,
                    onOpenCreator = onOpenCreator,
                    runtimeCatalog = runtimeCatalog,
                    ownerMembers = ownerMembers,
                    onCreateAgent = onCreateAgent,
                    bulkAgentActions = bulkAgentActions,
                    onBulkAgentsChanged = onBulkAgentsChanged,
                    procJobsByAgent = procJobsByAgent,
                    onStopProcJob = onStopProcJob,
                    serverId = serverId,
                    onOpenMigrationLog = onOpenMigrationLog,
                    handoverState = handoverState,
                    onDesignateHandover = onDesignateHandover,
                    onCancelHandover = onCancelHandover,
                    onRescanRuntimes = onRescanRuntimes,
                    othersAgentsRepository = othersAgentsRepository,
                    workerV1Enabled = workerV1Enabled,
                    privateNetworkGrants = privateNetworkGrants,
                    placementBinding = placementBinding,
                    onCopyCommand = onCopyCommand,
                )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RaftComputerDetailBody(
    model: RaftComputerDetailModel.Content,
    actionState: SharedSettingsActionState?,
    computerControl: SettingsComputerControlState,
    refreshErrorCode: String?,
    bottomContentPadding: Dp,
    agentStatusResolver: RaftAgentStatusResolver,
    onIntent: (SharedSettingsIntent) -> Unit,
    onOpenAgent: (SettingsComputerAgentSnapshot) -> Unit,
    onOpenCreator: (RaftComputerCreatorModel) -> Unit,
    runtimeCatalog: ServerRuntimeCatalog,
    ownerMembers: List<MemberProfile>,
    onCreateAgent: (() -> Unit)?,
    bulkAgentActions: RaftComputerBulkAgentActions?,
    onBulkAgentsChanged: () -> Unit,
    procJobsByAgent: Map<String, List<ComputerProcJobSnapshot>>,
    onStopProcJob: (suspend (ComputerProcJobSnapshot, (ComputerProcJobStopResult) -> Unit) -> Unit)?,
    serverId: String? = null,
    onOpenMigrationLog: (() -> Unit)? = null,
    handoverState: ComputerHandoverState? = null,
    onDesignateHandover: (suspend (String) -> DataResult<ComputerHandoverState>)? = null,
    onCancelHandover: (suspend () -> DataResult<ComputerHandoverState>)? = null,
    onRescanRuntimes: (suspend () -> ComputerRuntimeRescanResult)? = null,
    othersAgentsRepository: ComputerOthersAgentsRepository? = null,
    workerV1Enabled: Boolean = false,
    privateNetworkGrants: ComputerPrivateNetworkGrants = ComputerPrivateNetworkGrants.Empty,
    placementBinding: RaftComputerPlacementBinding? = null,
    onCopyCommand: ((String) -> Boolean)? = null,
) {
    val computer = model.computer
    val snapshot = model.snapshot
    val machineId = computer.id
    val canEdit = model.canEdit
    val canRemove = model.canRemove
    val currentAction = actionState?.takeIf { it.itemId == machineId }
    var confirmDelete by remember(machineId) { mutableStateOf(false) }
    var actionConfirm by remember(machineId) { mutableStateOf<RaftComputerActionConfirm?>(null) }
    // Computer owner v1: the Transfer owner dialog, or a Make it mine in flight (its failure is a toast).
    var transferOwnerOpen by remember(machineId) { mutableStateOf(false) }
    var claimingOwner by remember(machineId) { mutableStateOf(false) }
    var transferSubmitted by remember(machineId) { mutableStateOf(false) }
    val ownerAction = currentAction?.takeIf { it.action == COMPUTER_ACTION_OWNER }
    val ownerSaving = ownerAction?.inProgress == true
    val ownerFailed = ownerAction != null && !ownerAction.inProgress && ownerAction.hasComputerActionError()
    val showErrorToast = rememberRaftErrorToast()
    val makeMineFailed = stringResource(Res.string.settings_computers_owner_make_mine_failed)
    LaunchedEffect(ownerSaving, ownerFailed) {
        if (ownerSaving) return@LaunchedEffect
        // Web: a save closes the dialog; a failed one keeps it open saying so.
        if (transferOwnerOpen && transferSubmitted && ownerAction != null && !ownerFailed) transferOwnerOpen = false
        if (claimingOwner) {
            claimingOwner = false
            if (ownerFailed) {
                val traceId = ownerAction.screenError?.traceId ?: ownerAction.permissionBlocker?.traceId
                showErrorToast(makeMineFailed, traceId, RaftToastIntent.Error)
            }
        }
    }
    val nowMillis = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: defaultNowMillis()
    val upgrade = raftComputerUpgradeModel(snapshot.computer, computerControl, nowMillis)
    val copyCommand: (String) -> Boolean =
        onCopyCommand ?: { command ->
            val trimmed = command.trim()
            if (trimmed.isEmpty()) {
                false
            } else {
                runCatching {
                    onIntent(SharedSettingsIntent.CopyComputerCommand(trimmed))
                    true
                }.getOrDefault(false)
            }
        }
    val controls =
        RaftComputerControlsContext(
            computer = snapshot.computer,
            upgrade = upgrade,
            restart = computerControl.restart,
            canManage = snapshot.canManageMachines,
            commandContext = snapshot.commandContext,
            onRestart = { actionConfirm = RaftComputerActionConfirm.Restart(machineId) },
            onUpgrade = { version -> actionConfirm = RaftComputerActionConfirm.Upgrade(machineId, version) },
            onCopy = { command -> copyCommand(command) },
            onOpenInstallGuide = { onIntent(SharedSettingsIntent.OpenComputerInstallGuide) },
            assignedAgentCount = model.assignedAgentCount,
            serverId = serverId,
            onCopyResult = copyCommand,
        )
    // The agents' live state (the members store), for their rows and the bulk toolbar.
    val agentLive =
        snapshot.agents.associate { agent ->
            key(agent.id) { agent.id to raftComputerAgentStatusIndicator(agent, rememberRaftAgentStatusIndicatorState(agentStatusResolver, agent.id)) }
        }
    val agentRunning: (String) -> Boolean = { id -> agentLive[id].raftComputerAgentRunning() }
    val bulkState = remember(machineId) { RaftComputerAgentsBulkState() }
    val bulkScope = rememberCoroutineScope()
    val bulkActions = bulkAgentActions?.takeIf { snapshot.canManageMachines }
    val isOwnAgentOnComputer: (SettingsComputerAgentSnapshot) -> Boolean = { agent ->
        isOwnComputerAgent(
            creatorUserId = agent.creatorUserId ?: agent.memberProfile?.agentCreatorUserId,
            assistantOwnerUserId = agent.assistantOwnerUserId ?: agent.memberProfile?.assistantOwnerUserId,
            currentUserId = snapshot.currentUserId,
        )
    }
    // Web MachineAgentList (slock #20326): whoever a member's own Computer is attached by may
    // force-unbind selected agents owned by other people while the Computer keeps running.
    val canUnbindOthers =
        snapshot.computer.isMemberOwnComputer &&
            snapshot.computer.attachedByCurrentUser &&
            othersAgentsRepository != null &&
            snapshot.agents.any { !isOwnAgentOnComputer(it) }
    var forceUnbindOpen by remember(machineId) { mutableStateOf(false) }
    var forceUnbindBusy by remember(machineId) { mutableStateOf(false) }
    var forceUnbindFailure by remember(machineId) { mutableStateOf<RaftComputerDeleteFailure?>(null) }
    val bulk =
        bulkActions?.let { actions ->
            RaftComputerAgentsBulk(
                state = bulkState,
                computerOnline = snapshot.computer.online,
                running = agentRunning,
                onStart = {
                    bulkState.runLifecycle(bulkScope, actions, snapshot.agents, agentRunning, RaftComputerBulkAction.Start, onBulkAgentsChanged)
                },
                onRetryModel = {
                    (bulkState.receipt as? RaftComputerBulkReceipt.Partial)?.let { partial ->
                        bulkState.modelRequest = RaftComputerBulkModelRequest(partial.unfinished.keys.toList(), retry = partial)
                    }
                },
                canUnbindOthers = canUnbindOthers,
                isOwnAgent = isOwnAgentOnComputer,
                onOpenForceUnbind =
                    if (canUnbindOthers) {
                        {
                            forceUnbindFailure = null
                            forceUnbindOpen = true
                        }
                    } else {
                        null
                    },
            )
        }
    // Agents that left this computer leave the selection (web's stale-id cleanup).
    val agentIds = snapshot.agents.map { it.id }
    LaunchedEffect(agentIds) {
        bulkState.selected = bulkState.selected.filterTo(mutableSetOf()) { it in agentIds }
    }
    // Back leaves select mode first.
    val detailBackState = LocalRaftComputerDetailBackState.current
    val bulkSelecting = bulk != null && bulkState.selectionMode
    DisposableEffect(detailBackState, bulkSelecting, bulkState) {
        if (detailBackState != null && bulkSelecting) {
            val clear: () -> Unit = { bulkState.clearSelection() }
            detailBackState.clearBulkSelection = clear
            onDispose {
                if (detailBackState.clearBulkSelection === clear) {
                    detailBackState.clearBulkSelection = null
                }
            }
        } else {
            onDispose {}
        }
    }
    RaftBackHandler(enabled = bulkSelecting, label = "computer_agents_select") { bulkState.clearSelection() }
    val showResourcesSection = raftComputerDetailShowsResourcesSection(computer)
    LazyColumn(Modifier.fillMaxSize().raftSafeAreaHorizontalPadding()) {
        item(key = "header") {
            RaftComputerDetailHeader(
                computer = computer,
                sameMachinePeerNames = model.sameMachinePeerNames,
                onOpenMigrationLog = onOpenMigrationLog,
                members = ownerMembers,
                currentUserId = snapshot.currentUserId,
            )
        }
        item(key = "version-notice") { RaftComputerVersionNotice(controls) }
        if (computer.diskLow) {
            computer.disk?.let { disk ->
                item(key = "disk-low") { RaftComputerDiskLowBanner(disk) }
            }
        }
        raftComputerMemoryLimitNotApplied(snapshot.computer)?.let { scopes ->
            item(key = "memory-limit-not-applied") { RaftComputerMemoryLimitNotAppliedBanner(scopes) }
        }
        refreshErrorCode?.let { code -> item(key = "refresh-error") { RaftComputersRefreshErrorBanner(code) } }
        currentAction
            // Owner failures show in the dialog/toast; workspace scan failures show in the workspaces banner (slock #16502).
            ?.takeIf {
                !it.inProgress &&
                    it.hasComputerActionError() &&
                    it.action != COMPUTER_ACTION_OWNER &&
                    it.action != COMPUTER_ACTION_SCAN_WORKSPACES
            }
            ?.let { failed ->
                item(key = "action-error") { RaftComputerActionErrorBanner(failed) }
            }
        // Web MachineDetailPanel order: Resources (Disk & Memory, online only), Name, Description, Info, Agents, Workspaces, Actions.
        if (showResourcesSection) {
            item(key = "resources") { RaftComputerDetailResourcesSection(computer) }
        }
        item(key = "name") {
            RaftComputerEditableSection(
                key = machineId,
                title = stringResource(Res.string.settings_computers_section_name),
                editLabel = stringResource(Res.string.settings_computers_edit_name),
                canEdit = canEdit,
                value = computer.name,
                emptyText = null,
                label = stringResource(Res.string.settings_computers_label_name),
                placeholder = stringResource(Res.string.settings_computers_placeholder_name),
                multiline = false,
                allowBlank = false,
                saveState = currentAction?.takeIf { it.action == COMPUTER_ACTION_RENAME },
                onSave = { onIntent(SharedSettingsIntent.RenameComputer(SettingsComputerRenameRequest(machineId, it))) },
            )
        }
        item(key = "description") {
            RaftComputerEditableSection(
                key = machineId,
                title = stringResource(Res.string.settings_computers_section_description),
                editLabel = stringResource(Res.string.settings_computers_edit_description),
                canEdit = canEdit,
                value = computer.description.orEmpty(),
                emptyText = stringResource(Res.string.settings_computers_state_no_description),
                label = stringResource(Res.string.settings_computers_label_description),
                placeholder = stringResource(Res.string.settings_computers_placeholder_description),
                multiline = true,
                allowBlank = true,
                maxLength = RAFT_COMPUTER_DESCRIPTION_MAX_LENGTH,
                saveState = currentAction?.takeIf { it.action == COMPUTER_ACTION_DESCRIPTION },
                onSave = {
                    onIntent(SharedSettingsIntent.UpdateComputerDescription(SettingsComputerDescriptionUpdateRequest(machineId, it)))
                },
            )
        }
        item(key = "info") {
            RaftSection(title = stringResource(Res.string.settings_computers_section_info)) {
                // Web MachineInfoSection: stacked facts (label above value), then Created, Creator
                // and Owner side by side, wrapping (`flex flex-wrap gap-x-8 gap-y-3`).
                RaftDescriptionList(direction = RaftDescriptionListDirection.Vertical) {
                    Item(stringResource(Res.string.settings_computers_label_os), snapshot.computer.platform?.takeIf { it.isNotBlank() })
                    Item(stringResource(Res.string.settings_computers_label_version), raftComputerVersionLine(computer), mono = true)
                    RaftComputerUptimeSlowdownNotice(snapshot.computer, canControl = model.canControl)
                    // Web MachineRuntimeChips: the detected runtimes (and the ones this computer
                    // predates); the not-installed ones only after "Show all supported".
                    // Web MachineDetailPanel / MachineInfoSection (slock #18922): one rescan for the
                    // detection line's Retry and the Rescan beside the label; an older Computer
                    // (no runtimeDetection) ends its wait as done, and a change of online status
                    // ends a rescan too.
                    val runtimeDetection = snapshot.computer.runtimeDetection
                    val runtimeRescan =
                        rememberComputerRuntimeRescanController(
                            machineId = machineId,
                            answerKey = computerRuntimeRescanPageAnswerKey(runtimeDetection, computer.online, snapshot.computer.statusVersion),
                            answers = runtimeDetection != null,
                            onRescan = onRescanRuntimes,
                        )
                    // Endpoint-equivalent eligibility (the rescan route: controller or editMachines) is canEdit.
                    val rescanShown = computerRuntimeRescanShown(computer.online, canEdit, runtimeDetection, runtimeRescan?.state)
                    Item(
                        stringResource(Res.string.settings_computers_label_runtimes),
                        termAccessory =
                            if (runtimeRescan != null && rescanShown) {
                                { ComputerRuntimeRescanButton(runtimeRescan) }
                            } else {
                                null
                            },
                    ) {
                        val chips = raftComputerRuntimeChips(computer.runtimes, runtimeCatalog)
                        val hasNotInstalled = chips.any { it.availability == RaftComputerRuntimeAvailability.NotInstalled }
                        val hasDetectedCard =
                            chips.any { chip ->
                                chip.availability == RaftComputerRuntimeAvailability.Detected &&
                                    (RuntimeAccountUsageProvider.forRuntime(chip.id) != null || computerRuntimeCardAuthRuntime(chip.id) != null)
                            }
                        var showAllRuntimes by remember(machineId) { mutableStateOf(false) }
                        // Install (slock #15214) & broken-CLI upgrade warnings (slock #18017): resolve
                        // runtime access once needed (a detected runtime chip, expanded not-installed
                        // chips, or provided by the host) and keep it resolved for this Computer so
                        // hiding not-installed chips or a post-failure rescan removing the broken
                        // runtime keeps Install progress and broken-CLI reinstall guidance visible.
                        var installShown by remember(machineId) { mutableStateOf(false) }
                        if (showAllRuntimes) installShown = true
                        var runtimeAccessResolved by remember(machineId) { mutableStateOf(false) }
                        val providedRuntimeAccess = LocalMembersRuntimeAccountUsageAccess.current
                        if (canEdit && (hasDetectedCard || (hasNotInstalled && installShown) || providedRuntimeAccess != null)) {
                            runtimeAccessResolved = true
                        }
                        val runtimeAccess =
                            if (canEdit && runtimeAccessResolved) {
                                providedRuntimeAccess ?: rememberShellRuntimeAccountUsageAccess()
                            } else {
                                null
                            }
                        val installAccess = if (canEdit && hasNotInstalled && installShown) runtimeAccess else null
                        val install = rememberComputerRuntimeInstallController(installAccess, machineId, readNow = showAllRuntimes)
                        // #587 site 4 (slock #16477): pending or incomplete runtime detection above the chips.
                        ComputerRuntimeDetectionLine(
                            online = computer.online,
                            detection = runtimeDetection,
                            canRescan = canEdit,
                            runtimeCatalog = runtimeCatalog,
                            controller = runtimeRescan,
                        )
                        // Usage runtimes open their account usage (web RuntimeAccountUsageGateChip).
                        ComputerRuntimeUsageChips(
                            chips.filter { showAllRuntimes || it.availability != RaftComputerRuntimeAvailability.NotInstalled },
                            machineId,
                            enabled = canEdit,
                            runtimeVersions = snapshot.computer.runtimeVersions,
                            computerName = computer.name,
                            agents = snapshot.agents,
                            runtimeReadiness = snapshot.computer.readiness?.runtimes.orEmpty(),
                            runtimeCatalog = runtimeCatalog,
                        ) { chip ->
                            val installAs = install?.takeIf { chip.availability == RaftComputerRuntimeAvailability.NotInstalled }?.installableAs(chip.id)
                            if (install != null && installAs != null) {
                                ComputerRuntimeInstallChip(
                                    label = chip.name + stringResource(Res.string.agent_create_suffix_not_installed),
                                    raftRuntimeId = chip.id,
                                    runtimeName = chip.name,
                                    installAs = installAs,
                                    controller = install,
                                )
                            } else {
                                RaftComputerRuntimeBadge(chip)
                            }
                        }
                        if (hasNotInstalled) {
                            RaftTextLink(
                                text =
                                    stringResource(
                                        if (showAllRuntimes) {
                                            Res.string.settings_computers_runtime_show_installed_only
                                        } else {
                                            Res.string.settings_computers_runtime_show_all_supported
                                        }
                                    ),
                                onClick = { showAllRuntimes = !showAllRuntimes },
                                style = RaftTheme.typography.footnote,
                            )
                        }
                        if (install != null) ComputerRuntimeInstallStatus(install, computer.name, installAccess?.auth?.openUrl ?: {})
                        if (runtimeAccess != null) {
                            ComputerRuntimeBrokenUpgradeOutcomes(
                                access = runtimeAccess,
                                machineId = machineId,
                                detectedRuntimeIds = computer.runtimes,
                                runtimeCatalog = runtimeCatalog,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RaftDescriptionList(direction = RaftDescriptionListDirection.Vertical) {
                        // Web: the date it was created ("Oct 22, 2026"), as on an agent's page.
                        Item(stringResource(Res.string.settings_computers_label_created), raftComputerCreatedDate(model.createdAt), mono = true)
                    }
                    // Web: managed Computers name who attached them ("Attached by" / 授权人) beside Created; raw daemons don't.
                    if (model.showsCreator) {
                        RaftDescriptionList(direction = RaftDescriptionListDirection.Vertical) {
                            Item(stringResource(Res.string.settings_computers_label_attached_by)) {
                                val creator = model.creator
                                if (creator != null) {
                                    RaftComputerCreatorLink(creator, onClick = { onOpenCreator(creator) })
                                    RaftComputerHandoverButton(
                                        computerName = computer.name,
                                        serverSlug = snapshot.commandContext?.serverSlug.orEmpty(),
                                        attacher = creator,
                                        registrantMoves = snapshot.computer.creatorUserId?.trim() == creator.id,
                                        currentUserId = snapshot.currentUserId,
                                        members = ownerMembers,
                                        handoverState = handoverState,
                                        onDesignate = onDesignateHandover,
                                    )
                                } else {
                                    RaftText(
                                        stringResource(Res.string.settings_computers_state_no_attacher),
                                        style = RaftTheme.typography.callout,
                                        color = RaftTheme.colors.foregroundHint,
                                    )
                                }
                            }
                        }
                    }
                    // Computer owner v1 (web ComputerOwnerField): who Raft records as its owner, or Public.
                    RaftDescriptionList(direction = RaftDescriptionListDirection.Vertical) {
                        Item(stringResource(Res.string.settings_computers_label_owner)) {
                            RaftComputerOwnerField(
                                owner = model.owner,
                                canTransfer = model.canTransferOwner,
                                canClaim = model.canClaimOwner,
                                claiming = claimingOwner && ownerSaving,
                                onOpenOwner = onOpenCreator,
                                onTransfer = {
                                    transferSubmitted = false
                                    transferOwnerOpen = true
                                },
                                onClaim = {
                                    val me = snapshot.currentUserId
                                    if (me != null && !ownerSaving) {
                                        claimingOwner = true
                                        onIntent(SharedSettingsIntent.SetComputerOwner(SettingsComputerOwnerRequest(machineId, me)))
                                    }
                                },
                                hasAllowedUsersList = model.hasAllowedUsersList,
                            )
                        }
                    }
                }
                if (snapshot.computer.isComputer && handoverState != null) {
                    RaftComputerHandoverNotice(
                        handoverState = handoverState,
                        currentUserId = snapshot.currentUserId,
                        serverSlug = snapshot.commandContext?.serverSlug.orEmpty(),
                        onCancel = onCancelHandover,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                // Web: an offline Computer's version row links the notes of the version it can move to.
                upgrade.releaseNotes?.takeIf { !snapshot.computer.online }?.let { notes ->
                    Spacer(Modifier.height(8.dp))
                    RaftComputerReleaseNotesLink(notes)
                }
            }
        }
        if (
            placementBinding != null &&
            shouldShowComputerPlacementSection(
                placementBinding.enabled,
                snapshot.computer.isComputer,
                placementBinding.placement,
                membersOwn = placementBinding.membersOwn,
            )
        ) {
            item(key = "computer-placement") {
                RaftComputerPlacementSection(
                    binding = placementBinding,
                    members = ownerMembers,
                    currentUserId = snapshot.currentUserId,
                    serverId = serverId,
                )
            }
        }
        if (shouldShowComputerWorkerRuntimesSection(workerV1Enabled, snapshot.computer)) {
            item(key = "worker-runtimes") {
                RaftComputerWorkerRuntimesSection(
                    computer = snapshot.computer,
                    canClaim = model.canClaimOwner,
                    claiming = claimingOwner && ownerSaving,
                    runtimeCatalog = runtimeCatalog,
                    workerRuntimesState = computerControl.workerRuntimes,
                    onToggleRuntime = { runtime, enabled ->
                        onIntent(
                            SharedSettingsIntent.SetComputerWorkerRuntimes(
                                machineId = machineId,
                                runtime = runtime,
                                enabled = enabled,
                            )
                        )
                    },
                    onClaim = {
                        val me = snapshot.currentUserId
                        if (me != null && !ownerSaving) {
                            claimingOwner = true
                            onIntent(SharedSettingsIntent.SetComputerOwner(SettingsComputerOwnerRequest(machineId, me)))
                        }
                    },
                )
            }
        }
        if (
            shouldShowComputerPrivateNetworkSection(
                isComputer = snapshot.computer.isComputer,
                grants = privateNetworkGrants,
                isMemberOwnComputer = snapshot.computer.isMemberOwnComputer,
            )
        ) {
            item(key = "private-network") {
                RaftComputerPrivateNetworkSection(grants = privateNetworkGrants)
            }
        }
        item(key = "connection") { RaftComputerConnectionSection(controls) }
        item(key = "agents") {
            val canCreateHere = snapshot.computer.canCreateAgents ?: snapshot.canManageMachines
            RaftComputerAgentsSection(
                snapshot,
                agentLive,
                onOpenAgent,
                onCreateAgent = onCreateAgent?.takeIf { canCreateHere },
                bulk = bulk,
                canStopProcJobs = model.canControl && snapshot.computer.online && onStopProcJob != null,
                procJobsByAgent = procJobsByAgent,
                onStopProcJob = onStopProcJob,
                serverId = serverId,
            )
        }
        item(key = "workspaces") {
            RaftComputerWorkspacesSection(
                snapshot = snapshot,
                scanning =
                    actionState?.let { it.action == COMPUTER_ACTION_SCAN_WORKSPACES && it.itemId == machineId && it.inProgress } == true,
                onScan = { onIntent(SharedSettingsIntent.ScanComputerWorkspaces(machineId)) },
            )
        }
        // Like the web, key rotation is not offered here.
        if (snapshot.canManageMachines) {
            item(key = "actions") {
                RaftSection(title = stringResource(Res.string.settings_computers_section_actions)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Remote restart / upgrade: managed Computers only, and only online (an offline
                        // Computer's way back is the connection section's recovery commands).
                        if (snapshot.computer.isComputer && snapshot.computer.online) RaftComputerServiceCard(controls)
                        if (snapshot.computer.isComputer) RaftComputerRecoveryGuideCard(controls)
                        if (canRemove) {
                            val deleting =
                                actionState?.let { it.action == COMPUTER_ACTION_DELETE && it.itemId == machineId && it.inProgress } == true
                            RaftCard(
                                title = stringResource(Res.string.settings_computers_delete_title),
                                description = stringResource(Res.string.settings_computers_delete_detail),
                            ) {
                                RaftButton(
                                    text = stringResource(Res.string.settings_computers_delete_action),
                                    onClick = { confirmDelete = true },
                                    variant = RaftButtonVariant.Danger,
                                    loading = deleting,
                                    loadingLabel = stringResource(Res.string.settings_computers_delete_busy),
                                    leadingIcon = { RaftComputersIcon(RaftLucideIconName.Trash2) },
                                )
                            }
                        }
                    }
                }
            }
        }
        item(key = "bottom") { Spacer(Modifier.height(bottomContentPadding)) }
    }
    if (transferOwnerOpen) {
        val ownerUserId = snapshot.computer.ownerUserId
        RaftTransferComputerOwnerDialog(
            computerName = computer.name,
            ownerUserId = ownerUserId,
            candidates = remember(ownerMembers, ownerUserId, snapshot.currentUserId) {
                raftComputerOwnerCandidates(ownerMembers, ownerUserId, snapshot.currentUserId)
            },
            saving = ownerSaving && !claimingOwner,
            failed = ownerFailed && transferSubmitted && !claimingOwner,
            onTransfer = { next ->
                transferSubmitted = true
                onIntent(SharedSettingsIntent.SetComputerOwner(SettingsComputerOwnerRequest(machineId, next)))
            },
            onDismiss = { transferOwnerOpen = false },
            hasAllowedUsersList = model.hasAllowedUsersList,
        )
    }
    if (bulk != null && bulkActions != null) {
        if (bulkState.resetOptionsOpen) {
            RaftComputerBulkResetDialog(bulkState, count = bulkState.selected.size) {
                bulkState.runLifecycle(bulkScope, bulkActions, snapshot.agents, agentRunning, bulkState.resetAction, onBulkAgentsChanged)
            }
        }
        if (bulkState.stopConfirmOpen) {
            RaftComputerBulkStopDialog(
                bulkState,
                onlineCount = snapshot.agents.count { it.id in bulkState.selected && agentRunning(it.id) },
            ) {
                bulkState.runLifecycle(bulkScope, bulkActions, snapshot.agents, agentRunning, RaftComputerBulkAction.Stop, onBulkAgentsChanged)
            }
        }
        bulkState.modelRequest?.let { request ->
            val chosen = snapshot.agents.filter { it.id in request.agentIds }
            if (chosen.isEmpty()) {
                LaunchedEffect(request) { bulkState.modelRequest = null }
            } else {
                RaftComputerBulkChangeModelDialog(
                    request = request,
                    agents = chosen,
                    computerRuntimes = snapshot.computer.runtimes,
                    running = agentRunning,
                    actions = bulkActions,
                    scope = bulkScope,
                    onOpenAgent = onOpenAgent,
                    onClose = { bulkState.modelRequest = null },
                    onFinished = { receipt ->
                        bulkState.receipt = receipt
                        bulkState.modelRequest = null
                        bulkState.clearSelection()
                        onBulkAgentsChanged()
                    },
                    serverId = serverId,
                    machineId = machineId,
                    modelChangeDropsSession =
                        build.raft.app.data.raftBulkModelChangeStartsNewSession(
                            online = snapshot.computer.online,
                            computerVersion = snapshot.computer.computerVersion,
                            daemonVersion = snapshot.computer.daemonVersion,
                        ),
                )
            }
        }
        if (forceUnbindOpen && othersAgentsRepository != null) {
            val ownerMembersById = remember(ownerMembers) { ownerMembers.associateBy { it.id.value.trim() } }
            val unbindTargets =
                remember(snapshot.agents, bulkState.selected, ownerMembersById, snapshot.currentUserId) {
                    snapshot.agents
                        .filter { it.id in bulkState.selected && !isOwnAgentOnComputer(it) }
                        .map { agent ->
                            val ownerId = (agent.creatorUserId ?: agent.memberProfile?.agentCreatorUserId)?.trim()?.takeIf { it.isNotEmpty() }
                            val ownerProfile = ownerId?.let(ownerMembersById::get)
                            val ownerName =
                                ownerProfile?.let { it.displayName.trim().ifBlank { it.handle.trim() } }?.takeIf { it.isNotEmpty() }
                                    ?: agent.ownerLabel?.trim()?.takeIf { it.isNotEmpty() }
                                    ?: ownerId
                            ComputerOthersAgent(
                                id = agent.id,
                                name = agent.name,
                                owner = ownerId?.let { ComputerAgentOwner(id = it, name = ownerName ?: it) },
                                ownerNotifiedAt = null,
                                ownerNextNotifyAt = null,
                                personalAssistant =
                                    !agent.assistantOwnerUserId.isNullOrBlank() ||
                                        !agent.memberProfile?.assistantOwnerUserId.isNullOrBlank(),
                            )
                        }
                }
            if (unbindTargets.isEmpty()) {
                LaunchedEffect(Unit) { forceUnbindOpen = false }
            } else {
                ForceUnbindAgentsDialog(
                    computerName = computer.name,
                    agents = unbindTargets,
                    busy = forceUnbindBusy,
                    failure = forceUnbindFailure,
                    confirmLabel = stringResource(Res.string.settings_computers_force_unbind_action),
                    onConfirm = {
                        val targetServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId) ?: return@ForceUnbindAgentsDialog
                        if (forceUnbindBusy) return@ForceUnbindAgentsDialog
                        forceUnbindBusy = true
                        forceUnbindFailure = null
                        bulkScope.launch {
                            val result =
                                othersAgentsRepository.unbindOthersAgents(
                                    serverId = targetServerId,
                                    machineId = machineId,
                                    agentIds = unbindTargets.map { it.id },
                                )
                            forceUnbindBusy = false
                            when (result) {
                                is DataResult.Content -> {
                                    forceUnbindOpen = false
                                    bulkState.clearSelection()
                                    onBulkAgentsChanged()
                                }
                                is DataResult.Error -> {
                                    forceUnbindFailure =
                                        RaftComputerDeleteFailure.Server(
                                            message = result.error.serverMessage,
                                            serverCode = result.error.serverCode,
                                            httpStatus = null,
                                            traceId = result.error.traceId,
                                        )
                                }
                                else -> {
                                    forceUnbindFailure =
                                        RaftComputerDeleteFailure.Server(
                                            message = null,
                                            serverCode = null,
                                            httpStatus = null,
                                            traceId = null,
                                        )
                                }
                            }
                        }
                    },
                    onBack = {
                        if (!forceUnbindBusy) {
                            forceUnbindOpen = false
                            forceUnbindFailure = null
                        }
                    },
                )
            }
        }
    }
    actionConfirm?.let { confirm ->
        // Web: the question goes once the action stops being offered (offline, a restart running).
        if (!snapshot.computer.online || computerControl.restart?.machineId == machineId) {
            actionConfirm = null
        } else {
            RaftComputerActionConfirmDialog(
                confirm = confirm,
                name = computer.name,
                agentCount = model.assignedAgentCount,
                onConfirm = {
                    actionConfirm = null
                    onIntent(confirm.intent())
                },
                onDismiss = { actionConfirm = null },
            )
        }
    }
    if (confirmDelete) {
        if (othersAgentsRepository != null) {
            RaftComputerDeleteFlowDialog(
                serverId = serverId?.let(::ServerId),
                machineId = machineId,
                computerName = computer.name,
                isComputer = snapshot.computer.isComputer,
                attachedByCurrentUser = snapshot.computer.attachedByCurrentUser,
                agents =
                    snapshot.agents.map { agent ->
                        RaftComputerDeleteAgentRef(
                            creatorUserId = agent.creatorUserId ?: agent.memberProfile?.agentCreatorUserId,
                            assistantOwnerUserId = agent.assistantOwnerUserId ?: agent.memberProfile?.assistantOwnerUserId,
                        )
                    },
                currentUserId = snapshot.currentUserId,
                repository = othersAgentsRepository,
                onDeleted = {
                    confirmDelete = false
                    onIntent(SharedSettingsIntent.ForgetDeletedComputer(machineId))
                },
                onDismiss = { confirmDelete = false },
            )
        } else {
            RaftComputerDeleteDialog(
                name = computer.name,
                agentCount = model.assignedAgentCount,
                onConfirm = {
                    confirmDelete = false
                    onIntent(SharedSettingsIntent.DeleteComputer(machineId))
                },
                onDismiss = { confirmDelete = false },
            )
        }
    }
}

/** A Computer's Restart or Upgrade waiting for its confirmation ([RaftComputerActionConfirmDialog]). */
internal sealed interface RaftComputerActionConfirm {
    val machineId: String

    fun intent(): SharedSettingsIntent

    data class Restart(override val machineId: String) : RaftComputerActionConfirm {
        override fun intent(): SharedSettingsIntent = SharedSettingsIntent.RestartComputer(machineId)
    }

    data class Upgrade(override val machineId: String, val version: String) : RaftComputerActionConfirm {
        override fun intent(): SharedSettingsIntent = SharedSettingsIntent.UpgradeComputer(machineId, version)
    }
}

/**
 * Web `ComputerActionConfirms`, wherever Restart and Upgrade are offered (the Computer page, a card
 * and its ⋯): both restart the Computer, so every agent on it disconnects until it is back. Orange
 * (Warning): disruptive, and the agents come back on their own.
 */
@Composable
internal fun RaftComputerActionConfirmDialog(
    confirm: RaftComputerActionConfirm,
    name: String,
    agentCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title: String
    val message: String
    val label: String
    when (confirm) {
        is RaftComputerActionConfirm.Restart -> {
            title = stringResource(Res.string.settings_computers_restart_confirm_title)
            message =
                when (agentCount) {
                    0 -> stringResource(Res.string.settings_computers_restart_confirm_message_none, name)
                    1 -> stringResource(Res.string.settings_computers_restart_confirm_message_one, name, agentCount)
                    else -> stringResource(Res.string.settings_computers_restart_confirm_message_many, name, agentCount)
                }
            label = stringResource(Res.string.settings_computers_restart)
        }
        is RaftComputerActionConfirm.Upgrade -> {
            title = stringResource(Res.string.settings_computers_upgrade_to_version, confirm.version)
            message =
                when (agentCount) {
                    0 -> stringResource(Res.string.settings_computers_upgrade_confirm_message_none, name, confirm.version)
                    1 -> stringResource(Res.string.settings_computers_upgrade_confirm_message_one, name, confirm.version, agentCount)
                    else -> stringResource(Res.string.settings_computers_upgrade_confirm_message_many, name, confirm.version, agentCount)
                }
            label = stringResource(Res.string.settings_computers_upgrade_confirm)
        }
    }
    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        description = message,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
            )
            RaftButton(
                text = label,
                onClick = onConfirm,
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                leadingIcon = { RaftComputersIcon(RaftLucideIconName.TriangleAlert, size = 14.dp) },
            )
        },
    )
}

/**
 * Web `DeleteComputerDialog`, from the Computer page and a card's ⋯: a computer with agents on it
 * gets the "cannot delete" notice (the server would refuse it), otherwise the destructive confirm
 * naming it. Other people's agents on one's own computer (revoke the key, notify or force unbind)
 * are not here yet: the server's refusal shows as the page's error, with its trace ID.
 */
@Composable
internal fun RaftComputerDeleteDialog(name: String, agentCount: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    if (agentCount > 0) {
        RaftDialog(
            onDismissRequest = onDismiss,
            title = stringResource(Res.string.settings_computers_error_title_cannot_delete),
            description =
                if (agentCount == 1) {
                    stringResource(Res.string.settings_computers_cannot_delete_message_one, agentCount)
                } else {
                    stringResource(Res.string.settings_computers_cannot_delete_message_many, agentCount)
                },
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.common_ok),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Lg,
                )
            },
        )
    } else {
        RaftDialog(
            onDismissRequest = onDismiss,
            title = stringResource(Res.string.settings_computers_delete_confirm_title),
            description = stringResource(Res.string.settings_computers_delete_confirm_named, name),
            dismissOnClickOutside = false,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                )
                RaftButton(
                    text = stringResource(Res.string.settings_computers_delete_action),
                    onClick = onConfirm,
                    variant = RaftButtonVariant.Danger,
                    size = RaftButtonSize.Lg,
                    modifier = Modifier.testTag(RaftComputersRackTags.DeleteConfirm),
                )
            },
        )
    }
}

@Composable
private fun RaftComputerRuntimeBadge(chip: RaftComputerRuntimeChip) {
    val suffix =
        when (chip.availability) {
            RaftComputerRuntimeAvailability.Detected -> ""
            RaftComputerRuntimeAvailability.NotInstalled -> stringResource(Res.string.agent_create_suffix_not_installed)
            RaftComputerRuntimeAvailability.UpdateComputer -> stringResource(Res.string.settings_computers_runtime_suffix_update_computer)
        }
    RaftBadge(
        text = chip.name + suffix,
        // Long press copies the runtime name without the "(not installed)" style suffix.
        modifier = Modifier.raftCopyable(chip.name),
        appearance = RaftBadgeAppearance.Soft,
        // "(update required)" is orange like "(not signed in)": it won't run until someone updates
        // the Computer (raft-design patterns/status.md; web #14585). Not installed stays muted.
        variant =
            when (chip.availability) {
                RaftComputerRuntimeAvailability.Detected -> RaftBadgeVariant.Information
                RaftComputerRuntimeAvailability.UpdateComputer -> RaftBadgeVariant.Warning
                RaftComputerRuntimeAvailability.NotInstalled -> RaftBadgeVariant.Muted
            },
    )
}

/**
 * Web MachineDetailPanel creator link: the person's 19dp avatar, their name in semibold and
 * `@name` in mono hint ink, 6dp apart, as one frameless button that opens their profile. The
 * 6dp side padding is pulled back out so the avatar lines up with the other values.
 */
@Composable
internal fun RaftComputerCreatorLink(creator: RaftComputerCreatorModel, onClick: () -> Unit) {
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Row(
        modifier =
            Modifier
                .offset(x = (-6).dp)
                .clip(shape)
                .raftClickable(onClick = onClick, shape = shape, tier = RaftHoverTier.None)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftComputerCreatorAvatar(creator)
        RaftText(
            creator.displayName,
            modifier = Modifier.weight(1f, fill = false),
            style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
            color = RaftTheme.colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        RaftText(
            stringResource(Res.string.settings_computers_creator_handle, creator.name),
            style = RaftTheme.typography.monoMeta,
            color = RaftTheme.colors.foregroundHint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A person's avatar: their uploaded photo, else (also when it fails) the placeholder person. */
@Composable
private fun RaftComputerCreatorAvatar(creator: RaftComputerCreatorModel) {
    RaftAppAvatarSticker(
        kind = RaftAvatarKind.Human,
        avatarWireValue = creator.avatarWireValue,
        label = "",
        size = RaftAvatarSize.Xs,
        cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Human, creator.id),
    )
}

/** A created timestamp as a date in the viewer's zone, or null when there is none. */
@Composable
private fun raftComputerCreatedDate(createdAt: String?): String? {
    val value = createdAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return value.membersLocalizedCreatedDateOrNull(currentRaftEffectiveDateTimeContext())
}

internal const val RAFT_COMPUTER_DETAIL_SAME_MACHINE_TAG = "machine-detail-same-machine"
internal const val RAFT_COMPUTER_DETAIL_DISK_LOW_BANNER_TAG = "computer-detail-disk-low-banner"
internal const val RAFT_COMPUTER_DETAIL_RESOURCES_TAG = "computer-detail-resources"
internal const val RAFT_COMPUTER_DETAIL_DISK_TAG = "computer-detail-disk"
internal const val RAFT_COMPUTER_DETAIL_MEMORY_TAG = "computer-detail-memory"
internal const val RAFT_COMPUTER_DETAIL_DISK_DETAIL_TAG = "computer-detail-disk-detail"
internal const val RAFT_COMPUTER_DETAIL_MEMORY_DETAIL_TAG = "computer-detail-memory-detail"

/** Web `MachineDetailPanel` `machine-detail-disk-low` warning banner, directly below the version notice. */
@Composable
private fun RaftComputerDiskLowBanner(disk: RaftComputerResourceMeter) {
    val (free, total) = disk.freeAndTotal(RaftComputerResourceKind.Disk)
    RaftBanner(
        description = stringResource(Res.string.settings_computers_disk_low_banner_body),
        status = RaftBannerStatus.Warning,
        title = stringResource(Res.string.settings_computers_disk_low_banner_title, free, total),
        size = RaftBannerSize.Sm,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag(RAFT_COMPUTER_DETAIL_DISK_LOW_BANNER_TAG),
    )
}

/**
 * Web `MachineResourcesSection` (botiverse/slock #17338): Disk and Memory progress meters with
 * inline free/total sizes in body ink directly under each bar (runtime account usage chips stay in
 * the Info section below). The label column starts at [RaftRackLineLabelWidth] (76dp) and widens
 * for wider localized labels (e.g. Russian) so Disk/Memory labels never clip.
 */
@Composable
private fun RaftComputerDetailResourcesSection(computer: RaftComputerRowModel) {
    val diskLabel = stringResource(Res.string.agent_migration_target_disk)
    val memoryLabel = stringResource(Res.string.agent_migration_target_memory)
    val disk =
        raftRackResourceLine(
            label = diskLabel,
            meter = computer.disk,
            kind = RaftComputerResourceKind.Disk,
            pageLayout = true,
            testTag = RAFT_COMPUTER_DETAIL_DISK_TAG,
            detailTestTag = RAFT_COMPUTER_DETAIL_DISK_DETAIL_TAG,
        )
    val memory =
        raftRackResourceLine(
            label = memoryLabel,
            meter = computer.memory,
            kind = RaftComputerResourceKind.Memory,
            pageLayout = true,
            testTag = RAFT_COMPUTER_DETAIL_MEMORY_TAG,
            detailTestTag = RAFT_COMPUTER_DETAIL_MEMORY_DETAIL_TAG,
        )
    val resources = listOf(disk, memory)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val footnoteStyle = RaftTheme.typography.footnote
    val labelWidth =
        with(density) {
            val widest =
                resources.maxOf { line ->
                    val style = if (line.emphasized) footnoteStyle.copy(fontWeight = FontWeight.Bold) else footnoteStyle
                    measurer.measure(line.label, style = style, maxLines = 1, softWrap = false).size.width.toDp() + 1.dp
                }
            maxOf(RaftRackLineLabelWidth, widest)
        }
    val valueWidth =
        with(density) {
            resources.maxOf { line ->
                measurer.measure(line.value, style = line.valueStyle(), maxLines = 1, softWrap = false).size.width.toDp()
            } + 1.dp
        }
    RaftSection(
        title = stringResource(Res.string.settings_computers_section_resources),
        modifier = Modifier.testTag(RAFT_COMPUTER_DETAIL_RESOURCES_TAG),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            resources.forEach { RaftRackLineRow(it, valueWidth, labelWidth = labelWidth) }
        }
    }
}

@Composable
private fun RaftComputerDetailHeader(
    computer: RaftComputerRowModel,
    sameMachinePeerNames: List<String>,
    onOpenMigrationLog: (() -> Unit)?,
    members: List<MemberProfile> = emptyList(),
    currentUserId: String? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftComputerTile(computer, size = RaftIconTileSize.Lg)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RaftText(
                computer.name,
                style = RaftTheme.typography.headline,
                color = RaftTheme.colors.foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.raftCopyable(computer.name),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftComputerStatus(computer)
                RaftComputerAudience(
                    computerId = computer.id,
                    isMemberOwnComputer = computer.isMemberOwnComputer,
                    allowedUserIds = computer.allowedUserIds,
                    creator = computer.creator,
                    creatorUserId = computer.creatorUserId,
                    members = members,
                    viewerUserId = currentUserId,
                )
                RaftComputerUpdateBadge(computer)
            }
            val meta = listOfNotNull(raftComputerVersionLine(computer), computer.hostDetail).joinToString(" · ")
            if (meta.isNotBlank()) {
                RaftText(meta, style = RaftTheme.typography.monoMeta, color = RaftTheme.colors.foregroundHint)
            }
            computer.lastSeenAt?.let {
                RaftText(raftComputerLastSeen(it), style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundHint)
            }
            // Web MachineDetailPanel (`computer_host_identity_v0`, slock #10082 / #10304):
            // names other Computers sharing `sameMachineGroup`; hidden when alone or flag off.
            val cleanSameMachinePeers = sameMachinePeerNames.map(String::trim).filter(String::isNotEmpty)
            if (cleanSameMachinePeers.isNotEmpty()) {
                val peerNames = memberRemovalImpactJoinLocalized(cleanSameMachinePeers)
                RaftText(
                    stringResource(Res.string.settings_computers_detail_same_machine_as, peerNames),
                    modifier = Modifier.testTag(RAFT_COMPUTER_DETAIL_SAME_MACHINE_TAG),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundHint,
                )
            }
            // Web ComputerMigrationLogLink.
            if (onOpenMigrationLog != null) {
                RaftTextLink(
                    text = stringResource(Res.string.agent_migration_log_view_log),
                    onClick = onOpenMigrationLog,
                    style = RaftTheme.typography.caption,
                )
            }
        }
    }
}

/**
 * A Name / Description section as web MachineDetailPanel draws it: the value as text with a small
 * pencil after the title (only when [canEdit]); the pencil opens the editor ([RaftComputerEditableText]),
 * which goes back to text on Cancel or once its save succeeds. An empty value shows [emptyText] in hint.
 */
@Composable
private fun RaftComputerEditableSection(
    key: String,
    title: String,
    editLabel: String,
    canEdit: Boolean,
    value: String,
    emptyText: String?,
    label: String,
    placeholder: String,
    multiline: Boolean,
    allowBlank: Boolean,
    saveState: SharedSettingsActionState?,
    maxLength: Int? = null,
    onSave: (String) -> Unit,
) {
    val saving = saveState?.inProgress == true
    val failed = saveState?.let { !it.inProgress && it.hasComputerActionError() } == true
    var editing by remember(key) { mutableStateOf(false) }
    var wasSaving by remember(key) { mutableStateOf(saving) }
    LaunchedEffect(saving, failed) {
        if (raftComputerEditorClosesAfterSave(wasSaving = wasSaving, saving = saving, failed = failed)) editing = false
        wasSaving = saving
    }
    val showEditor = canEdit && editing
    val detailBackState = LocalRaftComputerDetailBackState.current
    val editInterceptsBack = showEditor && !saving
    DisposableEffect(detailBackState, editInterceptsBack, key) {
        if (detailBackState != null && editInterceptsBack) {
            val cancel: () -> Unit = { editing = false }
            detailBackState.cancelInlineEdit = cancel
            onDispose {
                if (detailBackState.cancelInlineEdit === cancel) {
                    detailBackState.cancelInlineEdit = null
                }
            }
        } else {
            onDispose {}
        }
    }
    RaftBackHandler(enabled = editInterceptsBack, label = "settings_computer_edit_field") { editing = false }
    RaftSection(
        title = title,
        titleAction =
            if (canEdit && !editing) {
                {
                    RaftIconButton(
                        onClick = { editing = true },
                        tooltip = editLabel,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftIconButtonSize.Md,
                    ) {
                        RaftComputersIcon(RaftLucideIconName.Pencil, size = 14.dp)
                    }
                }
            } else {
                null
            },
    ) {
        if (showEditor) {
            RaftComputerEditableText(
                key = key,
                initial = value,
                label = label,
                placeholder = placeholder,
                multiline = multiline,
                allowBlank = allowBlank,
                saving = saving,
                maxLength = maxLength,
                onSave = onSave,
                onCancel = { editing = false },
            )
        } else {
            val shown = value.takeIf { it.isNotBlank() }
            RaftText(
                shown ?: emptyText.orEmpty(),
                style = RaftTheme.typography.callout,
                color = if (shown == null) RaftTheme.colors.foregroundHint else RaftTheme.colors.foreground,
                // Long press copies the saved value (the name, the description), not the empty hint.
                modifier = Modifier.raftCopyable(shown),
            )
        }
    }
}

@Composable
private fun RaftComputerEditableText(
    key: String,
    initial: String,
    label: String,
    placeholder: String,
    multiline: Boolean,
    allowBlank: Boolean,
    saving: Boolean,
    maxLength: Int? = null,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var value by remember(key) { mutableStateOf(initial) }
    // The saved value the field last adopted. A background reload (realtime, refresh) moves
    // [initial]; the field follows it only while the user has no unsaved edits.
    var baseline by remember(key) { mutableStateOf(initial) }
    LaunchedEffect(key, initial) {
        if (initial != baseline) {
            val next = raftComputerEditableTextAfterReload(current = value, baseline = baseline, incoming = initial)
            if (next != value) value = next
            baseline = initial
        }
    }
    val trimmed = value.trim()
    val changed = trimmed != initial.trim()
    val tooLong = maxLength != null && trimmed.length > maxLength
    val onValueChange: (String) -> Unit = { next -> value = if (maxLength != null) next.take(maxLength) else next }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftField(label = label) {
            if (multiline) {
                RaftTextarea(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = placeholder,
                    enabled = !saving,
                    inputModifier = rememberRaftTextareaEditorModifier(),
                )
            } else {
                // The single-line field is the computer name: no autocorrect (CMP-10674 on iOS).
                RaftTextField(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = placeholder,
                    enabled = !saving,
                    keyboardOptions = RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions,
                )
            }
        }
        // Web: Save (accent) and Cancel, with the description's `n/500` counter at the end.
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftButton(
                text = stringResource(Res.string.common_save),
                // An unchanged value has nothing to save: Save just closes the editor.
                onClick = { if (changed) onSave(trimmed) else onCancel() },
                variant = RaftButtonVariant.Primary,
                enabled = (allowBlank || trimmed.isNotBlank()) && !tooLong,
                loading = saving,
                loadingLabel = stringResource(Res.string.settings_computers_action_saving),
            )
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onCancel,
                enabled = !saving,
            )
            if (maxLength != null) {
                Spacer(Modifier.weight(1f))
                RaftText(
                    "${value.length}/$maxLength",
                    style = RaftTheme.typography.monoMeta,
                    color = if (tooLong) RaftTheme.colors.dangerStrong else RaftTheme.colors.foregroundHint,
                )
            }
        }
    }
}

@Composable
private fun RaftComputerAgentsSection(
    snapshot: SettingsComputerDetailSnapshot,
    agentLive: Map<String, RaftAgentStatusIndicatorState?>,
    onOpenAgent: (SettingsComputerAgentSnapshot) -> Unit,
    /** Web `MachineAgentList`: with `canManageMachines`, an ink-line Create agent in the header, agents or not. */
    onCreateAgent: (() -> Unit)?,
    /** Web's bulk selection, for a viewer with `canManageMachines`; null hides it. */
    bulk: RaftComputerAgentsBulk?,
    /** Web `canControl && machine.status === "online"`: offers Stop on running `raft proc` jobs. */
    canStopProcJobs: Boolean = false,
    procJobsByAgent: Map<String, List<ComputerProcJobSnapshot>> = emptyMap(),
    onStopProcJob: (suspend (ComputerProcJobSnapshot, (ComputerProcJobStopResult) -> Unit) -> Unit)? = null,
    serverId: String? = null,
) {
    val agents = snapshot.agents
    val selecting = bulk?.state?.selectionMode == true
    val selectable = bulk != null && agents.isNotEmpty()
    val createAgent = onCreateAgent?.takeIf { !selecting }
    RaftSection(
        title = stringResource(Res.string.settings_computers_section_agents),
        count = agents.size.takeIf { it > 0 }?.toString(),
        action =
            if (selectable || createAgent != null) {
                {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selectable && bulk != null) RaftComputerAgentsSelectButtons(bulk.state, agents.map { it.id })
                        if (createAgent != null) {
                            RaftButton(
                                text = stringResource(Res.string.settings_computers_action_create_agent),
                                onClick = createAgent,
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                leadingIcon = { RaftComputersIcon(RaftLucideIconName.Plus) },
                            )
                        }
                    }
                }
            } else {
                null
            },
    ) {
        val error = snapshot.agentsError
        when {
            error != null ->
                RaftComputersInlineNotice(
                    title = stringResource(Res.string.settings_computers_error_load_agents),
                    detail = raftComputerErrorCodeMessage(error.computerErrorCode, error.screenError, error.permissionBlocker),
                )
            agents.isEmpty() -> RaftComputersEmptyNote(stringResource(Res.string.settings_computers_empty_agents))
            else ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (bulk != null) {
                        RaftComputerAgentsBulkReceiptBanner(bulk, serverId = serverId, machineId = snapshot.computer.id)
                        RaftComputerAgentsBulkToolbar(bulk, agents)
                    }
                    RaftListRowGroup(Modifier.fillMaxWidth()) {
                        agents.forEachIndexed { index, agent ->
                            key(agent.id) {
                                if (selecting && bulk != null) {
                                    RaftComputerSelectableAgentRow(
                                        agent = agent,
                                        live = agentLive[agent.id],
                                        divider = index > 0,
                                        selected = agent.id in bulk.state.selected,
                                        onToggle = { bulk.state.toggle(agent.id) },
                                        avatar = { RaftComputerAgentAvatar(agent) },
                                        serverId = serverId,
                                        machineId = snapshot.computer.id,
                                    )
                                } else {
                                    RaftComputerAgentRow(
                                        agent = agent,
                                        divider = index > 0,
                                        live = agentLive[agent.id],
                                        onClick = { onOpenAgent(agent) },
                                        serverId = serverId,
                                        machineId = snapshot.computer.id,
                                    )
                                    val agentJobs = procJobsByAgent[agent.id].orEmpty()
                                    if (agentJobs.isNotEmpty()) {
                                        RaftComputerAgentProcJobs(
                                            agentName = agent.name,
                                            jobs = agentJobs,
                                            canStop = canStopProcJobs,
                                            onStop = { job, onOutcome ->
                                                val stop = onStopProcJob
                                                if (stop != null) {
                                                    stop(job, onOutcome)
                                                } else {
                                                    onOutcome(ComputerProcJobStopResult.Error("proc_job_unavailable"))
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
        }
    }
}

/**
 * An agent on this computer, as web `MachineAgentRow` draws it: avatar, name, one
 * "runtime · model" line, and the activity dot with its short text on the right. The row opens
 * the agent; there is no description line and no chevron.
 */
@Composable
private fun RaftComputerAgentRow(
    agent: SettingsComputerAgentSnapshot,
    divider: Boolean,
    live: RaftAgentStatusIndicatorState?,
    onClick: () -> Unit,
    serverId: String? = null,
    machineId: String? = null,
) {
    // Web MachineAgentRow on a phone-width row: a plain Online / Offline is the status light
    // alone; anything else (an error, a block, an attention state, what it is working on) keeps
    // its words, on a line under the runtime · model line.
    val holdingReadiness = effectiveHoldingReadiness(live)
    val readinessCopy = rememberAgentReadinessDisplayCopy(live)
    val attentionParts = rememberAgentAttentionParts(live)
    val statusText =
        attentionParts?.fullText
            ?: readinessCopy?.title
            ?: live?.localizedMemberStatusLabel(withDetail = true)
    val plainPresence =
        statusText == null ||
            statusText == stringResource(Res.string.member_row_status_online) ||
            statusText == stringResource(Res.string.member_row_status_offline) ||
            statusText == stringResource(Res.string.member_row_status_likely_online)
    build.raft.app.data.RaftModelLabelCatalogs.observeCatalog(serverId)
    build.raft.app.data.RaftRuntimeCatalogNames.observeCatalogs()
    RaftListRow(
        title = agent.name,
        onClick = onClick,
        divider = divider,
        subtitle = raftComputerAgentIdentityLabel(agent.runtime, agent.model, serverId = serverId, machineId = machineId),
        description = statusText?.takeIf { !plainPresence },
        descriptionMaxLines = 3,
        leading = { RaftComputerAgentAvatar(agent) },
        trailing = if (live != null) { { RaftStatusIndicator(color = holdingReadiness?.dotColor() ?: live.color, size = 10.dp) } } else null,
    )
}

/**
 * SSOT audit: the row's status is the live activity from the members store only, like every
 * Home surface ([projectHomeAgentStatusIndicatorState]). Until that store has observed the
 * agent the row is neutral (no dot, no text): the agents-list `status` is the lifecycle column
 * (active / inactive), not liveness, and must not paint Online / Offline.
 */
internal fun raftComputerAgentStatusIndicator(
    agent: SettingsComputerAgentSnapshot,
    live: RaftAgentStatusIndicatorState?,
): RaftAgentStatusIndicatorState? =
    projectHomeAgentStatusIndicatorState(showPresence = true, memberId = agent.id, canonicalState = live)

/**
 * An agent on this computer: its own avatar (pixel avatar or photo) in the agent sticker,
 * as the Members list draws it; an agent with none, or whose image fails, wears the default
 * pixel robot, as web `AgentAvatar` does ([RaftAvatarKind.Agent]).
 */
@Composable
private fun RaftComputerAgentAvatar(agent: SettingsComputerAgentSnapshot) {
    RaftAppAvatarSticker(
        kind = RaftAvatarKind.Agent,
        avatarWireValue = agent.raftComputerAgentAvatarWireValue(),
        label = agent.name,
        size = RaftAvatarSize.Md,
        cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Agent, agent.id),
    )
}

internal const val COMPUTER_WORKSPACES_REFRESH_TAG = "computer-workspaces-refresh"
internal const val COMPUTER_WORKSPACES_ERROR_TAG = "computer-workspaces-error"
internal const val COMPUTER_WORKSPACES_RETRY_TAG = "computer-workspaces-retry"

/**
 * Web `WorkspacesSection` (`#587 site 7`, slock `#16502`): read by hand, never on open.
 * On desktop/wide screens a ghost Refresh icon button sits right of the heading; on phones
 * pull-to-refresh on the Computer page reads them and the prompt says to pull. A failed scan shows
 * a warning banner with Retry above any kept list.
 */
@Composable
internal fun RaftComputerWorkspacesSection(
    snapshot: SettingsComputerDetailSnapshot,
    scanning: Boolean,
    onScan: () -> Unit,
    phonePullToRefresh: Boolean = raftPlatformPullToRefreshStyle() != RaftPullToRefreshStyle.None && !raftWindowWide(),
) {
    RaftSection(
        title = stringResource(Res.string.settings_computers_section_workspaces),
        // Web WorkspacesSection: a FolderOpen before the heading.
        icon = { RaftComputersIcon(RaftLucideIconName.FolderOpen, size = 14.dp) },
        count = snapshot.workspaces.size.takeIf { snapshot.workspacesScanned && it > 0 }?.toString(),
        action =
            if (phonePullToRefresh) {
                null
            } else {
                {
                    RaftIconButton(
                        onClick = onScan,
                        modifier = Modifier.testTag(COMPUTER_WORKSPACES_REFRESH_TAG),
                        tooltip = stringResource(Res.string.settings_computers_workspaces_refresh),
                        contentDescription = stringResource(Res.string.settings_computers_workspaces_refresh_label),
                        variant = RaftButtonVariant.Ghost,
                        size = RaftIconButtonSize.Md,
                        loading = scanning,
                        loadingLabel = stringResource(Res.string.status_line_refreshing),
                    ) {
                        RaftComputersIcon(RaftLucideIconName.RefreshCw)
                    }
                }
            },
    ) {
        val error = snapshot.workspacesError
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (error != null) {
                RaftBanner(
                    description = stringResource(Res.string.settings_computers_workspaces_scan_failed),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(COMPUTER_WORKSPACES_ERROR_TAG),
                    action = {
                        RaftButton(
                            text = stringResource(Res.string.status_line_retry),
                            onClick = onScan,
                            modifier = Modifier.testTag(COMPUTER_WORKSPACES_RETRY_TAG),
                            variant = RaftButtonVariant.Ghost,
                            size = RaftButtonSize.Md,
                            loading = scanning,
                            loadingLabel = stringResource(Res.string.status_line_refreshing),
                        )
                    },
                )
            }
            when {
                !snapshot.workspacesScanned ->
                    if (scanning && error == null) {
                        RaftComputersEmptyNote(stringResource(Res.string.status_line_refreshing))
                    } else if (error == null) {
                        RaftComputersEmptyNote(
                            stringResource(
                                if (phonePullToRefresh) {
                                    Res.string.settings_computers_workspaces_prompt_pull
                                } else {
                                    Res.string.settings_computers_workspaces_prompt_refresh
                                }
                            )
                        )
                    }
                snapshot.workspaces.isEmpty() ->
                    RaftComputersEmptyNote(stringResource(Res.string.settings_computers_empty_workspaces))
                else ->
                    RaftListRowGroup(Modifier.fillMaxWidth()) {
                        snapshot.workspaces.forEachIndexed { index, workspace ->
                            RaftComputerWorkspaceRow(workspace, divider = index > 0)
                        }
                    }
            }
        }
    }
}

@Composable
private fun RaftComputerWorkspaceRow(workspace: SettingsComputerWorkspaceSnapshot, divider: Boolean) {
    val sizeText =
        raftComputerWorkspaceSize(workspace.totalSizeBytes)?.let { formatted ->
            if (workspace.partial) {
                stringResource(Res.string.settings_computers_workspace_at_least, formatted)
            } else {
                formatted
            }
        }
    val files =
        workspace.fileCount?.let { count ->
            val formatted =
                if (count == 1) {
                    stringResource(Res.string.settings_computers_file_count_one, count)
                } else {
                    stringResource(Res.string.settings_computers_file_count_many, count)
                }
            if (workspace.partial) {
                stringResource(Res.string.settings_computers_workspace_at_least, formatted)
            } else {
                formatted
            }
        }
    val modified =
        workspace.lastActiveLabel
            ?.let { raftRelativeTimestampLabel(it) }
            ?.takeIf { it.isNotBlank() }
            ?.let { stringResource(Res.string.settings_computers_workspace_modified, it) }
    RaftListRow(
        title = workspace.name,
        divider = divider,
        subtitle = workspace.path,
        description = listOfNotNull(sizeText, files, modified).joinToString(" · ").ifBlank { null },
        leading = {
            RaftIconTile { RaftComputersIcon(RaftLucideIconName.FolderOpen, size = RaftIconTileSize.Md.icon) }
        },
        trailing = {
            when (workspace.statusLabel) {
                "active" ->
                    RaftBadge(
                        stringResource(Res.string.settings_computers_workspace_status_active),
                        appearance = RaftBadgeAppearance.Soft,
                        variant = RaftBadgeVariant.Success,
                    )
                "orphan" ->
                    RaftBadge(
                        stringResource(Res.string.settings_computers_workspace_status_orphan),
                        appearance = RaftBadgeAppearance.Soft,
                        variant = RaftBadgeVariant.Warning,
                    )
                else -> Unit
            }
        },
    )
}

// endregion

// region Shared parts

/** Hosts the raft-ui design system on the app's resolved light/dark appearance. */
@Composable
internal fun RaftComputersTheme(content: @Composable () -> Unit) {
    RaftTheme(appearance = if (RaftAppThemeState.isDark) RaftAppearance.Dark else RaftAppearance.Light, raftTheme = RaftAppThemeState.raftTheme, content = content)
}

/** A Lucide icon in the enclosing design-system slot's ink. */
@Composable
internal fun RaftComputersIcon(name: RaftLucideIconName, size: Dp = 16.dp) {
    val ink = LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
    RaftLucideIcon(name, modifier = Modifier.size(size), color = raftArgbHex(ink))
}

@Composable
private fun RaftComputerTile(row: RaftComputerRowModel, size: RaftIconTileSize = RaftIconTileSize.Md) {
    RaftIconTile(size = size) {
        RaftComputersIcon(
            raftComputerDeviceIconName(row.kind, row.hostProvider, row.deviceClass),
            size = size.icon,
        )
    }
}

/** The detail head's light and word (raft-design patterns/status.md): Online, Key revoked, Offline, Restarting… or Updating…. */
@Composable
private fun RaftComputerStatus(computer: RaftComputerRowModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        RaftStatusDot(
            presence =
                when {
                    computer.updating || computer.restarting -> RaftPresence.Busy
                    computer.online -> RaftPresence.Online
                    else -> RaftPresence.Offline
                },
        )
        RaftListRowValue(
            when {
                computer.updating -> stringResource(Res.string.settings_computers_status_updating)
                computer.restarting -> stringResource(Res.string.settings_computers_readiness_computer_restarting_title)
                computer.online -> stringResource(Res.string.settings_computers_status_connected)
                computer.revoked -> stringResource(Res.string.settings_computers_revoked_status)
                computer.cloudState?.trim()?.lowercase() == "asleep" -> stringResource(Res.string.member_machine_run_computer_asleep)
                computer.cloudState?.trim()?.lowercase() == "waking" -> stringResource(Res.string.member_machine_run_computer_waking)
                else -> stringResource(Res.string.settings_computers_status_offline)
            },
            maxWidth = 160.dp,
        )
    }
}

/**
 * "Update required" (below the version floor) or "Update available", both orange: both need
 * attention and differ only in words (xxchan, raft-design patterns/status.md). None while updating or restarting.
 */
@Composable
private fun RaftComputerUpdateBadge(computer: RaftComputerRowModel) {
    val text =
        when {
            computer.updating || computer.restarting -> null
            computer.versionNotice is RaftComputerVersionNotice.BelowFloor -> stringResource(Res.string.settings_computers_update_required)
            computer.updateAvailable || computer.versionNotice is RaftComputerVersionNotice.Available ->
                stringResource(Res.string.settings_computers_update_available)
            else -> null
        } ?: return
    RaftBadge(text, appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Warning)
}

/**
 * A refresh that failed while the page still shows its last content. With [onRetry] (the
 * Computers list, web `machine.mobile.refreshErrorSaved`): it says the list is the saved one and
 * offers Retry.
 */
@Composable
private fun RaftComputersRefreshErrorBanner(code: String, onRetry: (() -> Unit)? = null) {
    RaftBanner(
        description = raftComputerErrorCodeMessage(code, null, null),
        status = RaftBannerStatus.Warning,
        title =
            stringResource(
                if (onRetry != null) Res.string.settings_computers_error_refresh_saved else Res.string.settings_computers_error_refresh_title,
            ),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        action =
            onRetry?.let { retry ->
                {
                    RaftButton(
                        text = stringResource(Res.string.common_retry),
                        onClick = retry,
                        variant = RaftButtonVariant.Default,
                        leadingIcon = { RaftComputersIcon(RaftLucideIconName.RefreshCw) },
                    )
                }
            },
    )
}

/** The centred loading / empty / error block of a page with nothing else to show. */
@Composable
private fun RaftComputersStateBlock(
    title: String,
    detail: String? = null,
    iconName: RaftLucideIconName? = null,
    loading: Boolean = false,
    actionLabel: String? = null,
    actionIcon: RaftLucideIconName? = null,
    onAction: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().raftSafeAreaHorizontalPadding().padding(horizontal = 32.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            RaftSpinner(size = RaftSpinnerSize.Md, contentDescription = title)
        } else if (iconName != null) {
            RaftIconTile(size = RaftIconTileSize.Lg) { RaftComputersIcon(iconName, size = RaftIconTileSize.Lg.icon) }
        }
        RaftText(
            title,
            style = RaftTheme.typography.headline,
            color = RaftTheme.colors.foreground,
            textAlign = TextAlign.Center,
        )
        if (detail != null) {
            RaftText(
                detail,
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foregroundMuted,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null) {
            RaftButton(
                text = actionLabel,
                onClick = onAction,
                variant = if (actionIcon != null) RaftButtonVariant.Primary else RaftButtonVariant.Default,
                leadingIcon =
                    if (actionIcon != null) {
                        { RaftComputersIcon(actionIcon) }
                    } else {
                        null
                    },
            )
        }
    }
}

/** Web `DETAIL_EMPTY_NOTE_CLASS_NAME`: the quiet line of an empty list (footnote, hint ink). */
@Composable
private fun RaftComputersEmptyNote(text: String) {
    RaftText(text, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundHint)
}

/** An empty or failed section of the detail page: a title line and its explanation. */
@Composable
private fun RaftComputersInlineNotice(title: String, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RaftText(title, style = RaftTheme.typography.callout, color = RaftTheme.colors.foreground)
        RaftText(detail, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundHint)
    }
}

@Composable
private fun raftComputerVersionLine(row: RaftComputerRowModel): String? = raftComputerKindVersion(row.kind, row.version)

/**
 * "v1.2.0", or null without a version: the version alone, for a Computer and a legacy daemon alike
 * (web #14585 `machine.runLabel.computerVersion`; raft-design patterns/status.md).
 */
@Composable
@Suppress("UNUSED_PARAMETER")
private fun raftComputerKindVersion(kindOf: RaftComputerKind, version: String?): String? =
    version?.let { stringResource(Res.string.settings_computers_rack_version, it.removePrefix("v")) }

@Composable
private fun raftComputerLastSeen(timestamp: String): String =
    stringResource(Res.string.settings_computers_last_seen, raftRelativeTimestampLabel(timestamp))

@Composable
private fun raftComputerFailureMessage(failure: RaftComputersFailure): String =
    raftComputerErrorCodeMessage(failure.code, failure.screenError, failure.permissionBlocker)

@Composable
private fun raftComputerErrorCodeMessage(
    code: String?,
    screenError: build.raft.app.data.ScreenError?,
    permissionBlocker: build.raft.app.data.PermissionBlocker?,
): String =
    when (raftComputerErrorCopy(code)) {
        RaftComputerErrorCopy.Offline -> stringResource(Res.string.settings_computers_error_offline)
        RaftComputerErrorCopy.Replica -> stringResource(Res.string.settings_computers_error_replica)
        RaftComputerErrorCopy.HasAgents -> stringResource(Res.string.settings_computers_error_has_agents)
        RaftComputerErrorCopy.BadRequest -> stringResource(Res.string.settings_computers_error_bad_request)
        RaftComputerErrorCopy.Forbidden -> stringResource(Res.string.settings_computers_error_forbidden)
        RaftComputerErrorCopy.SessionExpired -> stringResource(Res.string.settings_computers_error_auth)
        RaftComputerErrorCopy.ServerUnavailable -> stringResource(Res.string.settings_computers_error_server_unavailable)
        RaftComputerErrorCopy.Generic -> {
            val strings = localizedErrorPresentationStrings()
            screenError?.userFacingMessage(strings)
                ?: permissionBlocker?.userFacingMessage(strings)
                ?: code?.let { stringResource(Res.string.settings_computers_error_code, it) }
                ?: stringResource(Res.string.settings_computers_error_unavailable_detail)
        }
    }

/** A failed computer action (web: the dialog's error with `TraceIdNote`): what went wrong, then its trace ID. */
@Composable
private fun RaftComputerActionErrorBanner(failed: SharedSettingsActionState) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(RaftComputersRackTags.ActionError), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftBanner(
            description = raftComputerActionErrorMessage(failed),
            status = RaftBannerStatus.Warning,
            title = raftComputerActionErrorTitle(failed),
        )
        RaftTraceIdNote(failed.screenError?.traceId ?: failed.permissionBlocker?.traceId)
    }
}

@Composable
private fun raftComputerActionErrorMessage(action: SharedSettingsActionState): String =
    raftComputerErrorCodeMessage(action.computerErrorCode, action.screenError, action.permissionBlocker)

@Composable
private fun raftComputerActionErrorTitle(action: SharedSettingsActionState): String =
    when (raftComputerErrorCopy(action.computerErrorCode)) {
        RaftComputerErrorCopy.HasAgents -> stringResource(Res.string.settings_computers_error_title_cannot_delete)
        RaftComputerErrorCopy.BadRequest -> stringResource(Res.string.settings_computers_error_title_request_rejected)
        RaftComputerErrorCopy.Offline, RaftComputerErrorCopy.Replica -> stringResource(Res.string.settings_computers_error_title_offline)
        RaftComputerErrorCopy.Forbidden -> stringResource(Res.string.settings_computers_error_title_permission)
        RaftComputerErrorCopy.SessionExpired -> stringResource(Res.string.settings_computers_error_title_session)
        RaftComputerErrorCopy.ServerUnavailable, RaftComputerErrorCopy.Generic ->
            stringResource(Res.string.settings_computers_error_title_action)
    }

// endregion

/**
 * Draws a rack usage line's usage card round [trigger] (the page knows the viewer and server):
 * [trigger] is the line's button, given its click (a mouse's pins the card; a finger's is `onTap`,
 * the line's own: the page's usage sheet).
 */
internal class RaftRackUsageCard(
    val card: @Composable (machineId: String, column: RaftRackUsageColumn, label: String, onTap: () -> Unit, trigger: @Composable (onClick: (() -> Unit)?) -> Unit) -> Unit,
)

internal val LocalRaftRackUsageCard = staticCompositionLocalOf<RaftRackUsageCard?> { null }

/**
 * Which usage lines are being read with no answer yet (web `rackRuntimeCell` "pending", slock
 * #14650), and whether each drew two lines last time ([RaftRackUsageLinesMemory], #14662).
 * [animated]: the placeholders pulse (false in screenshots).
 */
internal class RaftRackUsagePending(
    val isPending: (machineId: String, provider: RuntimeAccountUsageProvider) -> Boolean,
    val twoLines: (machineId: String, provider: RuntimeAccountUsageProvider) -> Boolean,
    val animated: Boolean = true,
)

internal val LocalRaftRackUsagePending = compositionLocalOf<RaftRackUsagePending?> { null }

/**
 * A Computers card's usage line with its usage card (web rack `UsageCardTrigger`): it opens on a
 * mouse's hover and pins on its click; a finger's tap is [onTap] (the page's usage sheet). The
 * controller reads only when the card opens (the page already read every line for the meters),
 * so a page of Computers asks for nothing more at rest.
 */
@Composable
private fun RaftRackUsagePreviewCard(
    label: String,
    key: RuntimeAccountUsageKey,
    access: MembersRuntimeAccountUsageAccess,
    runtimeVersion: String?,
    runtimeId: String,
    computerName: String?,
    runtimeReadiness: ComputerReadinessEntry? = null,
    runtimeCatalog: ServerRuntimeCatalog = BundledRuntimeCatalog,
    onTap: () -> Unit,
    trigger: @Composable (onClick: (() -> Unit)?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val nowMillis = rememberRuntimeUsageNowMillis()
    val controller =
        remember(key, access.store) {
            ComputerRuntimeUsageController(
                key = key,
                store = access.store,
                scope = scope,
                log = access.log,
                onIdentityChanged = access.onIdentityChanged,
                nowMillis = nowMillis,
            )
        }
    DisposableEffect(controller) { onDispose { controller.cancel() } }
    // The card's sign-in, read only when it opens: a page of Computers asks for nothing more at rest.
    val auth = rememberComputerRuntimeAuthController(access, key.machineId, runtimeId, readNow = false)
    // The line's label is the runtime's display name (web rack `RackRuntimeUsage`).
    val binding = auth?.let { ComputerRuntimeAuthBinding(it, label, computerName, agents = null, openUrl = access.auth?.openUrl ?: {}) }
    ComputerRuntimeUsagePreviewCard(
        runtimeLabel = label,
        controller = controller,
        runtimeVersion = runtimeVersion,
        auth = binding,
        runtimeReadiness = runtimeReadiness,
        runtimeId = runtimeId,
        runtimeCatalog = runtimeCatalog,
        onOpenReadinessUrl = access.auth?.openUrl ?: {},
        onTap = onTap,
        trigger = trigger,
    )
}

private const val RAFT_COMPUTERS_USAGE_BATCH_WINDOW_MS = 32L
private const val RAFT_COMPUTER_AGENT_STRIP_MOTION_CAP = 8

private class RaftRackPendingUsageBatch {
    val pending = LinkedHashMap<RuntimeAccountUsageKey, RuntimeAccountUsageLoad>()
    var flushJob: kotlinx.coroutines.Job? = null
    var disposed: Boolean = false

    fun dispose() {
        disposed = true
        flushJob?.cancel()
        flushJob = null
        pending.clear()
    }
}

private data class RaftRackValueMeasureKey(
    val value: String,
    val modelValue: String?,
    val emphasized: Boolean,
    val attention: Boolean,
)

/**
 * One-way motion-settle latch matching [build.raft.app.thread.ThreadAfterMotionEffect]: starts
 * settled when [LocalRaftStackPageInMotion] is false (tests, goldens, deep links) and flips once
 * after the push slide completes without re-subscribing the page root.
 */
@Composable
private fun rememberComputersRackMotionSettled(): Boolean {
    val settledLatch = remember { booleanArrayOf(false) }
    val settledOnce = settledLatch[0] || !LocalRaftStackPageInMotion.current
    if (settledOnce && !settledLatch[0]) {
        SideEffect { settledLatch[0] = true }
    }
    return settledOnce
}

@Composable
private fun RaftComputersAfterMotionEffect(
    vararg keys: Any?,
    block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit,
) {
    if (rememberComputersRackMotionSettled()) {
        LaunchedEffect(*keys, block = block)
    }
}
