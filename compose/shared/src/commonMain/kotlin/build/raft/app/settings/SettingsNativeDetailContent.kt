package build.raft.app.settings

import kotlinx.coroutines.flow.emptyFlow
import build.raft.app.data.RaftAuthSessionEventSource
import build.raft.app.data.raftStoredSessionFlow
import build.raft.designsystem.theme.RaftTheme
import build.raft.app.data.RaftAppSettingSurface
import build.raft.app.data.toSystemNotificationActionResult
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.shell.jumpPage
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.settingsComputerRouteIdentity
import build.raft.app.sharedSettingsResolvedWebBaseUrl
import build.raft.app.thread.dispatch
import build.raft.app.base.Utils
import build.raft.app.data.BridgeSettingsPlatformCapabilities
import build.raft.app.data.DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
import build.raft.app.data.RaftAppUpdateEvents
import build.raft.app.data.RaftEarlyAccessFlagPolicy
import build.raft.app.data.RaftEarlyAccessPolicyHost
import build.raft.app.data.RaftNotificationPreferenceEvents
import build.raft.app.data.MOBILE_ACTION_FOREGROUND_MESSAGE_BANNERS
import build.raft.app.data.MOBILE_ACTION_FOREGROUND_KEEP_ALIVE
import build.raft.app.data.MOBILE_ACTION_NOTIFICATION_PREFERENCE
import build.raft.app.data.MOBILE_ACTION_PERMISSION
import build.raft.app.data.MOBILE_ACTION_SERVER_MUTE
import build.raft.app.data.MOBILE_ACTION_SETTINGS
import build.raft.app.data.MOBILE_ACTION_TEST_NOTIFICATION
import build.raft.app.data.MyMessageAlignmentPreference
import build.raft.app.data.LinkOpenMode
import build.raft.app.data.ServerPublicVisibilityRepository
import build.raft.app.data.ArchivedChannel
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.ServerAppearanceRepository
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.SERVER_ACTION_AVATAR_UPLOAD
import build.raft.app.data.SERVER_ACTION_PROFILE_SAVE
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SERVER_ACTION_DELETE
import build.raft.app.data.SERVER_ACTION_LEAVE
import build.raft.app.data.MemberRemovalImpactRepository
import build.raft.app.data.NotificationPreferenceSnapshot
import build.raft.app.data.SharedAuthDataSource
import build.raft.app.data.SharedSettingsDestination
import build.raft.app.data.SharedSettingsDiagnosticsSnapshot
import build.raft.app.data.SharedSettingsEffect
import build.raft.app.data.SharedSettingsIntent
import build.raft.app.data.SharedSettingsState
import build.raft.app.data.SharedSettingsStorageSnapshot
import build.raft.app.data.SharedSettingsViewModel
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftAssistantSettingChangesNetworkApi
import build.raft.app.assistant.AssistantSettingChangesSource
import build.raft.app.assistant.LocalAssistantSettingChangesSource
import build.raft.app.available
import androidx.compose.runtime.CompositionLocalProvider
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.isRefreshing
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.DataResult
import build.raft.app.data.RaftAppFontSizeRuntime
import build.raft.app.data.SettingsAppearanceUpdateRequest
import build.raft.app.data.SettingsServerDeleteRequest
import build.raft.app.data.loadServerBillingSubscriptionSummary
import build.raft.app.data.SettingsServerProfileUpdateRequest
import build.raft.app.data.RealtimeGuardedActiveThreadSink
import build.raft.app.data.SharedRealtimeDomainEventOwner
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import build.raft.app.model.ServerNotificationPreferencesChanged
import build.raft.app.openAssistantSettings
import build.raft.app.openSettingsComputerPage
import build.raft.app.openSettingsComputersPage
import build.raft.app.shell.raftBottomSafeAreaPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.pager.Pager
import androidx.lifecycle.viewmodel.compose.viewModel
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIconName
import build.raft.app.RememberKmmResourceLocaleSeedFromLocalActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun SettingsNativeDetailScreen() {
    RememberKmmResourceLocaleSeedFromLocalActivity()
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = remember(pager.pagerId) { Utils.bridgeModule(pager.pagerId) }
    val route = remember(pager.pageData.params.toString()) {
        settingsNativeDetailRoute(pager.pageData.params)
    }
    val closePage = remember(pager) {
        { pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage() }
    }
    if (route == null) {
        SettingsDetailShell(
            title = stringResource(Res.string.settings_title),
            subtitle = "",
            iconName = RaftLucideIconName.Settings,
            onBack = closePage,
        ) {
            SettingsSharedPlaceholder(
                title = stringResource(Res.string.settings_title),
                detail = stringResource(Res.string.empty_no_settings_available),
                iconName = RaftLucideIconName.Settings,
            )
        }
        return
    }

    val environment = rememberStandaloneSettingsEnvironment(pager, bridge)
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val settingsViewModel: SharedSettingsViewModel =
        viewModel(key = "standalone-settings-native-${pager.pagerId}") {
            SharedSettingsViewModel(
                environment.dataSource,
                diagnosticsLogger = { message -> bridge.log("settings_native_detail $message") }
            )
        }
    val settingsState by settingsViewModel.state.collectAsState()
    var session by remember { mutableStateOf<StoredAuthSession?>(null) }
    var sessionLoaded by remember { mutableStateOf(false) }
    val featureFlagRevision by sharedStores.serverFeatureFlags.snapshotRevision.collectAsState()
    val aboutServerIds =
        remember(session) {
            buildList {
                session?.currentServerId?.trim()?.takeIf(String::isNotEmpty)?.let(::add)
                session?.servers?.forEach { server ->
                    server.id.trim().takeIf(String::isNotEmpty)?.let(::add)
                }
            }.distinct()
        }
    val earlyAccessPolicy =
        remember(sharedStores.serverFeatureFlags, aboutServerIds, featureFlagRevision) {
            sharedStores.serverFeatureFlags.earlyAccessPolicy(aboutServerIds)
        }
    val currentServerId = session?.currentServerSummary()?.id
    val serverDeleteRefundEnabled =
        remember(sharedStores.serverFeatureFlags, currentServerId, featureFlagRevision) {
            sharedStores.serverFeatureFlags.isServerDeleteRefundEnabled(currentServerId)
        }
    var lastAppliedEarlyAccessPolicy by remember(route.page) { mutableStateOf<RaftEarlyAccessFlagPolicy?>(null) }
    LaunchedEffect(route.page, aboutServerIds, sharedStores.serverFeatureFlags) {
        if (route.page != SettingsNativeDetailPage.About) return@LaunchedEffect
        aboutServerIds.forEach { serverId ->
            val id = ServerId(serverId)
            if (!sharedStores.serverFeatureFlags.snapshotFor(id).resolved) {
                launch { runCatching { sharedStores.serverFeatureFlags.prefetch(id) } }
            }
        }
    }
    LaunchedEffect(route.page, sessionLoaded, session != null, earlyAccessPolicy) {
        when (
            settingsAboutEarlyAccessPolicyAction(
                page = route.page,
                sessionLoaded = sessionLoaded,
                hasSession = session != null,
                lastAppliedPolicy = lastAppliedEarlyAccessPolicy,
                policy = earlyAccessPolicy,
            )
        ) {
            SettingsAboutEarlyAccessPolicyAction.Ignore -> Unit
            SettingsAboutEarlyAccessPolicyAction.ApplyOnly -> {
                lastAppliedEarlyAccessPolicy = earlyAccessPolicy
                RaftEarlyAccessPolicyHost.onPolicyChanged(earlyAccessPolicy)
            }
            SettingsAboutEarlyAccessPolicyAction.ApplyAndRefreshStatus -> {
                lastAppliedEarlyAccessPolicy = earlyAccessPolicy
                RaftEarlyAccessPolicyHost.onPolicyChanged(earlyAccessPolicy)
                settingsViewModel.dispatch(SharedSettingsIntent.RefreshHandsUpdateStatus)
            }
        }
    }
    var notificationPreferenceSnapshot by remember {
        mutableStateOf(NotificationPreferenceSnapshot(enabled = true))
    }
    val notificationEvents = remember(sharedStores.eventBus) {
        RaftNotificationPreferenceEvents(sharedStores.eventBus)
    }
    val appUpdateEvents = remember(sharedStores.eventBus) {
        RaftAppUpdateEvents(sharedStores.eventBus)
    }

    // Followed, not read once: the wide Settings pane stays beside the server rail, so a server
    // switch must re-point the server-scoped parts (the store reloads their content itself).
    LaunchedEffect(environment.authStore) {
        val wakes = (environment.authStore as? RaftAuthSessionEventSource)?.authSessionEvents ?: emptyFlow()
        raftStoredSessionFlow(wakes) { environment.authStore.readSession() }.collect {
            session = it
            sessionLoaded = true
        }
    }
    LaunchedEffect(environment.notificationPreferenceRepository) {
        notificationPreferenceSnapshot =
            environment.notificationPreferenceRepository.getNotificationPreference()
    }
    DisposableEffect(notificationEvents) {
        val subscription =
            notificationEvents.addPreferenceListener { snapshot ->
                notificationPreferenceSnapshot = snapshot
            }
        onDispose { subscription.close() }
    }
    DisposableEffect(appUpdateEvents, route.page) {
        if (route.page != SettingsNativeDetailPage.About) {
            onDispose {}
        } else {
            val subscription =
                appUpdateEvents.addStatusListener {
                    settingsViewModel.dispatch(SharedSettingsIntent.RefreshHandsUpdateStatus)
                }
            onDispose { appUpdateEvents.removeStatusListener(subscription) }
        }
    }
    SettingsServerNotificationRealtimeEffect(
        owner = remember(sharedStores, environment.storeScope) {
            sharedStores.realtimeDomainEventOwner(environment.storeScope)
        },
        serverId =
            session?.currentServerId
                ?.trim()
                ?.takeIf {
                    it.isNotBlank() &&
                        route.page in setOf(SettingsNativeDetailPage.Notifications, SettingsNativeDetailPage.ServerNotifications)
                },
        dispatch = settingsViewModel::dispatch,
    )
    LaunchedEffect(route.page, route.itemId, route.launchIntent) {
        runSettingsNativeDetailLaunchSequence(
            route = route,
            loadPageContent = {
                settingsViewModel.accept(SharedSettingsIntent.LoadPageContent(route.page.storeDestination))
            },
            waitForAutoClose = { delay(it) },
            closePage = closePage,
        )
    }

    fun openNativePage(page: SettingsNativeDetailPage, itemId: String? = null) {
        if (!pager.openSettingsNativeDetailPage(page, environment.storeScope, itemId)) {
            bridge.logWarn("settings_native_detail_rejected page=${page.key}")
        }
    }

    // "Changed by your assistant" on Language & region, Appearance, Theme and Notifications: the current server's audit.
    val assistantChangesServerId = session?.currentServerId?.trim()?.takeIf { it.isNotBlank() }
    val assistantChangesSource =
        remember(sharedStores, environment.storeScope, assistantChangesServerId) {
            assistantChangesServerId?.let { serverId ->
                AssistantSettingChangesSource(
                    serverId = serverId,
                    api = RaftAssistantSettingChangesNetworkApi(sharedStores.networkClient(environment.storeScope)),
                )
            }
        }
    // Settings › Appearance › Assistant (web `AssistantOtterSettingsSection`).
    val appearanceAssistantUserId = session?.user?.id?.trim()?.takeIf { it.isNotBlank() }
    val appearanceAssistantRole = session?.currentServerSummary()?.role
    val appearanceAssistantSource =
        if (route.page == SettingsNativeDetailPage.Appearance) {
            remember(sharedStores, environment.storeScope, assistantChangesServerId, appearanceAssistantUserId, appearanceAssistantRole) {
                SettingsAppearanceAssistantSource(
                    store = sharedStores.myAssistantStore(environment.storeScope),
                    featureFlags = sharedStores.serverFeatureFlags,
                    serverId = assistantChangesServerId,
                    userId = appearanceAssistantUserId,
                    serverRole = appearanceAssistantRole,
                    onOpenAssistantSettings = { agentId ->
                        pager.openAssistantSettings(environment.storeScope, assistantChangesServerId, agentId)
                    },
                )
            }
        } else {
            null
        }

    // A Settings search result opened this page at a setting: its row is brought into view and located.
    ProvideSettingsSearchLocator(pager.pageData.params) {
    CompositionLocalProvider(LocalAssistantSettingChangesSource provides assistantChangesSource) {
    SettingsNativeDetailPageContent(
        session = session,
        authDataSource = environment.authDataSource,
        settingsCapabilities = environment.settingsCapabilities,
        clearStorage = environment.dataSource::clearStorage,
        settingsState = settingsState,
        notificationPreferenceSnapshot = notificationPreferenceSnapshot,
        onSettingsIntent = settingsViewModel::dispatch,
        route = route,
        onBack = closePage,
        onOpenRouterPage = { jumpPage(pager, "router") },
        onOpenAdministrationPage = { pager.openSettingsAdministrationPage(environment.storeScope) },
        onOpenHandsFeedbackPage = { pager.openSettingsHandsFeedbackPage(environment.storeScope) },
        onOpenSourceLicensesPage = { openNativePage(SettingsNativeDetailPage.OpenSourceLicenses) },
        onOpenApiEnvironmentPage = { openNativePage(SettingsNativeDetailPage.ApiEnvironment) },
        onOpenDiagnosticsPage = { openNativePage(SettingsNativeDetailPage.Diagnostics) },
        onOpenDeveloperPage = { openNativePage(SettingsNativeDetailPage.Developer) },
        onOpenLocalFeatureOverridesPage = { openNativePage(SettingsNativeDetailPage.LocalFeatureOverrides) },
        onOpenLocalFeatureOverridePage = { key ->
            openNativePage(SettingsNativeDetailPage.LocalFeatureOverride, key)
        },
        onOpenThemePage = { openNativePage(SettingsNativeDetailPage.Theme) },
        onMessageAlignmentSelected = {},
        onCompactConsecutiveMessagesSelected = {},
        onForegroundMessageBannersSelected = {},
        onServerDrawerSelected = {},
        bottomContentPadding = raftBottomSafeAreaPadding() + RaftAppSpacing.Lg,
        timeContext = null,
        diagnosticsLogger = { message -> bridge.log("settings_native_detail $message") },
        serverPublicVisibilityRepository = environment.serverPublicVisibilityRepository,
        serverAppearanceRepository = environment.serverAppearanceRepository,
        memberRemovalImpactRepository = environment.memberRemovalImpactRepository,
        authStore = environment.authStore,
        networkClient = remember(sharedStores, environment.storeScope) { sharedStores.networkClient(environment.storeScope) },
        // Only the Pro theme gate opens it: the upgrade dialog (`pro_theme`) where the app offers
        // upgrades, the view-only Plan & Billing page on iOS.
        onOpenBillingPage = {
            if (settingsBillingOffersUpgrade()) {
                pager.openRaftUpgradeDialog(RaftUpgradeGate.ProTheme, environment.storeScope)
            } else {
                pager.openSettingsBillingPage(environment.storeScope)
            }
        },
        webBaseUrl = environment.webBaseUrl,
        onLogout = { pager.openLoginReplacingCurrentPage() },
        // Server's archived channels and agents (web `nav.toChannel` / `toAgent` / `toAgentWorkspace`).
        onOpenArchivedChannel = { channel, serverId ->
            pager.openSettingsArchivedChannel(
                channel = channel,
                storeScope = environment.storeScope,
                onWarn = bridge::logWarn,
                serverId = serverId ?: session?.currentServerId ?: environment.storeScope.initialServerId,
            )
        },
        onOpenArchivedAgent = { agentId, workspace, serverId ->
            pager.openSettingsArchivedAgent(
                agentId = agentId,
                serverId = serverId ?: session?.currentServerId,
                workspace = workspace,
                storeScope = environment.storeScope,
                onWarn = bridge::logWarn,
            )
        },
        onOpenComputer = { machineId ->
            val identity = settingsComputerRouteIdentity(session?.currentServerId, machineId)
            if (identity != null) {
                pager.openSettingsComputerPage(environment.storeScope, identity)
            } else {
                pager.openSettingsComputersPage(environment.storeScope)
            }
        },
        appearanceAssistantSource = appearanceAssistantSource,
        earlyAccessVisible = earlyAccessPolicy.visible,
        earlyAccessChannel = earlyAccessPolicy.channel,
        serverDeleteRefundEnabled = serverDeleteRefundEnabled,
        onSyncHomeSessionServers = {
            sharedStores.sharedHomeStore(environment.storeScope)?.dispatch(SharedHomeIntent.SyncSessionServers)
        },
        onClearAccountLocalDataForSignOut = { targetSession ->
            sharedStores.clearAccountLocalDataForSignOut(targetSession)
        },
    )
    }
    }
}

/**
 * While the Notifications page of [serverId] is open, routes the viewer's server notification preference
 * push (`notification_prefs:updated` with a server mode, from another device or the web) into the page's
 * settings store, which refetches the preference (single-flight). The last-known copy is refreshed by the
 * process-level refresher whether or not this page is open.
 */
@Composable
private fun SettingsServerNotificationRealtimeEffect(
    owner: SharedRealtimeDomainEventOwner,
    serverId: String?,
    dispatch: (SharedSettingsIntent) -> Unit,
) {
    val latestDispatch by rememberUpdatedState(dispatch)
    DisposableEffect(owner, serverId) {
        if (serverId == null) return@DisposableEffect onDispose {}
        val sink =
            RealtimeGuardedActiveThreadSink { eventServerId, event ->
                if (settingsServerNotificationRealtimeEventApplies(eventServerId, event, serverId)) {
                    latestDispatch(SharedSettingsIntent.ApplyRealtimeEvent(serverId, event))
                }
            }
        owner.registerGuardedActiveThreadSink(sink)
        onDispose { owner.unregisterGuardedActiveThreadSink(sink) }
    }
}

/** Whether a realtime event is the viewer's notification preference change for the open page's [serverId]. */
internal fun settingsServerNotificationRealtimeEventApplies(
    eventServerId: String,
    event: RealtimeEvent,
    serverId: String,
): Boolean =
    event is ServerNotificationPreferencesChanged &&
        eventServerId.trim() == serverId.trim() &&
        event.serverId.value.trim() == serverId.trim()

internal enum class SettingsAboutEarlyAccessPolicyAction {
    Ignore,
    ApplyOnly,
    ApplyAndRefreshStatus,
}

/**
 * Decides how Settings › About applies a resolved server Early access policy to the host channel
 * store: waits for the stored auth session to load so an unresolved initial `null` session never
 * wipes the active channel to `main`, applies once on initial resolution without a redundant status
 * refresh (`LoadPageContent(About)` already checks status), and triggers a status refresh only when
 * the policy actually changes afterwards.
 */
internal fun settingsAboutEarlyAccessPolicyAction(
    page: SettingsNativeDetailPage,
    sessionLoaded: Boolean,
    hasSession: Boolean = true,
    lastAppliedPolicy: RaftEarlyAccessFlagPolicy?,
    policy: RaftEarlyAccessFlagPolicy,
): SettingsAboutEarlyAccessPolicyAction {
    if (page != SettingsNativeDetailPage.About || !sessionLoaded || !hasSession) {
        return SettingsAboutEarlyAccessPolicyAction.Ignore
    }
    return when (lastAppliedPolicy) {
        null -> SettingsAboutEarlyAccessPolicyAction.ApplyOnly
        policy -> SettingsAboutEarlyAccessPolicyAction.Ignore
        else -> SettingsAboutEarlyAccessPolicyAction.ApplyAndRefreshStatus
    }
}

@Composable
internal fun SettingsNativeDetailPageContent(
    session: StoredAuthSession?,
    authDataSource: SharedAuthDataSource,
    settingsCapabilities: BridgeSettingsPlatformCapabilities,
    clearStorage: suspend (String) -> DataResult<SharedSettingsStorageSnapshot> = settingsCapabilities::clearStorage,
    settingsState: SharedSettingsState,
    notificationPreferenceSnapshot: NotificationPreferenceSnapshot,
    onSettingsIntent: (SharedSettingsIntent) -> Unit,
    route: SettingsNativeDetailRoute,
    onBack: () -> Unit,
    onOpenRouterPage: () -> Unit,
    onOpenAdministrationPage: () -> Unit,
    onOpenHandsFeedbackPage: () -> Unit,
    onOpenSourceLicensesPage: () -> Unit,
    onOpenApiEnvironmentPage: () -> Unit,
    onOpenDiagnosticsPage: () -> Unit,
    onOpenDeveloperPage: (() -> Unit)? = null,
    onOpenLocalFeatureOverridesPage: () -> Unit,
    onOpenLocalFeatureOverridePage: (String) -> Unit,
    /** Appearance's "Theme on <server>" row (Web `ServerThemeLink`): Settings > Theme. */
    onOpenThemePage: () -> Unit = {},
    onMessageAlignmentSelected: (MyMessageAlignmentPreference) -> Unit,
    onCompactConsecutiveMessagesSelected: (Boolean) -> Unit,
    onForegroundMessageBannersSelected: (Boolean) -> Unit,
    onServerDrawerSelected: (Boolean) -> Unit,
    bottomContentPadding: Dp,
    timeContext: RaftTimeContext?,
    diagnosticsLogger: (String) -> Unit = {},
    onSessionCleared: (StoredAuthSession) -> Unit = {},
    serverPublicVisibilityRepository: ServerPublicVisibilityRepository? = null,
    /** With [authStore], drives Settings > Theme's server themes; null shows light and dark only. */
    serverAppearanceRepository: ServerAppearanceRepository? = null,
    /** Leave server's confirmation reads what leaving takes offline; null says nothing about Computers. */
    memberRemovalImpactRepository: MemberRemovalImpactRepository? = null,
    authStore: RaftAuthSessionStore? = null,
    /** The shared network client: Server's archived channels and agents; null hides them. */
    networkClient: RaftNetworkClient? = null,
    onOpenBillingPage: () -> Unit = {},
    webBaseUrl: String = "",
    /** Server's archived channel row: opens the (read-only) channel in [serverId]. */
    onOpenArchivedChannel: (ArchivedChannel, serverId: String?) -> Unit = { _, _ -> },
    /** Server's archived agent row (workspace false) or its View workspace (true): opens the agent in [serverId]. */
    onOpenArchivedAgent: (agentId: String, workspace: Boolean, serverId: String?) -> Unit = { _, _, _ -> },
    /** Leave server blocking Computer row's "Delete computer" link: opens the Computer page. */
    onOpenComputer: ((machineId: String) -> Unit)? = null,
    /** Viewer's personal assistant binding for Settings › Appearance (web `AssistantOtterSettingsSection`). */
    appearanceAssistantSource: SettingsAppearanceAssistantSource? = null,
    /** Server-driven visibility gate (`mobile_early_access_visible_v0`, `#proj-mobile:e48030bc`). */
    earlyAccessVisible: Boolean = false,
    /** Server-driven Early access target channel (`variant` on early-access flags, fallback `beta`). */
    earlyAccessChannel: String = DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL,
    /** Current server's `server_delete_refund` flag: Delete Server's confirmation says the card refund. */
    serverDeleteRefundEnabled: Boolean = false,
    /** Propagates updated server metadata (avatar/name) from stored auth session to Home switcher & titlebar. */
    onSyncHomeSessionServers: () -> Unit = {},
    /** RFC v9 §6.3 Guardrail 2b: wipes the signing-out account's SQLite partitions & MMKV outbox before logout. */
    onClearAccountLocalDataForSignOut: suspend (StoredAuthSession?) -> Boolean = { false },
    onLogout: () -> Unit
) {
    val diagnosticsSnapshot =
        (settingsState.diagnostics as? ScreenLoadState.Content<SharedSettingsDiagnosticsSnapshot>)?.data
    val localFeatureOverridesAvailable = diagnosticsSnapshot.localFeatureOverridesAvailable()
    val selectedLocalFeatureOverrideKey =
        route.itemId.takeIf { route.page == SettingsNativeDetailPage.LocalFeatureOverride }

    val localFeatureOverrideAvailabilityResolved =
        settingsState.diagnostics !is ScreenLoadState.Loading
    LaunchedEffect(
        route.page,
        route.itemId,
        localFeatureOverrideAvailabilityResolved,
        localFeatureOverridesAvailable,
    ) {
        if (
            shouldCloseLocalFeatureOverridePage(
                route = route,
                availabilityResolved = localFeatureOverrideAvailabilityResolved,
                available = localFeatureOverridesAvailable,
            )
        ) {
            onBack()
        }
    }

    LaunchedEffect(settingsState.effect) {
        val effect = settingsState.effect ?: return@LaunchedEffect
        when (effect) {
            SharedSettingsEffect.Logout -> {
                val clearedSession = session
                runCatchingPreservingCancellation { authDataSource.logout() }
                if (clearedSession != null) {
                    onSessionCleared(clearedSession)
                }
                onLogout()
            }
            SharedSettingsEffect.LogoutAndClearLocalData -> {
                val clearedSession = session
                runCatchingPreservingCancellation { onClearAccountLocalDataForSignOut(clearedSession) }
                runCatchingPreservingCancellation { authDataSource.logout() }
                if (clearedSession != null) {
                    onSessionCleared(clearedSession)
                }
                onLogout()
            }
            is SharedSettingsEffect.ApiEnvironmentChanged -> {
                settingsCapabilities.bridgeToast(effect.message)
                val clearedSession = session
                // SharedSettingsDataSource.applyApiEnvironmentChange (and the Android bridge
                // fallback) already revoked the prior session against the old server and cleared
                // local session/caches before switching environments; calling authDataSource.logout()
                // here would only emit a redundant logout clear or target the newly selected server.
                if (clearedSession != null) {
                    onSessionCleared(clearedSession)
                }
                onLogout()
            }
            is SharedSettingsEffect.OpenUrl -> {
                settingsCapabilities.openExternalUrl(effect.url)
            }
            is SharedSettingsEffect.CopyText -> {
                settingsCapabilities.bridgeCopyToClipboard(effect.text)
            }
            SharedSettingsEffect.CopyDiagnostics -> {
                val ok = settingsCapabilities.copyDiagnostics()
                if (ok) {
                    onSettingsIntent(SharedSettingsIntent.Refresh)
                }
            }
            SharedSettingsEffect.ShareDiagnostics -> {
                settingsCapabilities.shareDiagnostics()
            }
            SharedSettingsEffect.ClearDiagnostics -> {
                val ok = settingsCapabilities.clearDiagnostics()
                if (ok) {
                    onSettingsIntent(SharedSettingsIntent.Refresh)
                }
            }
            SharedSettingsEffect.SendFeedback -> onOpenHandsFeedbackPage()
            SharedSettingsEffect.RequestNotificationPermission -> {
                val result = settingsCapabilities.requestNotificationPermission()
                onSettingsIntent(SharedSettingsIntent.CompleteSystemNotificationAction(MOBILE_ACTION_PERMISSION, result))
            }
            SharedSettingsEffect.OpenNotificationSettings -> {
                val result = settingsCapabilities.openNotificationSettings()
                onSettingsIntent(SharedSettingsIntent.CompleteSystemNotificationAction(MOBILE_ACTION_SETTINGS, result))
            }
            SharedSettingsEffect.SendTestNotification -> {
                // The server sends it through the real transport to this device (contract §6); the
                // local test only runs where that path is not available (no registration, older server).
                val result =
                    build.raft.app.data.raftSendServerTestNotification().toSystemNotificationActionResult()
                        ?: settingsCapabilities.sendTestNotification()
                onSettingsIntent(SharedSettingsIntent.CompleteSystemNotificationAction(MOBILE_ACTION_TEST_NOTIFICATION, result))
            }
            is SharedSettingsEffect.ClearStorage -> {
                val result = clearStorage(effect.target)
                when (result) {
                    is DataResult.Content -> {
                        onSettingsIntent(
                            SharedSettingsIntent.CompleteStorageClear(
                                effect.target,
                                ok = true,
                                snapshot = result.data
                            )
                        )
                    }
                    is DataResult.Empty -> {
                        onSettingsIntent(
                            SharedSettingsIntent.CompleteStorageClear(
                                effect.target,
                                ok = false,
                                code = result.reason.name,
                                emptyReason = result.reason
                            )
                        )
                    }
                    is DataResult.Error -> {
                        onSettingsIntent(
                            SharedSettingsIntent.CompleteStorageClear(
                                effect.target,
                                ok = false,
                                code = result.error.code,
                                screenError = result.error
                            )
                        )
                    }
                    is DataResult.NoPermission -> {
                        onSettingsIntent(
                            SharedSettingsIntent.CompleteStorageClear(
                                effect.target,
                                ok = false,
                                code = result.blocker.code,
                                permissionBlocker = result.blocker
                            )
                        )
                    }
                }
            }
            else -> Unit
        }
        onSettingsIntent(SharedSettingsIntent.ConsumeEffect)
    }

    var serverProfileName by remember { mutableStateOf("") }
    var serverProfileNameBaseline by remember { mutableStateOf<String?>(null) }
    var languageRegionPick by remember { mutableStateOf<SettingsLanguageRegionPick?>(null) }
    val currentAppFontSize = RaftAppFontSizeRuntime.observeSelectedKey()
    val currentServerSnapshot = settingsState.server.currentContent()
    val currentLanguageRegionSnapshot = settingsState.languageRegion.currentContent()
    val currentServerProfile = settingsState.server.currentContent()?.profile
    val currentServerName = currentServerProfile?.name ?: session?.currentServerSummary()?.name.orEmpty()
    // The saved name moves (first load, Save, a rename elsewhere): the draft follows it only while it is
    // untouched or already says the same, never over someone typing (a reset ends an open IME
    // composition, #proj-mobile:#519).
    LaunchedEffect(currentServerName) {
        val baseline = serverProfileNameBaseline
        if (baseline == null || serverProfileName == baseline || serverProfileName.trim() == currentServerName.trim()) {
            serverProfileName = currentServerName
        }
        serverProfileNameBaseline = currentServerName
    }

    // `app_setting_changed.surface`: the app preference rows are all under Appearance (1.27.0).
    val appSettingSurface = RaftAppSettingSurface.SettingsAppearance
    val appPreferenceActions =
        SettingsAppPreferenceActions(
            surface = appSettingSurface,
            onAlignmentChange = { itemId ->
                onSettingsIntent(SharedSettingsIntent.SetMessageAlignment(itemId ?: "left", appSettingSurface))
                onMessageAlignmentSelected(MyMessageAlignmentPreference.fromStorageKey(itemId))
            },
            onLinkOpenModeChange = { itemId ->
                onSettingsIntent(
                    SharedSettingsIntent.SetLinkOpenMode(
                        itemId ?: LinkOpenMode.Default.storageKey,
                        appSettingSurface
                    )
                )
            },
            onCompactConsecutiveMessagesChange = { enabled ->
                onSettingsIntent(SharedSettingsIntent.SetCompactConsecutiveMessages(enabled, appSettingSurface))
                onCompactConsecutiveMessagesSelected(enabled)
            },
            onLongMessageCollapseChange = { enabled ->
                onSettingsIntent(SharedSettingsIntent.SetLongMessageCollapseEnabled(enabled, appSettingSurface))
            },
            onNewMessageMenuChange = { enabled ->
                onSettingsIntent(SharedSettingsIntent.SetNewMessageMenuEnabled(enabled, appSettingSurface))
            },
            onComposerSendKeyChange = { enabled ->
                onSettingsIntent(SharedSettingsIntent.SetComposerSendKey(enabled, appSettingSurface))
            },
            onMultiShellHostChange = { enabled ->
                onSettingsIntent(SharedSettingsIntent.SetMultiShellHostEnabled(enabled, appSettingSurface))
            },
            onDesktopModeOnLargeScreenChange = { enabled ->
                onSettingsIntent(SharedSettingsIntent.SetDesktopModeOnLargeScreen(enabled, appSettingSurface))
            },
            onServerDrawerChange = { enabled ->
                onSettingsIntent(SharedSettingsIntent.SetServerDrawerEnabled(enabled, appSettingSurface))
                onServerDrawerSelected(enabled)
            },
            diagnosticsLogger = diagnosticsLogger,
        )
    val appPreferenceVisibility = rememberSettingsAppPreferenceVisibility()

    SettingsDetailShell(
        title = settingsNativeDetailPageTitle(route),
        subtitle = "",
        iconName = settingsNativeDetailPageIcon(route.page),
        onBack = onBack,
        trailingContent = null,
        nativeInterceptsBack = selectedLocalFeatureOverrideKey != null,
    ) {
        if (selectedLocalFeatureOverrideKey != null) {
            val selectedOverride =
                diagnosticsSnapshot
                    ?.registeredLocalFeatureOverrides()
                    ?.firstOrNull { it.key == selectedLocalFeatureOverrideKey }
            if (localFeatureOverridesAvailable && selectedOverride != null) {
                SharedSettingsLocalFeatureOverrideDetailContent(
                    flag = selectedOverride,
                    actionState = settingsState.actionState,
                    bottomContentPadding = bottomContentPadding,
                    onSetOverride = { key, mode ->
                        onSettingsIntent(SharedSettingsIntent.SetDiagnosticFeatureFlagOverride(key, mode))
                    },
                    onExportEvidence = { onSettingsIntent(SharedSettingsIntent.ShareDiagnostics) }
                )
            } else {
                SettingsSharedPlaceholder(
                    title = "Local Feature Overrides",
                    detail = "This internal-only feature override is unavailable in this build.",
                    iconName = RaftLucideIconName.SlidersHorizontal,
                    bottomContentPadding = bottomContentPadding
                )
            }
        } else when (route.page) {
            SettingsNativeDetailPage.LanguageRegion ->
                SettingsLanguageRegionContent(
                    state = settingsState.languageRegion,
                    mobileState = settingsState.mobile,
                    actionState = settingsState.actionState,
                    pick = languageRegionPick,
                    bottomContentPadding = bottomContentPadding,
                    onPick = { pick ->
                        currentLanguageRegionSnapshot
                            ?.let { snapshot -> settingsLanguageRegionApplyIntent(snapshot, pick) }
                            ?.let { intent ->
                                languageRegionPick = pick
                                onSettingsIntent(intent)
                            }
                    },
                    onServerTranslationChange = { enabled ->
                        onSettingsIntent(SharedSettingsIntent.SetLanguageRegionServerTranslation(enabled))
                    },
                    onLocaleChange = { localeTag ->
                        onSettingsIntent(SharedSettingsIntent.SetLocale(localeTag))
                    },
                    onRetry = { onSettingsIntent(SharedSettingsIntent.Refresh) }
                )
            SettingsNativeDetailPage.Appearance ->
                SettingsAppearanceContent(
                    state = settingsState.appearance,
                    actionState = settingsState.actionState,
                    fontSizeDraft = currentAppFontSize,
                    bottomContentPadding = bottomContentPadding,
                    onFontSizeDraftChange = { selected ->
                        RaftAppFontSizeRuntime.select(selected)
                        onSettingsIntent(
                            SharedSettingsIntent.UpdateAppearance(
                                SettingsAppearanceUpdateRequest(selected)
                            )
                        )
                    },
                    onSave = {},
                    onComposerSendKeyChange = { sendKey ->
                        onSettingsIntent(SharedSettingsIntent.UpdateComposerSendKey(sendKey))
                    },
                    onRetry = { onSettingsIntent(SharedSettingsIntent.Refresh) },
                    showModeCard = settingsAppearanceShowsModeCard(session),
                    preferences = settingsState.mobile.currentContent(),
                    preferenceActions = appPreferenceActions,
                    preferenceVisibility = appPreferenceVisibility,
                    themeServerName = session?.settingsThemeServer()?.name,
                    onOpenTheme = onOpenThemePage,
                    assistantSource = appearanceAssistantSource,
                )
            SettingsNativeDetailPage.Theme -> {
                val serverTheme =
                    if (serverAppearanceRepository != null && authStore != null) {
                        rememberSettingsServerThemeBinding(
                            repository = serverAppearanceRepository,
                            authStore = authStore,
                            onToast = settingsCapabilities::bridgeToast,
                            onOpenBilling = onOpenBillingPage,
                        )
                    } else {
                        null
                    }
                SettingsThemeContent(
                    serverTheme = serverTheme,
                    bottomContentPadding = bottomContentPadding,
                )
            }
            SettingsNativeDetailPage.Server -> {
                val currentServer = session?.currentServerSummary()
                // Left or deleted the server (web DangerZoneSection `handleLeave` / DeleteServerConfirmDialog
                // `handleDelete`, then serverStore drops the membership and selects another): re-read the
                // server list, which drops this one and moves the selection, then close the page.
                val left = settingsServerLeftOrDeleted(settingsState.actionState)
                LaunchedEffect(left) {
                    if (left) {
                        runCatchingPreservingCancellation { authDataSource.loadServers() }
                        onBack()
                    }
                }
                val serverProfileMutated =
                    settingsState.actionState?.let { state ->
                        !state.inProgress &&
                            state.errorCode == null &&
                            state.emptyReason == null &&
                            (state.action == SERVER_ACTION_AVATAR_UPLOAD || state.action == SERVER_ACTION_PROFILE_SAVE)
                    } == true
                LaunchedEffect(serverProfileMutated, currentServerSnapshot?.profile?.avatarUrl, currentServerSnapshot?.profile?.name) {
                    if (serverProfileMutated) {
                        onSyncHomeSessionServers()
                    }
                }
                val publicAccess =
                    rememberSettingsServerPublicAccessBinding(
                        repository = serverPublicVisibilityRepository,
                        serverId = currentServer?.id?.value,
                        role = currentServer?.role,
                        authDataSource = authDataSource,
                        webBaseUrl = webBaseUrl,
                        onCopyUrl = { url -> settingsCapabilities.bridgeCopyToClipboard(url) }
                    )
                val archive =
                    rememberSettingsServerArchive(
                        networkClient,
                        currentServer?.id?.value,
                        currentServer?.role,
                        onOpenChannel = { channel, archivedServerId ->
                            onOpenArchivedChannel(channel, archivedServerId ?: currentServer?.id?.value)
                        },
                        onOpenAgent = { agentId, archivedServerId ->
                            onOpenArchivedAgent(agentId, false, archivedServerId ?: currentServer?.id?.value)
                        },
                        onOpenAgentWorkspace = { agentId, archivedServerId ->
                            onOpenArchivedAgent(agentId, true, archivedServerId ?: currentServer?.id?.value)
                        },
                    )
                val orphanedJointChannels =
                    rememberSettingsOrphanedJointChannels(
                        networkClient = networkClient,
                        serverId = currentServer?.id?.value,
                        serverName = currentServerSnapshot?.profile?.name?.takeIf { it.isNotBlank() } ?: currentServer?.name.orEmpty(),
                        role = currentServer?.role,
                        onToast = settingsCapabilities::bridgeToast,
                        onChannelDisconnected = {
                            archive?.dispatch(
                                build.raft.app.data.SharedServerArchiveIntent.Load(
                                    currentServer?.id?.value,
                                    build.raft.app.data.serverRoleCanArchiveChannels(currentServer?.role),
                                )
                            )
                        },
                    )
                val deleteBilling =
                    remember(networkClient, currentServer?.id?.value, serverDeleteRefundEnabled) {
                        val serverId = currentServer?.id?.value?.takeIf { it.isNotBlank() }
                        if (networkClient != null && serverId != null) {
                            SettingsServerDeleteBillingBinding(
                                serverId = serverId,
                                refundEnabled = serverDeleteRefundEnabled,
                                loadSummary = { targetServerId ->
                                    loadServerBillingSubscriptionSummary(networkClient, targetServerId)
                                },
                            )
                        } else {
                            null
                        }
                    }
                SharedSettingsServerContent(
                    payload = settingsState.server.toServerPayload(
                        session = session,
                        refreshing = settingsState.isRefreshing(SharedSettingsDestination.Server),
                        actionState = settingsState.actionState,
                        timeContext = timeContext
                    ),
                    profileName = serverProfileName,
                    onProfileNameChange = { serverProfileName = it },
                    serverSnapshot = currentServerSnapshot,
                    serverRole = session?.currentServerSummary()?.role.orEmpty(),
                    expectedServerSlug = currentServer?.slug.orEmpty(),
                    actionState = settingsState.actionState,
                    bottomContentPadding = bottomContentPadding,
                    publicAccess = publicAccess,
                    archive = archive,
                    orphanedJointChannels = orphanedJointChannels,
                    leaveImpact =
                        memberRemovalImpactRepository?.let { repository ->
                            SettingsServerLeaveImpactBinding(
                                repository = repository,
                                serverId = currentServer?.id?.value,
                                currentUserId = session?.user?.id,
                                onOpenComputer = onOpenComputer,
                            )
                        },
                    deleteBilling = deleteBilling,
                ) { action, itemId ->
                    when (action) {
                        SERVER_ACTION_PROFILE_SAVE ->
                            itemId?.trim()?.takeIf { it.isNotBlank() }?.let {
                                onSettingsIntent(SharedSettingsIntent.UpdateServerProfile(SettingsServerProfileUpdateRequest(name = it)))
                            }
                        SERVER_ACTION_AVATAR_UPLOAD ->
                            onSettingsIntent(SharedSettingsIntent.RequestServerAvatarUpload)
                        // Leave server's dialog confirmed (web DangerZoneSection `handleLeave`).
                        SERVER_ACTION_LEAVE -> onSettingsIntent(SharedSettingsIntent.LeaveServer)
                        // Delete Server's dialog confirmed with the typed slug (web DeleteServerConfirmDialog).
                        SERVER_ACTION_DELETE ->
                            onSettingsIntent(SharedSettingsIntent.DeleteServer(SettingsServerDeleteRequest(confirmationName = itemId.orEmpty())))
                        "openAdministration" -> onOpenAdministrationPage()
                        else -> Unit
                    }
                }
            }
            SettingsNativeDetailPage.Notifications,
            SettingsNativeDetailPage.ServerNotifications ->
                SettingsNotificationsContent(
                    serverOnly = route.page == SettingsNativeDetailPage.ServerNotifications,
                    state = settingsState.mobile,
                    actionState = settingsState.actionState,
                    bottomContentPadding = bottomContentPadding,
                    notificationPreferenceSnapshot = notificationPreferenceSnapshot,
                    preferenceBusy =
                        settingsState.actionState?.inProgress == true &&
                            settingsState.actionState?.action in
                            setOf(MOBILE_ACTION_NOTIFICATION_PREFERENCE, MOBILE_ACTION_SERVER_MUTE),
                    foregroundKeepAliveBusy =
                        settingsState.actionState?.inProgress == true &&
                            settingsState.actionState?.action in
                            setOf(MOBILE_ACTION_FOREGROUND_KEEP_ALIVE, MOBILE_ACTION_SERVER_MUTE),
                    foregroundMessageBannersBusy =
                        settingsState.actionState?.inProgress == true &&
                            settingsState.actionState?.action in
                            setOf(MOBILE_ACTION_FOREGROUND_MESSAGE_BANNERS, MOBILE_ACTION_SERVER_MUTE),
                    onNotificationPreferenceChange = { enabled ->
                        onSettingsIntent(SharedSettingsIntent.SetNotificationPreference(enabled))
                        if (enabled) {
                            onSettingsIntent(SharedSettingsIntent.RequestNotificationPermission)
                        }
                    },
                    onForegroundKeepAlivePreferenceChange = { enabled ->
                        onSettingsIntent(SharedSettingsIntent.SetForegroundKeepAlivePreference(enabled))
                        if (enabled) {
                            onSettingsIntent(SharedSettingsIntent.RequestNotificationPermission)
                        }
                    },
                    onForegroundMessageBannersChange = { enabled ->
                        onSettingsIntent(SharedSettingsIntent.SetForegroundMessageBanners(enabled))
                        onForegroundMessageBannersSelected(enabled)
                    },
                    onServerNotificationModeChange = { mode ->
                        onSettingsIntent(SharedSettingsIntent.SetServerNotificationMode(mode))
                    },
                    onPushPreviewModeChange = { mode ->
                        onSettingsIntent(SharedSettingsIntent.SetPushPreviewMode(mode))
                    },
                    onPermission = { onSettingsIntent(SharedSettingsIntent.RequestNotificationPermission) },
                    onSettings = { onSettingsIntent(SharedSettingsIntent.OpenNotificationSettings) },
                    onTest = { onSettingsIntent(SharedSettingsIntent.SendTestNotification) },
                    onRetry = { onSettingsIntent(SharedSettingsIntent.Refresh) },
                    servers = remember(session) { settingsNotificationServers(session) },
                )
            SettingsNativeDetailPage.About ->
                SharedSettingsAboutContent(
                    state = settingsState.about,
                    fallback = appShellAboutFallback(session),
                    developerState = settingsState.developer,
                    updateCheck = settingsState.developer.currentContent()?.updateCheck,
                    actionState = settingsState.actionState,
                    bottomContentPadding = bottomContentPadding,
                    onCopyBuild = { summary ->
                        settingsCapabilities.bridgeCopyToClipboard(summary)
                    },
                    webUrl = sharedSettingsResolvedWebBaseUrl(settingsState.developer.configuredWebBaseUrlOrNull()),
                    onOpenUrl = { url -> settingsCapabilities.openUrl(url) },
                    onCheckHandsUpdate = {
                        onSettingsIntent(SharedSettingsIntent.CheckHandsUpdate)
                    },
                    onPrefetchReleaseNotes = { url ->
                        settingsCapabilities.prefetchReleaseNotes(url)
                    },
                    onOpenSourceLicenses = onOpenSourceLicensesPage,
                    onCopyEnvironmentInfo = { onSettingsIntent(SharedSettingsIntent.CopyDiagnostics) },
                    onOpenApiEnvironment = onOpenApiEnvironmentPage,
                    onOpenDiagnostics = onOpenDiagnosticsPage,
                    onOpenDeveloper = onOpenDeveloperPage,
                    earlyAccessVisible = earlyAccessVisible,
                    earlyAccessChannel = earlyAccessChannel,
                    onToggleEarlyAccessChannel = { enableEarlyAccess ->
                        onSettingsIntent(
                            SharedSettingsIntent.SetHandsUpdateChannel(
                                settingsAboutEarlyAccessChannelForToggle(enableEarlyAccess, earlyAccessChannel)
                            )
                        )
                    },
                )
            SettingsNativeDetailPage.VoiceDictation ->
                SettingsVoiceDictationContent(session = session, bottomContentPadding = bottomContentPadding)
            SettingsNativeDetailPage.OpenSourceLicenses ->
                SharedSettingsOpenSourceLicensesContent(
                    state = settingsState.openSourceLicenses,
                    bottomContentPadding = bottomContentPadding,
                    onOpenUrl = { url -> settingsCapabilities.openUrl(url) }
                )
            SettingsNativeDetailPage.Developer ->
                SharedSettingsDeveloperContent(
                    state = settingsState.developer,
                    actionState = settingsState.actionState,
                    bottomContentPadding = bottomContentPadding,
                    onOpenApiEnvironment = onOpenApiEnvironmentPage,
                    onOpenDiagnostics = onOpenDiagnosticsPage,
                    onOpenRouter = onOpenRouterPage,
                )
            SettingsNativeDetailPage.ApiEnvironment ->
                SharedSettingsApiEnvironmentContent(
                    state = settingsState.developer,
                    actionState = settingsState.actionState,
                    bottomContentPadding = bottomContentPadding,
                    onSaveApiEnvironment = { request ->
                        onSettingsIntent(SharedSettingsIntent.SaveApiEnvironment(request))
                    }
                )
            SettingsNativeDetailPage.Diagnostics ->
                SharedSettingsDiagnosticsContent(
                    state = settingsState.diagnostics,
                    actionState = settingsState.actionState,
                    bottomContentPadding = bottomContentPadding,
                    onCopyValue = { value -> settingsCapabilities.bridgeCopyToClipboard(value) },
                    onCopyLogs = { onSettingsIntent(SharedSettingsIntent.CopyDiagnostics) },
                    onShareLogs = { onSettingsIntent(SharedSettingsIntent.ShareDiagnostics) },
                    onSetDiagnosticFeatureFlagOverride = { key, mode ->
                        onSettingsIntent(SharedSettingsIntent.SetDiagnosticFeatureFlagOverride(key, mode))
                    },
                    onOpenLocalFeatureOverrides = {
                        if (localFeatureOverridesAvailable) {
                            onOpenLocalFeatureOverridesPage()
                        }
                    },
                    onSendFeedback = { onSettingsIntent(SharedSettingsIntent.SendFeedback) }
                )
            SettingsNativeDetailPage.LocalFeatureOverrides ->
                if (localFeatureOverridesAvailable && diagnosticsSnapshot != null) {
                    SharedSettingsLocalFeatureOverridesContent(
                        snapshot = diagnosticsSnapshot,
                        bottomContentPadding = bottomContentPadding,
                        onOpenOverride = onOpenLocalFeatureOverridePage,
                    )
                } else {
                    SettingsSharedPlaceholder(
                        title = "Local Feature Overrides",
                        detail = "This internal-only feature override page is unavailable in this build.",
                        iconName = RaftLucideIconName.SlidersHorizontal,
                        bottomContentPadding = bottomContentPadding
                    )
                }
            SettingsNativeDetailPage.LocalFeatureOverride -> Unit
        }
    }
}

@Composable
internal fun SharedSettingsSectionContent(
    payload: RaftSharedSettingsPayload,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    onCopyValue: ((String) -> Unit)? = null,
    onAction: (String, String?) -> Unit
) {
    LazyColumn(
        // The 16dp content inset stays under a mouse or trackpad; the cards move 16 apart there
        // (12 with a finger: sizing v12, raft-ui 0.65 desktop density).
        modifier = Modifier.fillMaxSize().background(RaftColor.Canvas).raftSafeAreaHorizontalPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(RaftTheme.controls.settingsCardGap)
    ) {
        payload.sections.forEach { section ->
            item { SharedSettingsSectionCard(section, onCopyValue, onAction) }
        }
        item { Spacer(Modifier.height(bottomContentPadding)) }
    }
}

private fun <T> ScreenLoadState<T>.currentContent(): T? =
    (this as? ScreenLoadState.Content<T>)?.data

@Composable
private fun settingsNativeDetailPageTitle(route: SettingsNativeDetailRoute): String =
    when (route.page) {
        SettingsNativeDetailPage.LanguageRegion -> stringResource(Res.string.settings_language_region_title)
        SettingsNativeDetailPage.Appearance -> stringResource(Res.string.settings_appearance_title)
        SettingsNativeDetailPage.Notifications -> stringResource(Res.string.settings_notifications_title)
        SettingsNativeDetailPage.VoiceDictation -> stringResource(Res.string.settings_voice_dictation_title)
        SettingsNativeDetailPage.Theme -> stringResource(Res.string.settings_theme_title)
        SettingsNativeDetailPage.ServerNotifications -> stringResource(Res.string.settings_notifications_title)
        SettingsNativeDetailPage.Server -> stringResource(Res.string.settings_server_profile_title)
        SettingsNativeDetailPage.About -> stringResource(Res.string.settings_about_title)
        SettingsNativeDetailPage.Developer -> stringResource(Res.string.settings_developer_title)
        SettingsNativeDetailPage.OpenSourceLicenses -> stringResource(Res.string.settings_open_source_licenses_title)
        SettingsNativeDetailPage.ApiEnvironment -> stringResource(Res.string.settings_developer_api_environment)
        SettingsNativeDetailPage.Diagnostics -> stringResource(Res.string.settings_diagnostics_title)
        SettingsNativeDetailPage.LocalFeatureOverrides -> "Local Feature Overrides"
        SettingsNativeDetailPage.LocalFeatureOverride ->
            route.itemId
                .orEmpty()
                .replace(Regex("_v[0-9]+$"), "")
                .split('_')
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .replaceFirstChar { it.uppercase() }
                .ifBlank { "Local Feature Override" }
    }

private fun settingsNativeDetailPageIcon(page: SettingsNativeDetailPage): RaftLucideIconName =
    when (page) {
        SettingsNativeDetailPage.LanguageRegion -> RaftLucideIconName.Languages
        SettingsNativeDetailPage.Appearance -> RaftLucideIconName.Type
        SettingsNativeDetailPage.Notifications -> RaftLucideIconName.Bell
        SettingsNativeDetailPage.VoiceDictation -> RaftLucideIconName.Mic
        SettingsNativeDetailPage.Theme -> RaftLucideIconName.Palette
        SettingsNativeDetailPage.ServerNotifications -> RaftLucideIconName.BellDot
        SettingsNativeDetailPage.Server -> RaftLucideIconName.Building2
        SettingsNativeDetailPage.About -> RaftLucideIconName.BadgeInfo
        SettingsNativeDetailPage.OpenSourceLicenses -> RaftLucideIconName.FileText
        SettingsNativeDetailPage.Developer -> RaftLucideIconName.Terminal
        SettingsNativeDetailPage.ApiEnvironment,
        SettingsNativeDetailPage.LocalFeatureOverrides,
        SettingsNativeDetailPage.LocalFeatureOverride -> RaftLucideIconName.SlidersHorizontal
        SettingsNativeDetailPage.Diagnostics -> RaftLucideIconName.Clipboard
    }
