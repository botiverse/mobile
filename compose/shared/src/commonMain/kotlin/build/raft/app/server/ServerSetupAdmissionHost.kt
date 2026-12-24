package build.raft.app

import build.raft.designsystem.theme.RaftTheme
import build.raft.app.resources.*
import build.raft.app.settings.SettingsWebViewAccessTokenRefresher
import build.raft.app.settings.SettingsWebViewAccessTokenSyncEffect
import build.raft.app.settings.SettingsWebViewContent
import build.raft.app.settings.SettingsWebViewErrorContent
import build.raft.app.settings.SettingsWebViewHostAuthBinding
import build.raft.app.settings.SettingsWebViewLoadingCover
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.settings.matches
import build.raft.app.settings.rememberRaftPagerAppeared
import build.raft.app.settings.rememberSettingsWebViewAuthSnapshot
import build.raft.app.settings.rememberSettingsWebViewHostAuthBinding
import build.raft.app.settings.settingsWebViewAuthStorageJavaScript
import build.raft.app.settings.settingsWebViewGuardedAuthJavaScript
import build.raft.app.thread.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import build.raft.app.base.BridgeModule
import build.raft.app.data.NetworkRaftServerSetupProjectionApi
import build.raft.app.data.RaftAuthSessionEventSource
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.SharedAuthDataSource
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftServerSetupProjectionRepository
import build.raft.app.data.StoredAuthSession
import build.raft.app.matches
import build.raft.app.model.ServerId
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.webcontainer.WebContainerAndroidInsetMode
import build.raft.webcontainer.WebContainerSafeAreaPolicy
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.launch

internal data class ServerSetupAdmissionHost(
    val state: ServerSetupAdmissionState?,
    val retry: () -> Unit,
    val content: @Composable () -> Unit,
    /** This server already passed the check earlier in this process (see [ServerSetupAdmissionMemory]). */
    val previouslyAllowed: Boolean = false,
    /** [serverSetupGateEnabled]: off means no setup check at all and Home as before. */
    val gateEnabled: Boolean = true,
    /**
     * Home has already been rendered for this server (gate was off on mount, cached Home rendered,
     * or a prior failed check let Home through), so a background check keeps Home while running;
     * only a positive blocksChat then takes the screen.
     */
    val homeShownBeforeGate: Boolean = false,
    /** Called when AppShell renders Home for this server (e.g. via cached restore). */
    val noteHomeShown: () -> Unit = {},
) {
    val allowsHome: Boolean
        get() = serverSetupHostAllowsHome(gateEnabled, state, previouslyAllowed, homeShownBeforeGate)
}

internal fun serverSetupHostAllowsHome(
    gateEnabled: Boolean,
    state: ServerSetupAdmissionState?,
    previouslyAllowed: Boolean,
    homeShownBeforeGate: Boolean,
): Boolean =
    !gateEnabled ||
        serverSetupAllowsHome(state) ||
        serverSetupStillAllowsHome(previouslyAllowed || homeShownBeforeGate, state)

/**
 * The server setup check runs for every server the app has one for (the former app switch
 * `mobile_server_setup_v1` was on everywhere and is retired): only the server's setup projection
 * decides whether setup shows.
 */
internal fun serverSetupGateEnabled(serverId: String): Boolean = serverId.isNotBlank()

/**
 * Whether a newly selected server should keep Home/AppShell mounted while its setup-projection
 * check runs in the background (`#proj-mobile:#753`). True when the gate is off, or when the user
 * is switching from a server where Home is already on screen (not from a Blocked setup screen):
 * switching to an unvisited server then avoids unmounting the AppShell to a blank loading cover
 * while still switching to Setup if `setup-projection` positively returns `blocksChat = true`.
 */
internal fun serverSetupInitialHomeAlreadyShown(
    gateEnabled: Boolean,
    hostCurrentlyShowingHome: Boolean,
): Boolean = !gateEnabled || hostCurrentlyShowingHome

/**
 * A server admitted earlier in this process keeps Home: its check is not run again (see
 * [runServerSetupCheck]), and a server switch no longer blanks to the loading cover.
 */
internal fun serverSetupStillAllowsHome(
    previouslyAllowed: Boolean,
    state: ServerSetupAdmissionState?,
): Boolean =
    previouslyAllowed && !serverSetupBlocksHome(state)

/**
 * Process-wide record of the servers whose setup projection said Admitted (`blocksChat` false),
 * per environment and account. Setup cannot become blocking again once complete, so an admitted
 * server is never re-checked in this process. A Blocked result forgets the server; a failed check
 * records nothing, so the next mount or foreground tries again. Main thread only.
 */
internal object ServerSetupAdmissionMemory {
    private val allowed = mutableSetOf<String>()

    fun key(environmentId: String, accountId: String, serverId: String): String =
        "$environmentId|$accountId|$serverId"

    fun contains(key: String): Boolean = key in allowed

    fun record(key: String, state: ServerSetupAdmissionState?) {
        when (state) {
            is ServerSetupAdmissionState.Admitted -> allowed += key
            is ServerSetupAdmissionState.Blocked -> allowed -= key
            else -> Unit
        }
    }

    internal fun clearForTest() = allowed.clear()
}

/**
 * The server decides who sees setup (`GET servers/:id/setup-projection` -> `blocksChat`), as on
 * Web; the app adds no flag of its own. Only a positive `blocksChat` shows setup: a failed check
 * (error, empty/bad body, timeout, offline) lets Home through unless setup was already showing.
 */
internal fun serverSetupAllowsHome(state: ServerSetupAdmissionState?): Boolean =
    state is ServerSetupAdmissionState.Admitted ||
        (state is ServerSetupAdmissionState.Failed && !state.duringSetup)

/** Setup (or its Retry screen, once setup was showing) takes the screen over Home. */
internal fun serverSetupBlocksHome(state: ServerSetupAdmissionState?): Boolean =
    state is ServerSetupAdmissionState.Blocked ||
        (state is ServerSetupAdmissionState.Failed && state.duringSetup)

/** The setup check has an answer for this server (Admitted, Blocked or Failed). */
internal fun serverSetupAdmissionResolved(state: ServerSetupAdmissionState?): Boolean =
    state is ServerSetupAdmissionState.Admitted ||
        state is ServerSetupAdmissionState.Blocked ||
        state is ServerSetupAdmissionState.Failed

/**
 * The top padding of the setup WebView. Both Android and iOS reserve the window's top safe area
 * natively at the container layer (`WebContainerSafeAreaPolicy.FullScreen`) so scrolled onboarding
 * content or keyboard transitions can never slide underneath the status bar or Dynamic Island.
 */
internal fun serverSetupWebViewTopInset(
    statusBarTop: Dp,
    @Suppress("UNUSED_PARAMETER") hostPadsWebView: Boolean = true,
): Dp = statusBarTop.coerceAtLeast(0.dp)

/**
 * One setup check for [identity]. With the gate off, or for a server admitted earlier in this
 * process (also on return to foreground), no request is sent. When Home is already visible
 * ([homeAlreadyShown] and not [setupShowing]), the re-check runs silently without publishing
 * [ServerSetupAdmissionState.Loading] so AppShell is never unmounted to a blank loading cover;
 * only a positive [ServerSetupAdmissionState.Blocked] takes the screen.
 */
internal suspend fun runServerSetupCheck(
    controller: ServerSetupAdmissionController,
    identity: ServerSetupAdmissionIdentity,
    memoryKey: String,
    setupShowing: Boolean,
    gateEnabled: Boolean = true,
    homeAlreadyShown: Boolean = false,
    publish: (ServerSetupAdmissionState) -> Unit,
) {
    if (!gateEnabled || ServerSetupAdmissionMemory.contains(memoryKey)) return
    val loading = controller.begin(identity)
    if (!homeAlreadyShown || setupShowing) {
        publish(loading)
    }
    val loaded = controller.load(identity) ?: return
    val result =
        if (loaded is ServerSetupAdmissionState.Failed && setupShowing) loaded.copy(duringSetup = true) else loaded
    ServerSetupAdmissionMemory.record(memoryKey, result)
    publish(result)
}

@Composable
internal fun rememberServerSetupAdmissionHost(
    session: StoredAuthSession,
    serverId: String,
    environmentId: String,
    webBaseUrl: String,
    networkClient: RaftNetworkClient,
    shellAuthStore: RaftAuthSessionStore,
    authEvents: RaftAuthSessionEventSource,
    authDataSource: SharedAuthDataSource,
    bridge: BridgeModule,
    openExternalUrl: (String) -> Unit,
    refreshSignal: Int,
    gateEnabled: Boolean,
): ServerSetupAdmissionHost {
    val scope = rememberCoroutineScope()
    val controller = rememberRaftWebViewController()
    val authSnapshot = rememberSettingsWebViewAuthSnapshot(shellAuthStore, authEvents)
    // #300: refreshed ahead of its expiry while the setup page is shown.
    val accessTokenRefresher =
        remember(shellAuthStore, authDataSource) { SettingsWebViewAccessTokenRefresher(shellAuthStore, authDataSource) }
    val accessTokenRefreshVisible =
        rememberRaftPagerAppeared(build.raft.app.compat.pager.LocalActivity.current.getPager())
    val accountId = session.user.id.trim()
    val serverSlug = session.servers.firstOrNull { it.id == serverId }?.slug
        ?: session.selectedServerSlug?.takeIf { session.currentServerId == serverId }
        ?: ""
    val generation = remember(environmentId, accountId, serverId) {
        "native:${nextServerSetupGeneration.incrementAndGet()}"
    }
    val identity = remember(environmentId, accountId, serverId, generation) {
        ServerSetupAdmissionIdentity(environmentId, accountId, serverId, generation)
    }
    val repository = remember(networkClient) {
        RaftServerSetupProjectionRepository(NetworkRaftServerSetupProjectionApi(networkClient))
    }
    val controllerState = remember(repository) { ServerSetupAdmissionController(repository) }
    var refreshEpoch by remember(identity) { mutableStateOf(0) }
    var state by remember(identity) { mutableStateOf<ServerSetupAdmissionState?>(null) }
    val memoryKey = ServerSetupAdmissionMemory.key(environmentId, accountId, serverId)
    // Track across server switches for the same account whether AppShell/Home is currently shown
    // (not blocked by a setup screen). Switching to an unvisited server then keeps AppShell
    // mounted while setup-projection runs in the background instead of flashing a blank cover
    // (#proj-mobile:#753).
    var hostCurrentlyShowingHome by remember(environmentId, accountId) { mutableStateOf(false) }
    var setupShown by remember(identity) { mutableStateOf(false) }
    var homeAlreadyShown by remember(identity) {
        mutableStateOf(
            serverSetupInitialHomeAlreadyShown(
                gateEnabled = gateEnabled,
                hostCurrentlyShowingHome = hostCurrentlyShowingHome,
            )
        )
    }
    LaunchedEffect(repository, identity, refreshEpoch, refreshSignal, gateEnabled) {
        if (!gateEnabled) {
            state = null
            if (!setupShown) homeAlreadyShown = true
        }
        runServerSetupCheck(
            controller = controllerState,
            identity = identity,
            memoryKey = memoryKey,
            setupShowing = setupShown,
            gateEnabled = gateEnabled,
            homeAlreadyShown = homeAlreadyShown,
        ) { next ->
            when (next) {
                is ServerSetupAdmissionState.Blocked -> {
                    setupShown = true
                    homeAlreadyShown = false
                    hostCurrentlyShowingHome = false
                }
                is ServerSetupAdmissionState.Admitted -> homeAlreadyShown = true
                is ServerSetupAdmissionState.Failed -> if (!next.duringSetup) homeAlreadyShown = true
                is ServerSetupAdmissionState.Loading -> Unit
            }
            state = next
        }
    }

    val retry = { refreshEpoch += 1 }
    // Read on every composition, not remembered: after a Blocked result forgets the server, a
    // retry's Loading must not show Home again.
    val previouslyAllowed = ServerSetupAdmissionMemory.contains(memoryKey)
    val noteHomeShown =
        remember(identity) {
            {
                if (!setupShown && !serverSetupBlocksHome(state)) {
                    homeAlreadyShown = true
                    hostCurrentlyShowingHome = true
                }
            }
        }
    return ServerSetupAdmissionHost(
        state = state,
        previouslyAllowed = previouslyAllowed,
        gateEnabled = gateEnabled,
        homeShownBeforeGate = homeAlreadyShown,
        noteHomeShown = noteHomeShown,
        retry = retry,
        content = {
            // `/s/:slug/onboarding` renders on `bg-layer-sidebar`; use `layerSidebar` as the
            // pre-paint backdrop while WebContainer auto-samples live edge colors after paint.
            val setupBackdrop = RaftTheme.colors.layerSidebar
            when (state) {
                null -> SettingsWebViewLoadingCover(backgroundColor = setupBackdrop, claimStatusBarBackdrop = true)
                is ServerSetupAdmissionState.Loading ->
                    SettingsWebViewLoadingCover(backgroundColor = setupBackdrop, claimStatusBarBackdrop = true)
                is ServerSetupAdmissionState.Failed ->
                    if ((state as ServerSetupAdmissionState.Failed).duringSetup) {
                        SettingsWebViewErrorContent(
                            actionLabel = stringResource(Res.string.common_retry),
                            actionIcon = RaftLucideIconName.RefreshCw,
                            onAction = retry,
                            backgroundColor = setupBackdrop,
                            applyTopSafeArea = true,
                            applyBottomSafeArea = true,
                        )
                    }
                is ServerSetupAdmissionState.Admitted -> Unit
                is ServerSetupAdmissionState.Blocked -> {
                    RaftBackHandler(enabled = true, label = "server_setup_onboarding") { }
                    val binding = rememberSettingsWebViewHostAuthBinding(authSnapshot, controller)
                    val url = remember(webBaseUrl, serverSlug, generation) {
                        serverSetupOnboardingUrl(webBaseUrl, serverSlug, generation)
                    }
                    if (
                        binding == null ||
                        binding.accountId != accountId ||
                        binding.serverId != serverId ||
                        url == null
                    ) {
                        SettingsWebViewLoadingCover(backgroundColor = setupBackdrop, claimStatusBarBackdrop = true)
                    } else {
                        var documentReady by remember(identity) { mutableStateOf(false) }
                        var currentDocumentUrl by remember(identity) { mutableStateOf(url) }
                        val injectedJavaScript = remember(session, binding, identity, url) {
                            serverSetupInjectedJavaScript(session, binding, identity, webOrigin = url)
                        }
                        Box(Modifier.fillMaxSize()) {
                            SettingsWebViewContent(
                                url = url,
                                diagnosticsName = "server_setup",
                                allowNavigation = false,
                                allowedNavigationSchemes = setOf("http", "https"),
                                injectedJavaScript = injectedJavaScript,
                                controller = controller,
                                generationKey = generation,
                                backgroundColor = setupBackdrop,
                                persistBackgroundAfterPaint = true,
                                androidInsetMode = WebContainerAndroidInsetMode.HostHandled,
                                safeAreaPolicy = WebContainerSafeAreaPolicy.FullScreen,
                                onNavigationBlocked = { blockedUrl ->
                                    val event = decodeServerSetupHostBridgeNavigation(blockedUrl, bridge::urlDecode)
                                    bridge.log(
                                        "server_setup_navigation_blocked scheme=${blockedUrl.substringBefore(':')} " +
                                            "event=${when (event) {
                                                is ServerSetupHostEvent.StateMayHaveChanged -> "completion"
                                                is ServerSetupHostEvent.SwitchServer -> "server_switch"
                                                null -> "unknown"
                                            }}"
                                    )
                                    when (event) {
                                        is ServerSetupHostEvent.StateMayHaveChanged -> {
                                            val controlledDocument =
                                                serverSetupControlledDocumentMatchesOrigin(currentDocumentUrl, webBaseUrl)
                                            val wakeMatches = event.wake.matches(identity, serverSlug)
                                            val accepted = controlledDocument && wakeMatches && controllerState.acceptsWake(identity)
                                            bridge.log(
                                                "server_setup_completion_wake accepted=$accepted " +
                                                    "controlledDocument=$controlledDocument wakeMatches=$wakeMatches"
                                            )
                                            if (accepted) refreshEpoch += 1
                                        }
                                        is ServerSetupHostEvent.SwitchServer -> {
                                            val targetId = serverSetupSwitchTargetId(
                                                session = session,
                                                identity = identity,
                                                intent = event.intent,
                                                activeOwner = controllerState.acceptsWake(identity),
                                                controlledDocument = serverSetupControlledDocumentMatchesOrigin(
                                                    currentDocumentUrl,
                                                    webBaseUrl,
                                                ),
                                            )
                                            if (targetId != null && controllerState.claimSwitch(identity)) {
                                                state = ServerSetupAdmissionState.Loading(identity)
                                                scope.launch {
                                                    when (
                                                        authDataSource.selectServer(
                                                            serverId = targetId,
                                                            expectedSelectedServerId = serverId,
                                                        )
                                                    ) {
                                                        is SharedAuthResult.Success<*> -> Unit
                                                        else -> state = controllerState.begin(identity).let {
                                                            ServerSetupAdmissionState.Failed(
                                                                identity,
                                                                build.raft.app.data.ScreenError(
                                                                    code = "server_setup_switch_failed",
                                                                    retryable = true,
                                                                ),
                                                                duringSetup = true,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        null -> if (!blockedUrl.startsWith("$SERVER_SETUP_BRIDGE_SCHEME:")) {
                                            openExternalUrl(blockedUrl)
                                        }
                                    }
                                },
                                onUrlChange = { currentDocumentUrl = it },
                                onDocumentReadyChange = { documentReady = it },
                            )
                            SettingsWebViewAccessTokenSyncEffect(
                                snapshot = authSnapshot,
                                documentReady = documentReady,
                                controller = controller,
                                binding = binding,
                                surface = SettingsWebViewSurface.Onboarding,
                                logger = bridge::log,
                                refresher = accessTokenRefresher,
                                visible = accessTokenRefreshVisible,
                                webOrigin = url,
                            )
                        }
                    }
                }
            }
        },
    )
}

internal fun serverSetupInjectedJavaScript(
    session: StoredAuthSession,
    binding: SettingsWebViewHostAuthBinding,
    identity: ServerSetupAdmissionIdentity,
    webOrigin: String,
): String =
    settingsWebViewGuardedAuthJavaScript(
        webOrigin = webOrigin,
        body = "${settingsWebViewAuthStorageJavaScript(session, binding)};\n${serverSetupHostBridgeJavaScript(identity)}",
    )

private val nextServerSetupGeneration = atomic(0L)
