package build.raft.app

import build.raft.app.data.raftSelectedServerIdFlow
import build.raft.app.resources.*
import build.raft.app.settings.AppShellChildTabRegistry
import build.raft.app.settings.AppShellThreadTimeContext
import build.raft.app.settings.HomeSearchEntityDestination
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.SearchEntityResult
import build.raft.app.settings.SharedHomeSavedPanel
import build.raft.app.settings.SharedHomeSearchPanel
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.settings.closeHomeSecondaryPage
import build.raft.app.settings.destinationOrNull
import build.raft.app.settings.homeSecondaryPerformanceRoute
import build.raft.app.settings.observe
import build.raft.app.settings.openHomeSearchEntity
import build.raft.app.settings.openHomeSearchEntityResult
import build.raft.app.settings.openRaftUpgradeDialog
import build.raft.app.settings.openSettingsBillingPage
import build.raft.app.settings.openStandaloneHomeMessageRequest
import build.raft.app.settings.retainedHomeSecondaryDestination
import build.raft.app.settings.searchPersonalizationEntityKeyOrNull
import build.raft.app.settings.settingsBillingOffersUpgrade
import build.raft.app.settings.sharedHomeSavedMarkdownContent
import build.raft.app.settings.sharedHomeSavedPermalink
import build.raft.app.settings.standaloneSettingsWebBaseUrl
import build.raft.app.settings.threadTimeCapabilities
import build.raft.app.settings.toHomeSearchComputerDirectory
import build.raft.app.settings.toSearchIsoBounds
import build.raft.app.shell.LocalRaftArtifactFullscreen
import build.raft.app.shell.RaftAppShellScope
import build.raft.app.shell.RaftArtifactFullscreenState
import build.raft.designsystem.components.RaftLaidAside
import build.raft.app.shell.RaftChildPage
import build.raft.app.shell.RaftInlineListSelection
import build.raft.app.shell.homeSearchPageChrome
import build.raft.app.shell.raftShellStoreScope
import build.raft.app.shell.raftShellStoreScopeOrNull
import build.raft.app.shell.rememberRaftAppShellScope
import build.raft.app.shell.rememberRaftLinkNavigator
import build.raft.app.shell.rememberRaftWebPageOpener
import build.raft.app.shell.withRaftConversationServer
import build.raft.app.shell.withRaftShellStoreScope
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.activeRealtimeRoomIds
import build.raft.app.thread.currentServerSlug
import build.raft.app.thread.dispatch
import build.raft.app.thread.key
import build.raft.app.thread.replyThreadRealtimeRoomIds
import build.raft.app.thread.threadLaunchPageData
import build.raft.app.thread.toInitialPayloadOrNull
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlin.time.TimeSource
import build.raft.app.base.Utils
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftStroke
import build.raft.app.data.BridgeSettingsPlatformCapabilities
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.DEFAULT_DESKTOP_MODE_ON_LARGE_SCREEN
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.RaftChatLayoutPreferenceEvents
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.RaftRealtimeEvents
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.MyMessageAlignmentPreference
import build.raft.app.data.NetworkRaftAnnouncementsRemindersApi
import build.raft.app.data.NetworkRaftHomeApi
import build.raft.app.data.PersistentChatLayoutPreferenceRepository
import build.raft.app.data.ReadReceiptCoordinator
import build.raft.app.data.ReadReceiptOwner
import build.raft.app.data.RealMemberRepository
import build.raft.app.data.RealSavedRepository
import build.raft.app.data.RealChannelRepository
import build.raft.app.data.RealSearchRepository
import build.raft.app.data.SearchTimeRange
import build.raft.app.data.SharedAdaptiveWorkspaceStore
import build.raft.app.data.SharedChannelEntityStore
import build.raft.app.data.SharedComputersIntent
import build.raft.app.data.SharedComputersStore
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedConversationIdentityProvider
import build.raft.app.data.SharedConversationIdentitySupplementSource
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeDataSource
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedHomeSavedStateCache
import build.raft.app.data.GLOBAL_SEARCH_PERF_PHASE
import build.raft.app.data.GLOBAL_SEARCH_PERF_ROUTE
import build.raft.app.data.GLOBAL_SEARCH_PERF_TAG
import build.raft.app.data.formatGlobalSearchUiCommitLogLine
import build.raft.app.data.SharedHomeSearchSavedIntent
import build.raft.app.data.SharedHomeSearchSavedStore
import build.raft.app.data.SharedHomeSearchSavedViewModel
import build.raft.app.data.SharedHomeShellDestinationActivity
import build.raft.app.data.SharedHomeShellDestinationSaved
import build.raft.app.data.SharedHomeShellDestinationSearch
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedHomeStore
import build.raft.app.data.homeStateForPage
import build.raft.app.data.SharedHomeViewModel
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.RaftComputersNetworkApi
import build.raft.app.data.RaftFailedSendsSource
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.artifactWebUrl
import build.raft.app.data.NetworkRaftWebSearchApi
import build.raft.app.data.SearchArtifactsEvent
import build.raft.app.data.SearchArtifactsIntent
import build.raft.app.data.SharedSearchArtifactsStore
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.asSearchArtifactsSource
import build.raft.app.data.asSearchCoreGroupsSource
import build.raft.app.data.SearchCoreGroupsIntent
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftTimeFormatRuntime
import build.raft.app.data.RaftTimeZoneRuntime
import build.raft.app.data.kuiklyBridgeCallContext
import build.raft.app.data.mergedSharedConversationDirectoryState
import build.raft.app.data.parseRaftHome
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.toSharedConversationDirectoryState
import build.raft.app.data.typedPinnedOrLegacy
import build.raft.app.members.rememberRaftMemberAppBotResolver
import build.raft.app.members.rememberRaftMemberAvatarResolver
import build.raft.app.model.ServerId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat24Hour
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.compat.pager.Pager
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

internal const val HomeDestinationSearch = SharedHomeShellDestinationSearch
internal const val HomeDestinationActivity = SharedHomeShellDestinationActivity
internal const val HomeDestinationSaved = SharedHomeShellDestinationSaved
/** Drafts (drafts_section_v0): a router destination only; the Home shell store has no state for it. */
internal const val HomeDestinationDrafts = "drafts"
internal val homeSecondaryDestinationKeys =
    listOf(HomeDestinationSearch, HomeDestinationActivity, HomeDestinationSaved, HomeDestinationDrafts)

private data class HomeSecondaryRouteEnvironment(
    val pager: Pager,
    val bridge: build.raft.app.base.BridgeModule,
    val authStore: RaftAuthSessionStore,
    val networkClient: RaftNetworkClient,
    val serverMembersStore: SharedServerMembersStore,
    val computersStore: SharedComputersStore,
    val composerDraftPersistSlice: SharedThreadComposerDraftPersistSlice,
    val failedSendsSource: RaftFailedSendsSource,
    val tasksDataStore: SharedTasksDataStore,
    val settingsCapabilities: BridgeSettingsPlatformCapabilities,
    val homeSavedStateCache: SharedHomeSavedStateCache,
    val registerHomeSearchSavedStore: (SharedHomeSearchSavedStore) -> () -> Unit = { {} },
    val channelEntityStore: SharedChannelEntityStore? = null,
    val timeContextProvider: RaftTimeContextProvider,
    val timeContext: AppShellThreadTimeContext?,
    val alignOwnMessagesRight: Boolean,
    val compactConsecutiveMessages: Boolean,
    val foregroundMessageBannersEnabled: Boolean,
    val storeScope: RaftShellStoreScope,
    val hasExplicitShellScope: Boolean,
    val adaptivePane: RaftAdaptivePaneState,
    val shellScope: RaftAppShellScope,
    val conversationIdentityProvider: SharedConversationIdentityProvider?,
    val sharedHomeStore: SharedHomeStore?,
    val readReceiptCoordinator: ReadReceiptCoordinator,
    val readReceiptOwnerFactory: (String, String) -> ReadReceiptOwner,
    // Shell-scoped workspace (resolves to the AppShell's store under the shared scope)
    // so standalone opens while desktop mode is OFF can park the current selection.
    val sharedWorkspaceStore: SharedAdaptiveWorkspaceStore,
    // task #13 three-pane: when the destination is embedded inside the AppShell middle pane
    // (wide LeftRail), conversation/entity opens must route to the shell's adaptive workspace
    // OpenDetail instead of pushing a standalone page (which would cover the rail).
    // Null = legacy standalone behavior (push).
    val inlineOpenRequest: ((HomeMessageOpenRequest, String) -> Unit)? = null,
    // True when the entity opened inline; false when it has no inline home (a computer, a
    // person), and the caller then opens its page.
    val inlineOpenEntity: ((SearchEntityResult) -> Boolean)? = null,
    // When embedded inline there is no pushed page to pop — "close" returns to the host tab.
    val inlineOnClose: (() -> Unit)? = null,
    // stdrc 2026-10-21: Search is a bottom tab on the phone. As a tab root the page has no Back
    // and keeps the bar's inset; its results still push pages (with Back, over the bar).
    val tabRoot: Boolean = false,
)

@Composable
private fun rememberHomeSecondaryRouteEnvironment(
    routeVisibleTick: Int = 0,
    adaptivePane: RaftAdaptivePaneState = RaftAdaptivePaneState(),
    inlineOpenRequest: ((HomeMessageOpenRequest, String) -> Unit)? = null,
    inlineOpenEntity: ((SearchEntityResult) -> Boolean)? = null,
    inlineOnClose: (() -> Unit)? = null,
    tabRoot: Boolean = false,
    hostPager: Pager? = null,
): HomeSecondaryRouteEnvironment {
    RememberKmmResourceLocaleSeedFromLocalActivity()
    // A tab rendered in an app-shell child page reads the shell's page (store scope, time
    // capabilities, page pushes), not the child host's.
    val localPager = LocalActivity.current.getPager() as Pager
    val pager = hostPager ?: localPager
    val bridge = remember(pager) { Utils.bridgeModule(pager.pagerId) }
    val storeScope = remember(pager.pageData.params.toString(), pager.pagerId) {
        pager.pageData.params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId)
    }
    val hasExplicitShellScope = remember(pager.pageData.params.toString()) {
        pager.pageData.params.raftShellStoreScopeOrNull() != null
    }
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val bridgeCallScope = rememberCoroutineScope()
    val linkNavigator = rememberRaftLinkNavigator(pager, bridge)
    val copiedMessage = stringResource(Res.string.common_copied)
    val settingsCapabilities =
        remember(bridge, bridgeCallScope, linkNavigator, copiedMessage) {
            BridgeSettingsPlatformCapabilities(
                bridge = bridge,
                copiedMessage = copiedMessage,
                bridgeCallContext = bridgeCallScope.kuiklyBridgeCallContext(),
                openUrlHandler = { url -> linkNavigator.open(url) }
            )
        }
    val authStore = remember(sharedStores, storeScope) { sharedStores.authStore(storeScope) }
    val networkClient = remember(sharedStores, storeScope) { sharedStores.networkClient(storeScope) }
    val serverMembersStore = remember(sharedStores, storeScope) { sharedStores.serverMembersStore(storeScope) }
    val computersStore = remember(sharedStores, storeScope) { sharedStores.computersStore(storeScope) }
    val sharedPreferenceStore = remember { raftSharedPreferenceStore() }
    val chatLayoutPreferenceRepository =
        remember(sharedPreferenceStore) {
            PersistentChatLayoutPreferenceRepository(KeyValueChatLayoutPreferenceStore(sharedPreferenceStore))
    }
    var myMessageAlignment by remember { mutableStateOf(MyMessageAlignmentPreference.Default) }
    var compactConsecutiveMessages by remember { mutableStateOf(false) }
    var foregroundMessageBannersEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(chatLayoutPreferenceRepository) {
        val chatLayout = chatLayoutPreferenceRepository.getChatLayoutPreference()
        myMessageAlignment = chatLayout.myMessageAlignment
        compactConsecutiveMessages = chatLayout.compactConsecutiveMessages
        foregroundMessageBannersEnabled = chatLayout.foregroundMessageBannersEnabled
    }
    val baseTimeCapabilities =
        remember(pager.pageData.params.toString()) {
            pager.pageData.params.threadTimeCapabilities()
        }
    val runtimeTimeFormat =
        RaftTimeFormatRuntime.observe(fallback = baseTimeCapabilities?.timeFormat ?: RaftTimeFormat24Hour)
    val runtimeTimeZone = RaftTimeZoneRuntime.observe()
    val timeCapabilities =
        remember(baseTimeCapabilities, runtimeTimeFormat, runtimeTimeZone) {
            baseTimeCapabilities?.withRuntimePreferences(
                timeFormat = runtimeTimeFormat,
                preferredTimeZoneId = runtimeTimeZone,
            )
        }
    val inheritedTimeContextProvider = LocalRaftTimeContextProvider.current
    val fallbackTimeContextProvider = currentRaftTimeContextProvider
    val ownTimeContextProvider =
        rememberLiveRaftTimeContext(
            capabilities = timeCapabilities,
            pageVisibleTick = routeVisibleTick,
            active = inheritedTimeContextProvider == null && timeCapabilities != null,
        )
    val timeContextProvider =
        inheritedTimeContextProvider
            ?: ownTimeContextProvider.takeIf { timeCapabilities != null }
            ?: fallbackTimeContextProvider
            ?: ownTimeContextProvider
    val timeContext =
        timeContextProvider.dateContext
            ?: remember(timeCapabilities) {
                timeCapabilities?.let {
                    RaftTimeContext(
                        localOffsetMinutes = it.localOffsetMinutes,
                        timeFormat = it.timeFormat,
                        timeZoneId = it.preferredTimeZoneId,
                    )
                }
            }
    val shellScope = rememberRaftAppShellScope(adaptivePane)
    return remember(
        pager,
        bridge,
        authStore,
        networkClient,
        settingsCapabilities,
        serverMembersStore,
        computersStore,
        sharedStores.composerDraftPersistSlice,
        sharedStores.failedSendsSource,
        sharedStores.homeSavedStateCache,
        timeContextProvider,
        timeContext,
        myMessageAlignment,
        compactConsecutiveMessages,
        foregroundMessageBannersEnabled,
        storeScope,
        hasExplicitShellScope,
        adaptivePane,
        shellScope,
        inlineOpenRequest,
        inlineOpenEntity,
        inlineOnClose,
        tabRoot,
    ) {
        HomeSecondaryRouteEnvironment(
            pager = pager,
            bridge = bridge,
            authStore = authStore,
            networkClient = networkClient,
            serverMembersStore = serverMembersStore,
            computersStore = computersStore,
            composerDraftPersistSlice = sharedStores.composerDraftPersistSlice,
            failedSendsSource = sharedStores.failedSendsSource,
            tasksDataStore = sharedStores.tasksDataStore,
            settingsCapabilities = settingsCapabilities,
            homeSavedStateCache = sharedStores.homeSavedStateCache,
            registerHomeSearchSavedStore = { store -> sharedStores.registerHomeSearchSavedStore(storeScope, store) },
            channelEntityStore = sharedStores.channelEntityStore,
            timeContextProvider = timeContextProvider,
            timeContext = timeContext,
            alignOwnMessagesRight = myMessageAlignment == MyMessageAlignmentPreference.Right,
            compactConsecutiveMessages = compactConsecutiveMessages,
            foregroundMessageBannersEnabled = foregroundMessageBannersEnabled,
            storeScope = storeScope,
            hasExplicitShellScope = hasExplicitShellScope,
            adaptivePane = adaptivePane,
            shellScope = shellScope,
            conversationIdentityProvider = sharedStores.conversationIdentityProvider(storeScope),
            sharedHomeStore = sharedStores.sharedHomeStore(storeScope),
            readReceiptCoordinator = sharedStores.processReadReceiptCoordinator(),
            readReceiptOwnerFactory = sharedStores::readReceiptOwner,
            sharedWorkspaceStore = sharedStores.adaptiveWorkspaceStore(storeScope),
            inlineOpenRequest = inlineOpenRequest,
            inlineOpenEntity = inlineOpenEntity,
            inlineOnClose = inlineOnClose,
            tabRoot = tabRoot,
        )
    }
}

@Composable
internal fun HomeSecondaryRouterContent(
    destination: String,
    routeVisibleTick: Int = 0,
    initialSearchChannelId: String? = null,
    initialSearchOpenFilterId: String? = null,
    initialSearchFocusInput: Boolean = false,
    adaptivePane: RaftAdaptivePaneState = RaftAdaptivePaneState(),
    inlineOpenRequest: ((HomeMessageOpenRequest, String) -> Unit)? = null,
    inlineOpenEntity: ((SearchEntityResult) -> Boolean)? = null,
    inlineOnClose: (() -> Unit)? = null,
    tabRoot: Boolean = false,
    hostPager: Pager? = null,
    searchListState: LazyListState? = null,
    searchReturnHighlight: HomeSearchReturnHighlight? = null,
    searchBottomContentPadding: Dp? = null,
    searchInputActive: Boolean = true,
    searchFocusInputRequest: Int = 0,
    searchQueryRequest: RaftSearchTabQueryRequest? = null,
    onSearchQueryApplied: () -> Unit = {},
    // The rail's inline list (two-pane): marks the row whose conversation is open in the detail.
    inlineListSelection: RaftInlineListSelection? = null,
    // The wide layout's search panel over the page (web SearchOverlay); Search only.
    searchOverlay: HomeSearchOverlayChrome? = null,
    pageVisible: Boolean = true,
) {
    val environment = rememberHomeSecondaryRouteEnvironment(
        routeVisibleTick,
        adaptivePane,
        inlineOpenRequest,
        inlineOpenEntity,
        inlineOnClose,
        tabRoot,
        hostPager,
    )
    val retainedDestination = retainedHomeSecondaryDestination(destination)
    PerformanceSceneEffect(
        bridge = environment.bridge,
        sceneName = retainedDestination?.let(::homeSecondaryPerformanceRoute) ?: "kuikly_home_secondary",
        active = true
    )
    CompositionLocalProvider(
        LocalRaftTimeContextProvider provides environment.timeContextProvider,
        LocalRaftArtifactOpenStoreScope provides environment.storeScope,
    ) {
        when (retainedDestination) {
            HomeDestinationActivity -> HomeActivityRouterContent(environment, routeVisibleTick)
            HomeDestinationSearch ->
                HomeSearchRouterContent(
                    environment,
                    routeVisibleTick,
                    initialChannelId = initialSearchChannelId,
                    initialOpenFilterId = initialSearchOpenFilterId,
                    initialFocusInput = initialSearchFocusInput,
                    listState = searchListState,
                    returnHighlight = searchReturnHighlight,
                    bottomContentPadding = searchBottomContentPadding,
                    inputActive = searchInputActive,
                    focusInputRequest = searchFocusInputRequest,
                    queryRequest = searchQueryRequest,
                    onQueryApplied = onSearchQueryApplied,
                    inlineListSelection = inlineListSelection,
                    overlay = searchOverlay,
                )
            HomeDestinationSaved ->
                HomeSavedRouterContent(
                    environment = environment,
                    routeVisibleTick = routeVisibleTick,
                    inlineListSelection = inlineListSelection,
                    pageVisible = pageVisible,
                )
            HomeDestinationDrafts -> HomeDraftsRouterContent(environment, routeVisibleTick, inlineListSelection)
            else -> RaftCenteredLoading(message = stringResource(Res.string.auth_state_opening_server))
        }
    }
}

@Composable
private fun HomeActivityRouterContent(
    environment: HomeSecondaryRouteEnvironment,
    routeVisibleTick: Int = 0
) {
    // task #13: surface-owned adaptive workspace. The pushed Activity page gets its own
    // SharedAdaptiveWorkspaceStore instance — never the shell-scoped singleton — so its
    // selection/detail/lease lifecycle is fully independent of the Home surface it covers.
    // Canonical product state (messages, drafts, permissions) still flows through the
    // existing shared stores; only the surface's selection ownership is private.
    val sharedStores = remember(environment.bridge) { RaftSharedStoreRegistry.get(environment.bridge) }
    val activityWorkspaceStore = remember { SharedAdaptiveWorkspaceStore() }
    val activityArtifactState = remember { ActivityWideArtifactState() }
    // Lease keeps the detail's realtime rooms subscribed while this surface owns the
    // selection; released when the workspace resets or the page disposes. Registry +
    // events are the same shell-scoped shared instances Home uses — the OWNER record is
    // what is surface-private (consumerId names this surface).
    val activityRealtimeEvents = remember(sharedStores) { RaftRealtimeEvents(sharedStores.eventBus) }
    val activityRoomLeaseRegistry =
        remember(sharedStores, environment.storeScope) {
            sharedStores.realtimeRoomLeaseRegistry(environment.storeScope)
        }
    val activityWorkspaceSession by activityWorkspaceStore.state.collectAsState()
    val activityWorkspace = activityWorkspaceSession.workspace
    // The page-level pane state (fed by RaftAdaptivePanePagerEvent on the pushed page's own
    // BasePager) — this is what lets DualPane resolve on a secondary surface; the default
    // shellScope construction never receives those events and would stay compact forever.
    val adaptivePane = environment.adaptivePane
    var activityServerId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(environment.authStore) {
        activityServerId =
            environment.authStore
                .readSession()
                ?.currentServerId
                ?.trim()
                ?.takeIf(String::isNotBlank)
    }
    // task #45: same user gate the Home shell uses — the persisted "desktop mode on
    // large screens" setting (default ON), no pageData param anymore.
    var activityAdaptiveEnabled by remember {
        mutableStateOf(DEFAULT_DESKTOP_MODE_ON_LARGE_SCREEN)
    }
    val chatLayoutPreferenceEvents =
        remember(sharedStores.eventBus) { RaftChatLayoutPreferenceEvents(sharedStores.eventBus) }
    DisposableEffect(chatLayoutPreferenceEvents) {
        val subscription =
            chatLayoutPreferenceEvents.addPreferenceListener { chatLayout ->
                activityAdaptiveEnabled = chatLayout.desktopModeOnLargeScreen
            }
        onDispose { subscription.close() }
    }
    val activityChatLayoutPreferenceStore =
        remember { KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore()) }
    LaunchedEffect(activityChatLayoutPreferenceStore) {
        activityAdaptiveEnabled =
            activityChatLayoutPreferenceStore.readDesktopModeOnLargeScreen()
    }
    LaunchedEffect(activityWorkspaceStore, activityServerId, adaptivePane, activityAdaptiveEnabled) {
        if (!activityAdaptiveEnabled) return@LaunchedEffect
        val serverId = activityServerId ?: return@LaunchedEffect
        activityWorkspaceStore.update { current ->
            var next =
                current.workspace
                    ?: RaftAdaptiveWorkspaceState(
                        shellInstanceId = environment.storeScope.shellInstanceId + ":activity",
                        serverId = serverId,
                    )
            if (next.serverId != serverId) {
                next = reduceRaftAdaptiveWorkspace(next, RaftAdaptiveWorkspaceIntent.AuthorityChanged(serverId))
            }
            next = reduceRaftAdaptiveWorkspace(next, RaftAdaptiveWorkspaceIntent.WindowChanged(adaptivePane))
            current.copy(workspace = next)
        }
    }
    val workspace = activityWorkspace
    val selection = workspace?.selection
    val detailPayload = activityWorkspaceSession.launchPayload
    val dualPane = activityAdaptiveEnabled && workspace?.pane?.layout == RaftAdaptivePaneLayout.DualPane
    ActivityWideArtifactLifecycleEffect(
        state = activityArtifactState,
        wide = dualPane,
        surfaceSelected = true,
        active = true,
        serverId = activityServerId,
    )
    val activityListPane: @Composable (Boolean) -> Unit = { listActive ->
        SharedHomeActivityScreen(
            bridge = environment.bridge,
            authStore = environment.authStore,
            routeVisibleTick = routeVisibleTick,
            active = listActive,
            onOpenMessage = { request ->
                activityArtifactState.close()
                val handled =
                    if (activityAdaptiveEnabled) {
                        openActivityAdaptiveMessageRequest(
                            environment = environment,
                            workspaceStore = activityWorkspaceStore,
                            workspace = activityWorkspace,
                            request = request,
                            serverId = activityServerId,
                            realtimeEvents = activityRealtimeEvents,
                            roomLeaseRegistry = activityRoomLeaseRegistry,
                        )
                    } else {
                        false
                    }
                if (!handled) {
                    // task #45: OFF keeps the workspace parked, but the standalone open is
                    // the user's current selection — record it so a later ON restores this
                    // conversation instead of a stale pre-OFF one.
                    parkStandaloneSelection(
                        environment = environment,
                        workspaceStore = activityWorkspaceStore,
                        request = request,
                        serverId = activityServerId,
                    )
                }
                if (!handled) {
                    environment.pager.openStandaloneHomeMessageRequest(
                        bridge = environment.bridge,
                        request = request,
                        source = "home_activity",
                        timeContext = environment.timeContext,
                        alignOwnMessagesRight = environment.alignOwnMessagesRight,
                        compactConsecutiveMessages = environment.compactConsecutiveMessages,
                        storeScope = environment.storeScope,
                        conversationServerId = activityServerId,
                    )
                }
            },
            onClose = { environment.inlineOnClose?.invoke() ?: environment.pager.closeHomeSecondaryPage() },
            bottomContentPadding = environment.shellScope.bottomInset(includeBottomTabBar = false),
            timeContext = environment.timeContext,
            shellScope = environment.shellScope,
            refreshOnAppLifecycleResume = true,
            externalSelectedThreadId =
                if (activityArtifactState.isOpen) null else activityWorkspace?.selection?.identity?.threadId,
            externalSelectedArtifactId = activityArtifactState.currentArtifactId.takeIf { dualPane },
            externalSelectionOwned = dualPane,
            onOpenArtifact =
                if (dualPane) {
                    { target, scopeOverride, conv ->
                        openActivityWideArtifactInShell(
                            state = activityArtifactState,
                            target = target,
                            scopeOverride = scopeOverride,
                            fallbackScope = environment.storeScope,
                            conversationId = conv,
                            sharedStores = sharedStores,
                            adaptiveWorkspaceStore = activityWorkspaceStore,
                            releaseLease = { generation ->
                                releaseActivityAdaptiveLease(
                                    environment,
                                    activityWorkspaceStore,
                                    activityRealtimeEvents,
                                    activityRoomLeaseRegistry,
                                    generation,
                                )
                            },
                            clearSelectedConversation = {},
                        )
                    }
                } else {
                    null
                },
            storeScope = environment.storeScope
        )
    }
    val detailPageData =
        remember(
            detailPayload,
            selection,
            environment.storeScope.shellInstanceId,
        ) {
            if (detailPayload == null || selection == null || workspace == null) {
                null
            } else {
                threadLaunchPageData(detailPayload)
                    .withRaftShellStoreScope(environment.storeScope)
                    .withRaftConversationServer(selection.identity.serverId)
                    .put(RAFT_ADAPTIVE_DETAIL_SHELL_ID, workspace.shellInstanceId)
                    .put(RAFT_ADAPTIVE_DETAIL_IDENTITY_KEY, selection.identity.key)
                    .put(RAFT_ADAPTIVE_DETAIL_GENERATION, selection.generation)
            }
        }
    // CloseDetail: the embedded thread's own Back posts RAFT_ADAPTIVE_DETAIL_CLOSE_EVENT
    // carrying this surface's namespaced shell id; only this page reduces it (Home's
    // observer filters on the un-suffixed shell id, so events can't cross).
    DisposableEffect(activityWorkspaceStore, environment.storeScope.shellInstanceId) {
        val activityShellId = environment.storeScope.shellInstanceId + ":activity"
        val subscription =
            sharedStores.eventBus.observe(
                eventName = RAFT_ADAPTIVE_DETAIL_CLOSE_EVENT,
                crossProcess = true,
            ) { eventData ->
                val request = eventData?.toRaftAdaptiveDetailCloseRequestOrNull()
                    ?: return@observe
                if (request.shellInstanceId != activityShellId) return@observe
                val current = activityWorkspaceStore.snapshot().workspace ?: return@observe
                val next =
                    reduceRaftAdaptiveWorkspace(
                        current,
                        RaftAdaptiveWorkspaceIntent.CloseDetail(
                            identityKey = request.identityKey,
                            generation = request.generation,
                        ),
                    )
                if (current.selection != null && next.selection == null) {
                    releaseActivityAdaptiveLease(
                        environment,
                        activityWorkspaceStore,
                        activityRealtimeEvents,
                        activityRoomLeaseRegistry,
                        request.generation,
                    )
                }
                activityWorkspaceStore.update { session ->
                    session.copy(
                        workspace = next,
                        launchPayload =
                            if (current.selection != null && next.selection == null) {
                                null
                            } else {
                                session.launchPayload
                            },
                    )
                }
            }
        onDispose { subscription.close() }
    }
    // Leaving the Activity route releases the rows read this visit (Unread keeps the rows the user
    // read only until they move on). The route, not the list pane: compact DetailOnly unmounts the list
    // while a conversation is open, and returning to the list must still show the rows.
    DisposableEffect(sharedStores, environment.storeScope) {
        onDispose {
            sharedStores.homeActivityStoreOrNull(environment.storeScope)
                ?.dispatch(SharedActivityIntent.SurfaceHidden)
        }
    }
    // Explicit teardown: remember state being dropped is not a resource release — the
    // lease (a shared-registry room subscription) must be returned here so a covered Home
    // never sees Activity's rooms linger.
    DisposableEffect(activityWorkspaceStore) {
        onDispose {
            releaseActivityAdaptiveLease(
                environment,
                activityWorkspaceStore,
                activityRealtimeEvents,
                activityRoomLeaseRegistry,
            )
        }
    }
    // Back ordering (task #13): with a mounted detail the first Back dismisses the detail
    // only; the Activity list/page stays until a second Back. Release this surface's own
    // lease — never the covered Home's.
    // Consume Back whenever a detail is mounted on this surface — DualPane split OR
    // compact DetailOnly (narrowed with a selection). Narrowing must not strand the
    // selection behind the list.
    // task #45: while the desktop-mode setting is OFF the surface must behave as a
    // plain mobile page — a retained workspace selection (kept for the OFF->ON round
    // trip) must neither steal Back nor render the detail slot.
    // A retained split-view selection is page state, not a transient overlay: keep the
    // full-page back swipe (iPad split view would otherwise never pop while a detail is open).
    RaftBackHandler(enabled = activityAdaptiveEnabled && selection != null, blocksBackSwipe = false) {
        val current = activityWorkspaceStore.snapshot().workspace ?: return@RaftBackHandler
        val dismissed =
            reduceRaftAdaptiveWorkspace(current, RaftAdaptiveWorkspaceIntent.DismissDetail)
        val releasedGeneration = current.selection?.generation
        activityWorkspaceStore.update { session ->
            session.copy(workspace = dismissed, launchPayload = null)
        }
        releasedGeneration?.let { generation ->
            releaseActivityAdaptiveLease(
                environment,
                activityWorkspaceStore,
                activityRealtimeEvents,
                activityRoomLeaseRegistry,
                generation,
            )
        }
    }
    // Compact + selection = DetailOnly (same contract as Home): the detail takes the whole
    // surface; the list is retained in the workspace, not remounted. Compact without a
    // selection stays the plain list.
    // Compact + selection = DetailOnly only while desktop mode is ON. With the setting
    // OFF the workspace state is parked, not rendered — the list stays the only surface.
    val detailOnly =
        activityAdaptiveEnabled &&
            !dualPane &&
            selection != null &&
            workspace?.presentation == RaftAdaptiveWorkspacePresentation.DetailOnly
    if (dualPane) {
        val parentFullscreen = LocalRaftArtifactFullscreen.current
        val localFullscreen = remember { RaftArtifactFullscreenState() }
        val fullscreen = parentFullscreen ?: localFullscreen
        val artifactFullscreen = activityArtifactState.isOpen && fullscreen.isActive
        CompositionLocalProvider(LocalRaftArtifactFullscreen provides fullscreen) {
            Row(modifier = Modifier.fillMaxSize()) {
                val listWidth = 360.dp + RaftStroke.Hairline
                Box(
                    modifier =
                        (if (artifactFullscreen) Modifier.width(0.dp) else Modifier.width(listWidth))
                            .fillMaxHeight(),
                ) {
                    RaftLaidAside(aside = artifactFullscreen, modifier = Modifier.fillMaxSize(), asideWidth = listWidth) {
                        Row(Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .width(360.dp)
                                    .fillMaxHeight(),
                            ) {
                                activityListPane(true)
                            }
                            Spacer(
                                modifier = Modifier
                                    .width(RaftStroke.Hairline)
                                    .fillMaxHeight()
                                    .background(RaftTheme.colors.lineSeam),
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    if (activityArtifactState.isOpen) {
                        RaftActivityArtifactDetailPane(
                            state = activityArtifactState,
                            active = true,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (detailPageData != null && selection != null) {
                        RaftChildPage(
                            pageName = THREAD_PAGE,
                            pageData = detailPageData,
                            modifier = Modifier.fillMaxSize(),
                            active = true,
                        )
                    } else {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(Res.string.home_adaptive_select_conversation),
                                color = RaftColor.TextMutedGray,
                                fontSize = 15.sp,
                            )
                        }
                    }
                }
            }
        }
    } else if (detailOnly && detailPageData != null) {
        // Compact + live selection = DetailOnly (Home's presentation contract): the detail
        // takes the whole surface; the list stays parked in the workspace, not remounted.
        RaftChildPage(
            pageName = THREAD_PAGE,
            pageData = detailPageData,
            modifier = Modifier.fillMaxSize(),
            active = true,
        )
    } else {
        activityListPane(true)
    }
}



private fun parkStandaloneSelection(
    environment: HomeSecondaryRouteEnvironment,
    workspaceStore: SharedAdaptiveWorkspaceStore,
    request: HomeMessageOpenRequest,
    serverId: String?,
) {
    // Only park while desktop mode is OFF: ON + compact standalone pushes are normal
    // navigation and must not overwrite the live selection shown on the next wide tick.
    if (KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore())
            .readDesktopModeOnLargeScreenSync()
    ) {
        return
    }
    val readyServerId = serverId?.trim()?.takeIf(String::isNotBlank) ?: return
    val launchPayload =
        buildStandaloneConversationThreadLaunchPayload(
            conversation = request.conversationIdentity,
            timeContext = environment.timeContext,
            alignOwnMessagesRight = environment.alignOwnMessagesRight,
            compactConsecutiveMessages = environment.compactConsecutiveMessages,
            anchorMessageId = request.anchorMessageId,
            originFallback = request.originFallback,
            onWarn = { environment.bridge.logWarn(it) },
        ) ?: return
    val identity = launchPayload.toRaftAdaptiveDetailIdentity(readyServerId) ?: return
    workspaceStore.update { session ->
        val workspace = session.workspace ?: return@update session
        if (workspace.serverId != identity.serverId) return@update session
        val next =
            reduceRaftAdaptiveWorkspace(
                workspace,
                RaftAdaptiveWorkspaceIntent.ParkSelection(identity),
            )
        session.copy(
            workspace = next,
            launchPayload =
                if (next.selection?.identity == identity) launchPayload else session.launchPayload,
        )
    }
}

private fun releaseActivityAdaptiveLease(
    environment: HomeSecondaryRouteEnvironment,
    workspaceStore: SharedAdaptiveWorkspaceStore,
    realtimeEvents: RaftRealtimeEvents,
    roomLeaseRegistry: build.raft.app.data.SharedRealtimeRoomLeaseRegistry,
    expectedGeneration: Long? = null,
) {
    val owner = workspaceStore.snapshot().handoffRoomLeaseOwner ?: return
    if (expectedGeneration != null && owner.generation != expectedGeneration) return
    realtimeEvents.applyRoomTransitions(roomLeaseRegistry.release(owner))
    workspaceStore.update { current ->
        if (current.handoffRoomLeaseOwner == owner) {
            current.copy(handoffRoomLeaseOwner = null)
        } else {
            current
        }
    }
}

private fun openActivityAdaptiveMessageRequest(
    environment: HomeSecondaryRouteEnvironment,
    workspaceStore: SharedAdaptiveWorkspaceStore,
    workspace: RaftAdaptiveWorkspaceState?,
    request: HomeMessageOpenRequest,
    serverId: String?,
    realtimeEvents: RaftRealtimeEvents,
    roomLeaseRegistry: build.raft.app.data.SharedRealtimeRoomLeaseRegistry,
): Boolean {
    val current = workspace ?: return false
    if (current.pane.layout != RaftAdaptivePaneLayout.DualPane) return false
    val readyServerId = serverId ?: return false
    val launchPayload =
        buildStandaloneConversationThreadLaunchPayload(
            conversation = request.conversationIdentity,
            timeContext = environment.timeContext,
            alignOwnMessagesRight = environment.alignOwnMessagesRight,
            compactConsecutiveMessages = environment.compactConsecutiveMessages,
            anchorMessageId = request.anchorMessageId,
            originFallback = request.originFallback,
            onWarn = { environment.bridge.logWarn(it) },
        ) ?: return false
    val identity = launchPayload.toRaftAdaptiveDetailIdentity(readyServerId) ?: return false
    val next = reduceRaftAdaptiveWorkspace(current, RaftAdaptiveWorkspaceIntent.OpenDetail(identity))
    if (next.selection?.identity != identity) return false
    val nextSelection = next.selection ?: return false
    // Lease the detail's realtime rooms under an owner tagged to this surface so the
    // covered Home never acquires/releases on Activity's behalf (and vice versa).
    val owner =
        build.raft.app.data.RealtimeRoomLeaseOwner(
            shellInstanceId = environment.storeScope.shellInstanceId,
            serverId = nextSelection.identity.serverId,
            consumerId = "activity-surface-detail",
            generation = nextSelection.generation,
        )
    val initialPayload = launchPayload.toInitialPayloadOrNull(launchPayload.instanceId)
    val roomIds = initialPayload?.activeRealtimeRoomIds().orEmpty()
    // Task #14c: a reply thread's own room stays joined after the detail closes (its parent's does not).
    initialPayload?.replyThreadRealtimeRoomIds()?.forEach { roomId ->
        roomLeaseRegistry.keepJoinedUntilClear(owner.serverId, roomId)
    }
    realtimeEvents.applyRoomTransitions(roomLeaseRegistry.acquire(owner, roomIds))
    val previousOwner = workspaceStore.snapshot().handoffRoomLeaseOwner
    workspaceStore.update { state ->
        state.copy(workspace = next, launchPayload = launchPayload, handoffRoomLeaseOwner = owner)
    }
    if (previousOwner != null && previousOwner != owner) {
        realtimeEvents.applyRoomTransitions(roomLeaseRegistry.release(previousOwner))
    }
    environment.bridge.log(
        "activity_adaptive_open threadId=${identity.threadId} key=${identity.key}"
    )
    return true
}

/**
 * The Home snapshot as a candidate source for Search scoped to [serverId]: a snapshot of another
 * server (the one the user switched away from, still showing while this page's Home reloads)
 * contributes no rows (AGENTS.md Route/PageData rule: candidate snapshots must match the identity).
 */
internal fun SharedHomeState.scopedToSearchServer(serverId: String?): SharedHomeState {
    val loaded = content as? SharedHomeContentState.Content ?: return this
    val scope = serverId?.trim()?.takeIf { it.isNotBlank() }
    if (scope != null && loaded.snapshot.server.id.value == scope) return this
    return copy(content = SharedHomeContentState.Loading(loaded.session))
}

/**
 * Search's candidates: the app's live Home when it is on Search's server, so a channel created or
 * changed a moment ago is findable (tygg, artin 11-06; this page's own Home only loads when it opens);
 * this page's own snapshot otherwise (Home on another server, no shared store).
 */
internal fun homeSearchCandidateState(
    liveHome: SharedHomeState,
    ownHome: SharedHomeState,
    serverId: String?,
): SharedHomeState {
    val live = liveHome.scopedToSearchServer(serverId)
    return if (liveHome.content is SharedHomeContentState.Content && live.content is SharedHomeContentState.Content) {
        live
    } else {
        ownHome.scopedToSearchServer(serverId)
    }
}

/**
 * Whether Search needs to cold-start its own fallback [SharedHomeViewModel] load
 * (#wg-mobile-feedback:#401). When the app shell's live [SharedHomeStore] already covers
 * [searchScopeServerId] (loaded for that server, or currently loading it), [homeSearchCandidateState]
 * serves the live store directly so starting `SlockHomeSecondaryHome` would redundantly re-fetch
 * `/channels`, `/unread_counts`, and `/dms`.
 */
internal fun homeSearchNeedsFallbackHomeLoad(
    hasSharedHomeStore: Boolean,
    liveHome: SharedHomeState,
    ownHome: SharedHomeState,
    searchScopeServerId: String?,
): Boolean {
    val scope = searchScopeServerId?.trim()?.takeIf { it.isNotBlank() }
    val ownContent = ownHome.content as? SharedHomeContentState.Content
    val ownMatchesScope =
        ownContent != null && (scope == null || ownContent.snapshot.server.id.value == scope)
    if (ownMatchesScope) return false
    if (!hasSharedHomeStore) return true
    return when (val liveContent = liveHome.content) {
        is SharedHomeContentState.Content -> {
            val liveMatchesScope = scope == null || liveContent.snapshot.server.id.value == scope
            !liveMatchesScope
        }
        is SharedHomeContentState.Loading -> false
        is SharedHomeContentState.Empty,
        is SharedHomeContentState.Error -> true
    }
}

@Composable
private fun HomeSearchRouterContent(
    environment: HomeSecondaryRouteEnvironment,
    routeVisibleTick: Int = 0,
    initialChannelId: String? = null,
    initialOpenFilterId: String? = null,
    initialFocusInput: Boolean = false,
    listState: LazyListState? = null,
    returnHighlight: HomeSearchReturnHighlight? = null,
    bottomContentPadding: Dp? = null,
    inputActive: Boolean = true,
    focusInputRequest: Int = 0,
    queryRequest: RaftSearchTabQueryRequest? = null,
    onQueryApplied: () -> Unit = {},
    inlineListSelection: RaftInlineListSelection? = null,
    overlay: HomeSearchOverlayChrome? = null,
) {
    val conversationNotReadyMessage = stringResource(Res.string.home_error_conversation_not_ready)
    val homeDataSource =
        remember(environment.authStore, environment.networkClient) {
            SharedHomeDataSource(
                sessionStore = environment.authStore,
                api = NetworkRaftHomeApi(environment.networkClient),
                announcementsApi = NetworkRaftAnnouncementsRemindersApi(environment.networkClient),
                computersApi = RaftComputersNetworkApi(environment.networkClient),
                parseHome = { payload, session ->
                    parseRaftHome(payload, session, raftLogger("SlockHomeSecondaryParse"))
                },
                diagnosticsLogger = raftLogger("SlockHomeSecondaryHome", "home_secondary_home")
            )
        }
    val homeViewModel: SharedHomeViewModel =
        viewModel(key = "home-secondary-home") {
            SharedHomeViewModel(
                authStore = environment.authStore,
                dataSource = homeDataSource,
                diagnosticsLogger = raftLogger("SlockHomeSecondaryHome", "home_secondary_home")
            )
        }
    val homeState by homeViewModel.state.collectAsState()
    val sharedHomeStateFlow =
        remember(environment.sharedHomeStore) { environment.sharedHomeStore.homeStateForPage() }
    val sharedHomeState by sharedHomeStateFlow.collectAsState()
    val pinnedItems =
        remember(sharedHomeState.content, homeState.content) {
            val sidebarOrder =
                (sharedHomeState.content as? SharedHomeContentState.Content)?.snapshot?.sidebarOrder
                    ?: (homeState.content as? SharedHomeContentState.Content)?.snapshot?.sidebarOrder
            sidebarOrder?.typedPinnedOrLegacy().orEmpty()
        }
    val searchSavedViewModel = rememberHomeSearchSavedViewModel(environment, key = "home-secondary-search")
    val searchSavedState by searchSavedViewModel.state.collectAsState()
    val normalizedInitialChannelId =
        remember(initialChannelId) { initialChannelId?.trim()?.takeIf { it.isNotBlank() } }
    var skipInitialChannelRefresh by remember(normalizedInitialChannelId) {
        mutableStateOf(normalizedInitialChannelId != null)
    }
    LaunchedEffect(initialChannelId) {
        val channelId = normalizedInitialChannelId ?: return@LaunchedEffect
        searchSavedViewModel.dispatch(SharedHomeSearchSavedIntent.PreselectSearchChannel(channelId))
    }
    LaunchedEffect(routeVisibleTick, normalizedInitialChannelId) {
        if (activityPageDidAppearShouldRefresh(routeVisibleTick)) {
            if (
                skipInitialChannelRefresh &&
                !searchSavedState.search.searched &&
                searchSavedState.search.query.isBlank()
            ) {
                skipInitialChannelRefresh = false
            } else {
                skipInitialChannelRefresh = false
                searchSavedViewModel.dispatch(SharedHomeSearchSavedIntent.RefreshSearch)
            }
        }
    }
    // The Search tab stays composed across a server switch, and this page's Home snapshot is its
    // own: candidate rows (channels, DMs, frequent rows) and opens must come from the server the
    // search store is scoped to, never from the snapshot of the server the user left. Only start
    // the fallback HomeViewModel when the shared live HomeStore cannot serve this scope
    // (#wg-mobile-feedback:#401).
    val searchScopeServerId = searchSavedState.search.serverId
    val needsFallbackHomeLoad =
        homeSearchNeedsFallbackHomeLoad(
            hasSharedHomeStore = environment.sharedHomeStore != null,
            liveHome = sharedHomeState,
            ownHome = homeState,
            searchScopeServerId = searchScopeServerId,
        )
    var fallbackDispatchedForScope by remember(homeViewModel) { mutableStateOf<String?>(null) }
    LaunchedEffect(homeViewModel, needsFallbackHomeLoad, searchScopeServerId) {
        if (!needsFallbackHomeLoad) {
            fallbackDispatchedForScope = null
            return@LaunchedEffect
        }
        val scopeKey = searchScopeServerId?.trim()?.takeIf { it.isNotBlank() } ?: "__default__"
        if (fallbackDispatchedForScope == scopeKey) return@LaunchedEffect
        fallbackDispatchedForScope = scopeKey
        homeViewModel.dispatch(SharedHomeIntent.Start)
    }
    val searchHomeState =
        remember(sharedHomeState, homeState, searchScopeServerId) {
            homeSearchCandidateState(sharedHomeState, homeState, searchScopeServerId)
        }
    val searchServerId =
        (searchHomeState.content as? SharedHomeContentState.Content)
            ?.snapshot
            ?.server
            ?.id
            ?.value
    val agentStatusResolver =
        rememberRaftScopedAgentStatusResolver(environment.serverMembersStore, searchServerId)
    val memberAvatarResolver =
        rememberRaftMemberAvatarResolver(
            serverId = searchServerId,
            serverMembersStore = environment.serverMembersStore,
        )
    val memberAppBotResolver =
        rememberRaftMemberAppBotResolver(environment.serverMembersStore, searchServerId)
    LaunchedEffect(environment.serverMembersStore, searchServerId) {
        val serverId = searchServerId?.trim()?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        environment.serverMembersStore.refreshMembers(ServerId(serverId), DataRequestPriority.Background)
    }
    LaunchedEffect(environment.computersStore, searchServerId, routeVisibleTick) {
        environment.computersStore.reconcileOwner()
        val serverId = searchServerId?.trim()?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        environment.computersStore.dispatch(
            SharedComputersIntent.EnsureComputerPicker(
                serverId = serverId,
                priority = DataRequestPriority.Background
            )
        )
    }
    val computersState by environment.computersStore.state.collectAsState()
    val computerDirectory =
        remember(searchServerId, computersState) {
            computersState.toHomeSearchComputerDirectory(searchServerId)
        }
    val ownListState = rememberLazyListState()
    val searchListState = listState ?: ownListState
    RaftScrollFrameSignalEffect(list = "search") { searchListState.isScrollInProgress }
    val lastSearchPerf = searchSavedState.search.lastSearchPerf
    LaunchedEffect(lastSearchPerf?.generation) {
        val perf = lastSearchPerf ?: return@LaunchedEffect
        val uiCommitStartedAt = TimeSource.Monotonic.markNow()
        withFrameNanos { }
        val recomposeLayoutMs = uiCommitStartedAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
        val totalDurationMs = perf.durationMs + recomposeLayoutMs
        environment.bridge.performanceMarker(
            phase = GLOBAL_SEARCH_PERF_PHASE,
            routeName = GLOBAL_SEARCH_PERF_ROUTE,
            event = "end",
            durationMs = totalDurationMs,
            metadata =
                mapOf(
                    "network_ms" to perf.networkMs.toString(),
                    "recompose_layout_ms" to recomposeLayoutMs.toString(),
                    "refresh" to perf.refresh.toString(),
                    "result" to perf.result,
                    "queryLen" to perf.queryLength.toString(),
                ),
        )
        raftLogInfo(
            GLOBAL_SEARCH_PERF_TAG,
            formatGlobalSearchUiCommitLogLine(
                durationMs = totalDurationMs,
                networkMs = perf.networkMs,
                recomposeLayoutMs = recomposeLayoutMs,
                refresh = perf.refresh,
                result = perf.result,
                queryLength = perf.queryLength,
            ),
        )
    }
    val activeDraftRecords by environment.composerDraftPersistSlice.activeDraftRecordsState.collectAsState()
    // t5/#419 A3: user-initiated opens resolve against the real directory + server id.
    val conversationDirectoryFlow =
        remember(environment.conversationIdentityProvider, searchServerId) {
            searchServerId?.takeIf { it.isNotBlank() }
                ?.let { serverId -> environment.conversationIdentityProvider?.observeServer(ServerId(serverId)) }
                ?: flowOf(SharedConversationDirectoryState())
        }
    val conversationDirectory by conversationDirectoryFlow.collectAsState(SharedConversationDirectoryState())
    val searchConversationDirectory =
        remember(searchServerId, searchSavedState.search.items) {
            searchServerId
                ?.takeIf { it.isNotBlank() }
                ?.let(::ServerId)
                ?.let { serverId -> searchSavedState.search.items.toSharedConversationDirectoryState(serverId) }
                ?: SharedConversationDirectoryState()
        }
    val openConversationDirectory =
        remember(searchConversationDirectory, conversationDirectory) {
            listOf(searchConversationDirectory, conversationDirectory)
                .mergedSharedConversationDirectoryState()
        }
    val draftProjection =
        remember(activeDraftRecords, openConversationDirectory) {
            activeDraftRecords.toSharedThreadComposerDraftProjection(openConversationDirectory)
        }
    LaunchedEffect(environment.sharedHomeStore, searchServerId, searchSavedState.search.items) {
        val serverId = searchServerId?.takeIf { it.isNotBlank() }?.let(::ServerId) ?: return@LaunchedEffect
        environment.sharedHomeStore?.supplementConversationIdentity(
            serverId = serverId,
            source = SharedConversationIdentitySupplementSource.Search,
            items = searchSavedState.search.items
        )
    }
    val searchChannelRepository =
        remember(environment.authStore, environment.networkClient) {
            RealChannelRepository(
                sessionStore = environment.authStore,
                networkClient = environment.networkClient,
                warningLogger = { message -> environment.bridge.log("home_search_channel_repository $message") },
            )
        }
    // A search entity's own open: inline in the wide shell when it takes it, else its page.
    val openSearchEntity: (SearchEntityResult) -> Boolean = { entity ->
        openHomeSearchEntityResult(entity, environment.inlineOpenEntity) {
            // task #45: OFF standalone entity opens (channel/DM/Lounge search results)
            // park the current selection so re-enabling restores this
            // conversation — same contract as the message-open fallback above.
            val conversationToPark =
                when (val destination = entity.destinationOrNull()) {
                    is HomeSearchEntityDestination.Conversation -> destination.identity
                    is HomeSearchEntityDestination.AgentLounge -> destination.conversationIdentity
                    else -> null
                }
            conversationToPark?.let { conversation ->
                parkStandaloneSelection(
                    environment = environment,
                    workspaceStore = environment.sharedWorkspaceStore,
                    request =
                        HomeMessageOpenRequest(
                            conversationIdentity = conversation,
                            anchorMessageId = null,
                        ),
                    serverId = searchServerId,
                )
            }
            environment.pager.openHomeSearchEntity(
                bridge = environment.bridge,
                entity = entity,
                timeContext = environment.timeContext,
                alignOwnMessagesRight = environment.alignOwnMessagesRight,
                compactConsecutiveMessages = environment.compactConsecutiveMessages,
                storeScope = environment.storeScope,
                conversationServerId = searchServerId,
            )
        }
    }
    // The Artifacts group of core's search (web useSearchAppResults): only while the server's
    // workspace_artifacts_v0 is loaded and on (no request otherwise), and not in a conversation's own
    // search (the groups are server-wide). The wide panel asks for 5 (web overlay `limit`).
    val sharedStores = remember(environment.bridge) { RaftSharedStoreRegistry.get(environment.bridge) }
    val artifactsFlagRevision by sharedStores.serverFeatureFlags.snapshotRevision.collectAsState()
    val artifactsOn =
        remember(searchScopeServerId, artifactsFlagRevision) { appShellArtifactsShown(sharedStores.serverFeatureFlags, searchScopeServerId) }
    val conversationScopedSearch = normalizedInitialChannelId != null && !environment.tabRoot && environment.inlineOnClose == null
    val artifactsViewModel: HomeSearchArtifactsViewModel =
        viewModel(key = if (overlay != null) "home-secondary-search-artifacts-overlay" else "home-secondary-search-artifacts") {
            HomeSearchArtifactsViewModel(
                source = NetworkRaftWebSearchApi(environment.networkClient).asSearchArtifactsSource(),
                limit = if (overlay != null) SharedSearchArtifactsStore.OVERLAY_LIMIT else null,
                logger = { line -> environment.bridge.log(line) },
            )
        }
    val artifactsState by artifactsViewModel.state.collectAsState()
    val searchQuery = searchSavedState.search.query
    LaunchedEffect(artifactsViewModel, searchScopeServerId, searchQuery, artifactsOn, conversationScopedSearch) {
        artifactsViewModel.store.dispatch(
            SearchArtifactsIntent.Query(searchScopeServerId, searchQuery, enabled = artifactsOn && !conversationScopedSearch)
        )
    }
    val artifactsMoreFailed =
        stringResource(Res.string.search_app_group_more_failed, stringResource(Res.string.search_app_group_artifacts))
    val latestArtifactsMoreFailed by rememberUpdatedState(artifactsMoreFailed)
    LaunchedEffect(artifactsViewModel) {
        artifactsViewModel.store.events.collect { event ->
            when (event) {
                is SearchArtifactsEvent.MoreFailed -> environment.bridge.errorToast(latestArtifactsMoreFailed, event.error)
            }
        }
    }
    // Core's channels and people groups (web useCoreSearchGroups): asked whatever the app flags,
    // not in a conversation's own search (they are server-wide).
    val coreGroupsViewModel: HomeSearchCoreGroupsViewModel =
        viewModel(key = if (overlay != null) "home-secondary-search-core-groups-overlay" else "home-secondary-search-core-groups") {
            HomeSearchCoreGroupsViewModel(
                source = NetworkRaftWebSearchApi(environment.networkClient).asSearchCoreGroupsSource(),
                logger = { line -> environment.bridge.log(line) },
            )
        }
    val coreGroupsState by coreGroupsViewModel.state.collectAsState()
    LaunchedEffect(coreGroupsViewModel, searchScopeServerId, searchQuery, conversationScopedSearch) {
        coreGroupsViewModel.store.dispatch(
            SearchCoreGroupsIntent.Query(searchScopeServerId, searchQuery, enabled = !conversationScopedSearch)
        )
    }
    val openArtifactWebPage = rememberRaftWebPageOpener()
    val artifactsWebBaseUrl = remember(sharedStores) { standaloneSettingsWebBaseUrl(sharedStores.apiEnvironmentStore) }
    // The Artifacts home page's opener: the in-app viewer, not opened from a conversation.
    val artifactOpener =
        rememberRaftArtifactOpener(
            conversationId = null,
            storeScope = environment.storeScope,
        ) { openArtifactWebPage(artifactWebUrl(artifactsWebBaseUrl, it)) }
    val searchHomeContent = searchHomeState.content as? SharedHomeContentState.Content
    val searchServerRole =
        searchHomeContent?.session?.servers?.firstOrNull { it.id == searchServerId }?.role
            ?: searchHomeContent?.snapshot?.server?.takeIf { searchServerId == null || it.id.value == searchServerId }?.role
    val searchLoungesEnabled =
        rememberAgentLoungeEnabled(
            flags = sharedStores.serverFeatureFlags,
            serverId = searchServerId,
            serverRole = searchServerRole,
        )
    val searchMembersDirectoryFlow =
        remember(environment.serverMembersStore, searchServerId) {
            searchServerId?.trim()?.takeIf { it.isNotBlank() }
                ?.let { serverId -> environment.serverMembersStore.serverDirectoryEntryFlow(ServerId(serverId)) }
                ?: flowOf(SharedServerMembersEntry(serverId = ""))
        }
    val searchMembersDirectoryEntry by searchMembersDirectoryFlow.collectAsState(
        SharedServerMembersEntry(serverId = searchServerId.orEmpty())
    )
    val searchDeletedAgentIdsFlow =
        remember(environment.serverMembersStore, searchServerId) {
            searchServerId?.trim()?.takeIf { it.isNotBlank() }
                ?.let { serverId -> environment.serverMembersStore.deletedAgentIdsFlow(ServerId(serverId)) }
                ?: flowOf(emptySet())
        }
    val searchDeletedAgentIds by searchDeletedAgentIdsFlow.collectAsState(emptySet())
    val loungeOpenFailedMessage = stringResource(Res.string.agent_lounge_open_failed)
    val chrome = homeSearchPageChrome(tabRoot = environment.tabRoot, railInline = environment.inlineOnClose != null)
    SharedHomeSearchPanel(
        state = searchSavedState.search,
        homeState = searchHomeState,
        cacheServerId = searchServerId,
        agentStatusResolver = agentStatusResolver,
        memberAvatarResolver = memberAvatarResolver,
        memberAppBotResolver = memberAppBotResolver,
        computerDirectory = computerDirectory,
        draftProjection = draftProjection,
        agentLoungesEnabled = searchLoungesEnabled,
        serverMembers = searchMembersDirectoryEntry.members,
        deletedAgentIds = searchDeletedAgentIds,
        onIntent = searchSavedViewModel::dispatch,
        onClose =
            if (chrome.showsBack) {
                { environment.inlineOnClose?.invoke() ?: environment.pager.closeHomeSecondaryPage() }
            } else {
                null
            },
        showCloseButton = chrome.showsBackButton,
        onOpenItem = { item ->
            when (
                val resolution =
                    item.toHomeMessageOpenRequest(
                        serverId = searchServerId.orEmpty(),
                        conversationDirectory = openConversationDirectory
                    )
            ) {
                is ConversationOpenResolution.Resolved -> {
                    val highlightQuery =
                        build.raft.app.data.toMessageSearchQuery(
                            searchSavedState.search.resultQuery ?: searchSavedState.search.query
                        ).trim()
                    val hitMessageId = resolution.request.anchorMessageId?.takeIf { it.isNotBlank() }
                    val searchHitMark =
                        if (hitMessageId != null && (highlightQuery.isNotEmpty() || item.searchMatchedTerms.isNotEmpty())) {
                            RaftSearchHitMark(
                                messageId = hitMessageId,
                                query = highlightQuery,
                                matchedTerms = item.searchMatchedTerms,
                            )
                        } else {
                            null
                        }
                    val openRequest =
                        if (searchHitMark != null) resolution.request.copy(searchHitMark = searchHitMark)
                        else resolution.request
                    val opened =
                        environment.inlineOpenRequest?.let { open ->
                            open(openRequest, "home_search")
                            true
                        } ?: run {
                            // task #45: OFF standalone opens through Search still park the
                            // current selection so re-enabling restores this conversation.
                            parkStandaloneSelection(
                                environment = environment,
                                workspaceStore = environment.sharedWorkspaceStore,
                                request = openRequest,
                                serverId = searchServerId,
                            )
                            environment.pager.openStandaloneHomeMessageRequest(
                                bridge = environment.bridge,
                                request = openRequest,
                                source = "home_search",
                                timeContext = environment.timeContext,
                                alignOwnMessagesRight = environment.alignOwnMessagesRight,
                                compactConsecutiveMessages = environment.compactConsecutiveMessages,
                                storeScope = environment.storeScope,
                                conversationServerId = searchServerId,
                            )
                        }
                    if (opened) {
                        val entityKey =
                            resolution.request.conversationIdentity.searchPersonalizationEntityKeyOrNull()
                        searchSavedViewModel.dispatch(
                            SharedHomeSearchSavedIntent.RecordSuccessfulSearchOpen(
                                query = searchSavedState.search.resultQuery.orEmpty(),
                                entityKind = entityKey?.kind,
                                entityId = entityKey?.id,
                                serverId = searchServerId,
                            )
                        )
                    }
                }
                is ConversationOpenResolution.Pending -> {
                    environment.bridge.logWarn(
                        "search_open_request_pending reason=${resolution.reason} itemKey=${item.key}"
                    )
                    environment.bridge.toast(conversationNotReadyMessage)
                }
            }
        },
        onOpenEntity = { tapped ->
            val searchSnapshot = (searchHomeState.content as? SharedHomeContentState.Content)?.snapshot
            val recordQuery = build.raft.app.data.toMessageSearchQuery(searchSavedState.search.query)
            val recordOpen: (SearchEntityResult, Boolean) -> Unit = { openedEntity, opened ->
                if (opened) {
                    val entityKey = openedEntity.searchPersonalizationEntityKeyOrNull()
                    searchSavedViewModel.dispatch(
                        SharedHomeSearchSavedIntent.RecordSuccessfulSearchOpen(
                            query = recordQuery,
                            entityKind = entityKey?.kind,
                            entityId = entityKey?.id,
                            serverId = searchServerId,
                        )
                    )
                }
            }
            when (tapped.destinationOrNull()) {
                is HomeSearchEntityDestination.AgentLounge -> {
                    // web useSearchResultActions (slock #18125): open (creating on first open) via
                    // POST /agents/:id/lounge before navigating; failure toasts and stays put.
                    homeSearchMemberOpenScope.launch {
                        val (_, opened, resolvedEntity) =
                            openHomeSearchEntityWithAgentLounge(
                                entity = tapped,
                                openLounge = { serverId, agentId, agentName ->
                                    openAgentLounge(environment.networkClient, serverId.value, agentId, agentName)
                                },
                                open = openSearchEntity,
                                onError = { traceId ->
                                    environment.bridge.errorToast(loungeOpenFailedMessage, traceId)
                                },
                                log = { line -> environment.bridge.log(line) },
                            )
                        recordOpen(resolvedEntity, opened)
                    }
                }
                is HomeSearchEntityDestination.Member -> {
                    // web openEntityResult: a person or agent opens the DM with them (created when
                    // Home lists none), else their profile. Not tied to this page: the wide panel
                    // closes as the row opens.
                    homeSearchMemberOpenScope.launch {
                        val (_, opened) =
                            openHomeSearchEntityWithDirectMessage(
                                entity = tapped,
                                openDirectMessage = { identity ->
                                    searchChannelRepository.openPinnedMemberDirectMessage(
                                        identity = identity,
                                        homeSnapshot = searchSnapshot,
                                        serverId = searchServerId?.trim()?.takeIf { it.isNotBlank() }?.let(::ServerId),
                                    )?.also { result ->
                                        if (result is DataResult.Content) {
                                            environment.sharedHomeStore?.dispatch(SharedHomeIntent.Refresh)
                                        }
                                    }
                                },
                                open = openSearchEntity,
                                log = { line -> environment.bridge.log(line) },
                            )
                        recordOpen(tapped, opened)
                    }
                }
                else -> recordOpen(tapped, openSearchEntity(tapped))
            }
        },
        onRefreshComputers = {
            searchServerId?.trim()?.takeIf { it.isNotBlank() }?.let { serverId ->
                environment.computersStore.dispatch(
                    SharedComputersIntent.RefreshComputerPicker(serverId = serverId)
                )
            }
        },
        pinnedItems = pinnedItems,
        onTogglePin =
            environment.sharedHomeStore?.let { store ->
                { target ->
                    store.dispatch(
                        SharedHomeIntent.TogglePinned(
                            conversationId = target.conversationId,
                            pinnedKind = target.kind,
                            pinnedId = target.id
                        )
                    )
                }
            },
        onHistoryUpgrade = {
            // web HistoryWindowBanner (surface "search"): the upgrade dialog for the 30-day window;
            // iOS view-only Billing: the view-only Plan & Billing page.
            environment.bridge.log("search_history_notice_upgrade offersUpgrade=${settingsBillingOffersUpgrade()}")
            if (settingsBillingOffersUpgrade()) {
                environment.pager.openRaftUpgradeDialog(RaftUpgradeGate.History30d, environment.storeScope)
            } else {
                environment.pager.openSettingsBillingPage(environment.storeScope)
            }
        },
        initialOpenFilterId = initialOpenFilterId,
        initialFocusInput = initialFocusInput || chrome.focusesInputOnOpen,
        inputActive = inputActive,
        focusInputRequest = focusInputRequest,
        tabHead = environment.tabRoot,
        visibleTick = routeVisibleTick,
        returnHighlightState = returnHighlight,
        inlineListSelection = inlineListSelection,
        // Nav spec §7.2: a conversation-scoped pushed search hands "Search all" to the Search tab.
        onExpandToSearchTab =
            if (normalizedInitialChannelId != null && !environment.tabRoot && environment.inlineOnClose == null) {
                { query ->
                    // Only hand off while an app shell is alive to take it; otherwise stay here.
                    if (RaftSearchTabHandoff.request(query, shellAlive = AppShellChildTabRegistry.hasEntries())) {
                        environment.pager.closeHomeSecondaryPage()
                    }
                }
            } else {
                null
            },
        externalQueryRequest = queryRequest,
        onExternalQueryApplied = onQueryApplied,
        bottomContentPadding =
            bottomContentPadding ?: environment.shellScope.bottomInset(includeBottomTabBar = chrome.aboveBottomBar),
        timeContext = environment.timeContext,
        shellScope = environment.shellScope,
        listState = searchListState,
        overlay = overlay,
        artifacts = artifactsState.takeIf { artifactsOn && !conversationScopedSearch },
        onArtifactsIntent = artifactsViewModel.store::dispatch,
        onOpenArtifact = { hit ->
            val target = ArtifactLinkTarget(hit.id)
            artifactOpener.open(target, RaftArtifactViewerHeader.of(hit.row.summary, target), "home_search")
        },
        coreGroups = coreGroupsState.takeIf { !conversationScopedSearch },
        onCoreGroupsIntent = coreGroupsViewModel.store::dispatch,
    )
}

@Composable
private fun HomeSavedRouterContent(
    environment: HomeSecondaryRouteEnvironment,
    routeVisibleTick: Int = 0,
    inlineListSelection: RaftInlineListSelection? = null,
    pageVisible: Boolean = true,
) {
    val conversationNotReadyMessage = stringResource(Res.string.home_error_conversation_not_ready)
    val copiedMessage = stringResource(Res.string.common_copied)
    val copyLinkFailedMessage = stringResource(Res.string.thread_error_copy_link)
    val searchSavedViewModel = rememberHomeSearchSavedViewModel(environment, key = "home-secondary-saved")
    val searchSavedState by searchSavedViewModel.state.collectAsState()
    LaunchedEffect(routeVisibleTick) {
        if (activityPageDidAppearShouldRefresh(routeVisibleTick)) {
            searchSavedViewModel.dispatch(SharedHomeSearchSavedIntent.RefreshSaved)
        }
    }
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    val copyScope = rememberCoroutineScope()
    val activeDraftRecords by environment.composerDraftPersistSlice.activeDraftRecordsState.collectAsState()
    // The shell's selected server, followed: the wide layout keeps Saved beside the server rail,
    // so a switch there must move the page (and its store, which reloads) to the new server.
    val savedServerId by
        remember(environment.authStore) { environment.authStore.raftSelectedServerIdFlow() }
            .collectAsState(null)
    // #proj-mobile:#500: store-owned outcome-tracked RaftFreshnessGate catches up Saved silently
    // (Background priority) on foreground return, socket reconnect, and network recovery.
    val savedFreshnessToken = remember { Any() }
    LaunchedEffect(searchSavedViewModel, savedFreshnessToken, savedServerId, pageVisible) {
        searchSavedViewModel.dispatch(
            SharedHomeSearchSavedIntent.ObserveSavedFreshness(
                token = savedFreshnessToken,
                serverId = savedServerId,
                visible = pageVisible,
            )
        )
    }
    DisposableEffect(searchSavedViewModel, savedFreshnessToken) {
        onDispose {
            searchSavedViewModel.dispatch(SharedHomeSearchSavedIntent.StopObservingSavedFreshness(savedFreshnessToken))
        }
    }
    LaunchedEffect(environment.serverMembersStore, savedServerId) {
        val serverId = savedServerId ?: return@LaunchedEffect
        environment.serverMembersStore.refreshMembers(ServerId(serverId), DataRequestPriority.Background)
    }
    val memberAvatarResolver =
        rememberRaftMemberAvatarResolver(
            serverId = savedServerId,
            serverMembersStore = environment.serverMembersStore,
        )
    // t5/#419 A3: user-initiated opens resolve against the real directory + server id.
    val conversationDirectoryFlow =
        remember(environment.conversationIdentityProvider, savedServerId) {
            savedServerId?.takeIf { it.isNotBlank() }
                ?.let { serverId -> environment.conversationIdentityProvider?.observeServer(ServerId(serverId)) }
                ?: flowOf(SharedConversationDirectoryState())
        }
    val conversationDirectory by conversationDirectoryFlow.collectAsState(SharedConversationDirectoryState())
    val savedConversationDirectory =
        remember(savedServerId, searchSavedState.saved.items) {
            savedServerId
                ?.takeIf { it.isNotBlank() }
                ?.let(::ServerId)
                ?.let { serverId -> searchSavedState.saved.items.toSharedConversationDirectoryState(serverId) }
                ?: SharedConversationDirectoryState()
        }
    val openConversationDirectory =
        remember(savedConversationDirectory, conversationDirectory) {
            listOf(savedConversationDirectory, conversationDirectory)
                .mergedSharedConversationDirectoryState()
        }
    val draftProjection =
        remember(activeDraftRecords, openConversationDirectory) {
            activeDraftRecords.toSharedThreadComposerDraftProjection(openConversationDirectory)
        }
    LaunchedEffect(environment.sharedHomeStore, savedServerId, searchSavedState.saved.items) {
        val serverId = savedServerId?.takeIf { it.isNotBlank() }?.let(::ServerId) ?: return@LaunchedEffect
        environment.sharedHomeStore?.supplementConversationIdentity(
            serverId = serverId,
            source = SharedConversationIdentitySupplementSource.Saved,
            items = searchSavedState.saved.items
        )
    }
    SharedHomeSavedPanel(
        state = searchSavedState.saved,
        cacheServerId = savedServerId,
        memberAvatarResolver = memberAvatarResolver,
        draftProjection = draftProjection,
        onIntent = searchSavedViewModel::dispatch,
        onClose = { environment.inlineOnClose?.invoke() ?: environment.pager.closeHomeSecondaryPage() },
        onOpenItem = { item ->
            when (
                val resolution =
                    item.toHomeMessageOpenRequest(
                        serverId = savedServerId.orEmpty(),
                        conversationDirectory = openConversationDirectory
                    )
            ) {
                is ConversationOpenResolution.Resolved -> {
                    // Large-screen inline Saved opens in the shared detail pane, like Search.
                    environment.inlineOpenRequest?.let { open ->
                        open(resolution.request, "home_saved")
                    } ?: run {
                        parkStandaloneSelection(
                            environment = environment,
                            workspaceStore = environment.sharedWorkspaceStore,
                            request = resolution.request,
                            serverId = savedServerId,
                        )
                        environment.pager.openStandaloneHomeMessageRequest(
                            bridge = environment.bridge,
                            request = resolution.request,
                            source = "home_saved",
                            timeContext = environment.timeContext,
                            alignOwnMessagesRight = environment.alignOwnMessagesRight,
                            compactConsecutiveMessages = environment.compactConsecutiveMessages,
                            storeScope = environment.storeScope,
                            conversationServerId = savedServerId,
                        )
                    }
                }
                is ConversationOpenResolution.Pending -> {
                    environment.bridge.logWarn(
                        "saved_open_request_pending reason=${resolution.reason} itemKey=${item.key}"
                    )
                    environment.bridge.toast(conversationNotReadyMessage)
                }
            }
        },
        bottomContentPadding = environment.shellScope.bottomInset(includeBottomTabBar = false),
        timeContext = environment.timeContext,
        shellScope = environment.shellScope,
        listState = listState,
        onTitleClick = { scrollScope.launch { listState.animateScrollToTopExpressive() } },
        onCopyLink = { item ->
            copyScope.launch {
                val serverSlug = environment.authStore.readSession()?.currentServerSlug()
                val webBaseUrl =
                    when (val developer = environment.settingsCapabilities.loadDeveloper()) {
                        is DataResult.Content -> developer.data.webUrl
                        else -> null
                    }
                val permalink = serverSlug?.let { sharedHomeSavedPermalink(item, it, webBaseUrl) }
                if (permalink != null) {
                    environment.bridge.copyToPasteboard(permalink)
                    environment.bridge.toast(copiedMessage)
                } else {
                    environment.bridge.toast(copyLinkFailedMessage)
                }
            }
        },
        onCopyMarkdown = { item ->
            environment.bridge.copyToPasteboard(item.sharedHomeSavedMarkdownContent())
            environment.bridge.toast(copiedMessage)
        },
        inlineListSelection = inlineListSelection,
    )
}

/**
 * Drafts (drafts_section_v0, web DraftsPanel): this server's unsent drafts, placed from Home and the
 * task store (and `GET /channels/:id` for what only the server knows), opened where they were typed:
 * inline in the shared detail pane on the wide rail, as a pushed page on a phone.
 */
@Composable
private fun HomeDraftsRouterContent(
    environment: HomeSecondaryRouteEnvironment,
    routeVisibleTick: Int = 0,
    inlineListSelection: RaftInlineListSelection? = null,
) {
    val conversationNotReadyMessage = stringResource(Res.string.home_error_conversation_not_ready)
    val homeStateFlow = remember(environment.sharedHomeStore) { environment.sharedHomeStore?.state ?: flowOf(null) }
    val homeState by homeStateFlow.collectAsState(environment.sharedHomeStore?.state?.value)
    val homeContent = homeState?.content as? SharedHomeContentState.Content
    val snapshot = homeContent?.snapshot
    val serverId = snapshot?.server?.id?.value
    val accountId = homeContent?.session?.user?.id
    val sharedStores = remember(environment.bridge) { RaftSharedStoreRegistry.get(environment.bridge) }
    val artifactsFlagRevision by sharedStores.serverFeatureFlags.snapshotRevision.collectAsState()
    val artifactsEnabled =
        remember(serverId, artifactsFlagRevision) {
            appShellArtifactsShown(sharedStores.serverFeatureFlags, serverId)
        }
    val openArtifactWebPage = rememberRaftWebPageOpener()
    val artifactsWebBaseUrl = remember(sharedStores) { standaloneSettingsWebBaseUrl(sharedStores.apiEnvironmentStore) }
    val artifactOpener =
        rememberRaftArtifactOpener(
            conversationId = null,
            storeScope = environment.storeScope,
        ) { openArtifactWebPage(artifactWebUrl(artifactsWebBaseUrl, it)) }
    val source =
        remember(
            environment.networkClient,
            environment.tasksDataStore,
            environment.failedSendsSource,
            sharedStores.artifactReviewDraftsStore,
            sharedStores.serverFeatureFlags,
        ) {
            RaftDraftsSource(
                networkClient = environment.networkClient,
                tasksDataStore = environment.tasksDataStore,
                failedSendsSource = environment.failedSendsSource,
                artifactReviewDraftsStore = sharedStores.artifactReviewDraftsStore,
                serverFeatureFlags = sharedStores.serverFeatureFlags,
            )
        }
    val directory = rememberRaftDraftDirectory(source, snapshot)
    val listing =
        rememberRaftDraftListing(
            directory = directory,
            draftPersistSlice = environment.composerDraftPersistSlice,
            networkClient = environment.networkClient,
            refreshTick = routeVisibleTick,
            failedSendsSource = environment.failedSendsSource,
            artifactReviewDraftsStore = sharedStores.artifactReviewDraftsStore,
            artifactsEnabled = artifactsEnabled,
            accountId = accountId,
            refreshArtifactDraftsOnMount = true,
        )
    val labels = rememberRaftDraftRowLabels()
    val rows =
        remember(listing, directory, labels) {
            directory?.let { dir -> listing.entries.map { entry -> entry.toRaftDraftRowModel(dir, labels) } }.orEmpty()
        }
    val conversationDirectoryFlow =
        remember(environment.conversationIdentityProvider, serverId) {
            serverId?.takeIf { it.isNotBlank() }
                ?.let { id -> environment.conversationIdentityProvider?.observeServer(ServerId(id)) }
                ?: flowOf(SharedConversationDirectoryState())
        }
    val conversationDirectory by conversationDirectoryFlow.collectAsState(SharedConversationDirectoryState())
    val draftsMemberAvatarResolver =
        rememberRaftMemberAvatarResolver(
            serverId = serverId,
            serverMembersStore = environment.serverMembersStore,
        )
    val avatarSource =
        remember(draftsMemberAvatarResolver, serverId) {
            ActivityAvatarSource(draftsMemberAvatarResolver, cacheServerId = serverId)
        }
    val agentStatusResolver =
        rememberRaftScopedAgentStatusResolver(environment.serverMembersStore, serverId.orEmpty())
    // drafts_page_viewed (web DraftsPanel): once per opening of the page, with how many drafts it
    // lists once Home has loaded and every draft is placed. No ids, text or lengths go out.
    val draftsPageViewSettled = directory != null && listing.settled && listing.recordsKnown
    var draftsPageViewRecorded by remember { mutableStateOf(false) }
    LaunchedEffect(draftsPageViewSettled) {
        if (!draftsPageViewSettled || draftsPageViewRecorded) return@LaunchedEffect
        draftsPageViewRecorded = true
        RaftProductEvents.draftsPageViewed(listing.count)
    }
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    CompositionLocalProvider(LocalActivityAvatarSource provides avatarSource) {
        RaftDraftsPanel(
            rows = rows,
            recordsKnown = listing.recordsKnown,
            hasMore = listing.hasMore,
            settled = listing.settled,
            onClose = { environment.inlineOnClose?.invoke() ?: environment.pager.closeHomeSecondaryPage() },
            onOpen = { key ->
                val entry = listing.entries.firstOrNull { it.key == key } ?: return@RaftDraftsPanel
                val artifactPlace = entry.place as? RaftDraftPlace.Artifact
                if (artifactPlace != null) {
                    RaftProductEvents.draftsItemOpened(artifactPlace.productEventPlace())
                    val target = ArtifactLinkTarget(artifactPlace.artifactId)
                    val header =
                        artifactPlace.title.trim().takeIf { it.isNotEmpty() }?.let { title ->
                            RaftArtifactViewerHeader(
                                id = artifactPlace.artifactId,
                                title = title,
                                kind = ArtifactKind.Other,
                                version = null,
                            )
                        }
                    artifactOpener.open(
                        target = target,
                        header = header,
                        source = "home_drafts",
                        opening = RaftArtifactViewerOpening(panel = "comments", commentId = null),
                    )
                    return@RaftDraftsPanel
                }
                val dir = directory ?: return@RaftDraftsPanel
                val request = entry.toHomeMessageOpenRequest(dir.serverId, dir, conversationDirectory)
                if (request == null) {
                    environment.bridge.logWarn("drafts_open_request_pending key=$key")
                    environment.bridge.toast(conversationNotReadyMessage)
                    return@RaftDraftsPanel
                }
                RaftProductEvents.draftsItemOpened(entry.place.productEventPlace())
                environment.inlineOpenRequest?.let { open ->
                    open(request, "home_drafts")
                } ?: run {
                    parkStandaloneSelection(
                        environment = environment,
                        workspaceStore = environment.sharedWorkspaceStore,
                        request = request,
                        serverId = dir.serverId,
                    )
                    environment.pager.openStandaloneHomeMessageRequest(
                        bridge = environment.bridge,
                        request = request,
                        source = "home_drafts",
                        timeContext = environment.timeContext,
                        alignOwnMessagesRight = environment.alignOwnMessagesRight,
                        compactConsecutiveMessages = environment.compactConsecutiveMessages,
                        storeScope = environment.storeScope,
                        conversationServerId = dir.serverId,
                    )
                }
            },
            bottomContentPadding = environment.shellScope.bottomInset(includeBottomTabBar = false),
            timeContext = environment.timeContext,
            agentStatusResolver = agentStatusResolver,
            topSafeAreaPadding = environment.shellScope.topInset(true),
            listState = listState,
            onTitleClick = { scrollScope.launch { listState.animateScrollToTopExpressive() } },
            inlineListSelection = inlineListSelection,
            onDelete = { key ->
                val entry = listing.entries.firstOrNull { it.key == key } ?: return@RaftDraftsPanel
                if (entry.isFailedSend) {
                    val localId = entry.failedSendLocalId ?: entry.key.removePrefix("failed-send:")
                    val sid = directory?.serverId ?: serverId.orEmpty()
                    environment.failedSendsSource.dismiss(sid, localId)
                } else if (entry.place !is RaftDraftPlace.Artifact) {
                    environment.composerDraftPersistSlice.deleteDraftByKey(entry.key)
                }
            },
        )
    }
}

@Composable
private fun rememberHomeSearchSavedViewModel(
    environment: HomeSecondaryRouteEnvironment,
    key: String
): SharedHomeSearchSavedViewModel {
    val currentTimeContext = rememberUpdatedState(environment.timeContext)
    val savedRepository =
        remember(environment.authStore, environment.networkClient) {
            RealSavedRepository(
                sessionStore = environment.authStore,
                networkClient = environment.networkClient,
                warningLogger = raftLogger("SlockHomeSecondarySaved", "home_secondary_saved", RaftLogLevel.Warn)
            )
        }
    val searchRepository =
        remember(environment.authStore, environment.networkClient) {
            RealSearchRepository(
                sessionStore = environment.authStore,
                networkClient = environment.networkClient,
                warningLogger = raftLogger("SlockHomeSecondarySearch", "home_secondary_search", RaftLogLevel.Warn)
            )
        }
    val memberRepository =
        remember(environment.authStore, environment.networkClient) {
            RealMemberRepository(
                sessionStore = environment.authStore,
                networkClient = environment.networkClient,
                logger = raftLogger("SlockHomeSecondaryMember", "home_secondary_member"),
                warningLogger = raftLogger("SlockHomeSecondaryMember", "home_secondary_member_warning", RaftLogLevel.Warn)
            )
        }
    return viewModel(key = key) {
        SharedHomeSearchSavedViewModel(
            authStore = environment.authStore,
            savedRepository = savedRepository,
            searchRepository = searchRepository,
            memberRepository = memberRepository,
            serverMembersStore = environment.serverMembersStore,
            savedStateCache = environment.homeSavedStateCache,
            readReceiptCoordinator = environment.readReceiptCoordinator,
            readReceiptOwnerFactory = environment.readReceiptOwnerFactory,
            timeRangeBoundsProvider = { range -> currentTimeContext.value.toSearchIsoBounds(range) },
            onStoreReady = environment.registerHomeSearchSavedStore,
            channelEntityStore = environment.channelEntityStore,
        )
    }
}
