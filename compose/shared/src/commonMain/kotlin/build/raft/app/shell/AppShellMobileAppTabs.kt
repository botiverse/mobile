package build.raft.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.app.RaftAppEntryRegistry
import build.raft.app.RaftAppEntryRequest
import build.raft.app.RaftBackHandler
import build.raft.app.RaftBrowserSignInResolvingOverlay
import build.raft.app.RaftBrowserSignInSheetHost
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftExternalAppLaunchDecision
import build.raft.app.RaftExternalAppLaunchDialogHost
import build.raft.app.RaftFloatingOverlayClickTriggeredDismissDelayMillis
import build.raft.app.RaftFloatingOverlayHost
import build.raft.app.RaftInstalledAppOriginMatch
import build.raft.app.RaftInstalledAppSyncLookup
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftMobileWebPanelLaunchResolution
import build.raft.app.RaftMobileWebPanelLoadingPlaceholder
import build.raft.app.RaftWebJsDialogHost
import build.raft.app.RaftWebJsDialogState
import build.raft.app.RaftWebView
import build.raft.app.RaftWebViewController
import build.raft.app.RaftWebViewLoadPhase
import build.raft.app.RaftWebViewLoadState
import build.raft.app.RaftWebViewLoadWatchdog
import build.raft.app.RaftWebViewNavigationState
import build.raft.app.base.BridgeModule
import build.raft.app.RaftInAppBrowserObservedNavAction
import build.raft.app.classifyRaftExternalAppLaunch
import build.raft.app.classifyRaftInAppBrowserObservedNavigation
import build.raft.app.cmp.RaftCmpRouter
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.raftPlatformName
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.MobilePlacesPatchField
import build.raft.app.data.RaftRailAppPlacePrefix
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.raftRailAppPlaceClientId
import build.raft.app.raftAppEntryContext
import build.raft.app.raftAppEntryOriginOf
import build.raft.app.raftAppShouldRouteCrossOriginOutbound
import build.raft.app.raftBrowserRaftHosts
import build.raft.app.raftBrowserSignInDeclinedMessage
import build.raft.app.raftFloatingContentClickTarget
import build.raft.app.raftInAppBrowserIsRaftHost
import build.raft.app.raftInAppBrowserShouldBlockUrl
import build.raft.app.raftInAppBrowserShouldRouteNavigation
import build.raft.app.raftInAppBrowserUsesEphemeralStore
import build.raft.app.raftOwnWebUrlForLog
import build.raft.app.raftPlatformFollowsAppStoreBillingRules
import build.raft.app.raftPlatformSupportsIsolatedWebViewProfile
import build.raft.app.raftWebViewLogHost
import build.raft.app.rememberInAppBrowserSignInHost
import build.raft.app.resolveRaftBrowserSignInExternalBrowserUrlForEnvironment
import build.raft.app.resolveRaftMobileWebPanelReloadTargetUrl
import build.raft.app.resolveRaftMobileWebPanelStorage
import build.raft.app.resources.*
import build.raft.app.settings.RaftWebPageLoadingBar
import build.raft.app.settings.SettingsBillingOpenTarget
import build.raft.app.settings.currentServerSummary
import build.raft.app.settings.openRaftOwnWebPage
import build.raft.app.settings.openSettingsBillingPage
import build.raft.app.settings.openSettingsMarketplacePage
import build.raft.app.settings.raftUrlIsOwnBillingPath
import build.raft.app.settings.raftWebPageLoadState
import build.raft.app.settings.rememberRaftPagerAppeared
import build.raft.app.settings.rememberSettingsWebViewAuthSnapshot
import build.raft.app.settings.settingsBillingOpenTarget
import build.raft.app.settings.settingsWebViewAuthEventSource
import build.raft.app.shouldShowRaftMobileWebPanelLoadingPlaceholder
import build.raft.app.thread.RaftConnectedAppLogo
import build.raft.designsystem.components.LocalRaftStatusBarBackdrop
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftMenuSurface
import build.raft.designsystem.components.RaftStatusBarBackdropClaim
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.gesture.RaftBlockBackSwipe
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.webcontainer.WebContainerSafeAreaColorMode
import build.raft.webcontainer.WebContainerSafeAreaPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/*
 * Phase 2 of `#proj-mobile:#455` (`tab_bar_places_v0 && tab_bar_apps_v1`): top-level third-party
 * Raft App tabs rendered directly inside `RaftAppShellSurface` (phone bottom bar and native tablet
 * rail), per Kirby's v10 spec (§5, §6, §7) and `botiverse/slock#17449`.
 *
 * Key invariants:
 * - Strictly gated behind `tab_bar_places_v0 && tab_bar_apps_v1` (never enabled on Desktop Compose
 *   or for guests). When OFF, zero slots are created and built-in shell behavior is untouched.
 * - Top-level App tab renders NO Back button and NO Raft 56px top app header: the WebView starts
 *   below the top status bar safe area (`layer-canvas` on frame 1, adopting the page's
 *   `theme-color` via `WebContainerSafeAreaColorMode.AutoFromPage`), while the bottom tab bar /
 *   tablet rail stays visible with the App tab selected.
 * - Up to [AppShellMobileAppTabKeepAliveCap] (3) most recently visited App tabs stay alive across
 *   tab switches; opening a 4th evicts the oldest visited slot and disposes its WebView and
 *   `RaftAppEntryRegistry` token. Server switch, logout, or flag OFF clears and disposes all slots.
 * - Re-tapping an already-selected App tab (and Android long-press on an App tab) opens the App
 *   action menu (`Reload`, `Copy link`, conditional `Back to <App> home page` when off-origin,
 *   `App details`, `Remove from navigation bar`, `Edit navigation bar`) — NEVER `Open in browser`.
 * - Removing an active App tab via uninstall or permission loss (`rail_places:apps_changed` /
 *   `placeableApps` refresh) immediately drops it from the bar, disposes the dead WebView, clears
 *   tab selection, and shows `"{App} isn't on {server} anymore"` + `"Go to Apps"` without yanking
 *   the user away.
 */

/** Maximum number of recently visited top-level App tabs kept alive across tab switches (Kirby v10 §5). */
internal const val AppShellMobileAppTabKeepAliveCap: Int = 3

private const val AppShellMobileAppTabOwnerPrefix: String = "shell-mobile-app-tab:"

/** The App tab WebView's diagnostics surface and load-watchdog page name (`RaftWebViewLoad page=mobile_app_tab`). */
internal const val AppShellMobileAppTabDiagnosticsSurface: String = "mobile_app_tab"

/**
 * Visible milliseconds an App tab's page gets, from the start of its load, to show content before
 * a page that is still blank gets the error view with Retry, whether or not the platform reported
 * the load finished (a render-blocking stylesheet whose request never returns keeps Chromium blank
 * and "loading" with no error and no script run). Generous so an app that renders late (slow API,
 * big bundle) is never flagged: the content probe asks every 500 ms from the start of the load, any
 * answer with content makes the page ready, and content arriving after the error clears it.
 */
internal const val AppShellMobileAppTabBlankTimeoutMs: Long = 20_000L

/**
 * Whether the App tab replaces its page with the load error view and Retry: its time ran out and
 * the last content probe found the document blank, finished loading or not. A page that shows
 * anything is never covered, even if a request still holds its load open.
 */
internal fun appShellMobileAppTabShowsBlankError(state: RaftWebViewLoadState): Boolean =
    state.phase == RaftWebViewLoadPhase.Stalled && state.probedBlank

/**
 * Whether the App tab covers its page with the loading spinner ([RaftMobileWebPanelLoadingPlaceholder],
 * the in-app browser's): from the start of the first load until the page shows content (the content
 * probe, not the platform's commit or progress, which a page held blank by a render-blocking request
 * passes without drawing anything), then never again for this tab. A load error, sign-in overlay or
 * the blank error view ([appShellMobileAppTabShowsBlankError], after the time runs out) replaces it.
 */
internal fun appShellMobileAppTabShowsLoadingPlaceholder(
    loadState: RaftWebViewLoadState,
    hasShownContent: Boolean,
    hasLoadError: Boolean,
    isSignInResolving: Boolean,
    hasDeclinedSignIn: Boolean,
): Boolean =
    !hasShownContent &&
        loadState.phase == RaftWebViewLoadPhase.Loading &&
        !hasLoadError &&
        !isSignInResolving &&
        !hasDeclinedSignIn

/** [raw] (a platform load failure reason) as one log token: never spaces, a URL's query or more than 64 chars. */
private fun raftMobileAppTabLogToken(raw: String): String =
    raw.trim().substringBefore('?').replace(Regex("[^A-Za-z0-9_.:-]"), "_").take(64).ifEmpty { "-" }

/** Stable test tags for top-level mobile App tab surfaces, empty states, and re-tap action menu. */
internal object RaftMobileAppTabTags {
    const val HOST = "mobile_app_tab_host"
    const val UNAVAILABLE_EMPTY_STATE = "mobile_app_tab_unavailable_empty_state"
    const val UNAVAILABLE_GO_TO_APPS = "mobile_app_tab_unavailable_go_to_apps"
    const val ACTION_MENU = "mobile_app_tab_action_menu"
    const val ACTION_MENU_HEADER = "mobile_app_tab_action_menu_header"
    const val ACTION_RELOAD = "mobile_app_tab_action_reload"
    const val ACTION_COPY_LINK = "mobile_app_tab_action_copy_link"
    const val ACTION_BACK_TO_HOME = "mobile_app_tab_action_back_to_home"
    const val ACTION_APP_DETAILS = "mobile_app_tab_action_app_details"
    const val ACTION_REMOVE = "mobile_app_tab_action_remove"
    const val ACTION_EDIT_NAV_BAR = "mobile_app_tab_action_edit_nav_bar"
    const val LOAD_ERROR = "mobile_app_tab_load_error"
    const val LOAD_ERROR_RETRY = "mobile_app_tab_load_error_retry"

    fun slot(clientId: String): String = "mobile_app_tab_slot_${clientId.lowercase()}"
}

/** One kept-alive top-level App tab slot inside [RaftAppShellSurface]. */
internal data class AppShellMobileAppTabSlot(
    val serverId: String,
    val clientId: String,
    val placeKey: String,
    val app: RaftRailPlaceApp,
    val entryToken: String,
    val entryOwnerId: String,
    val sessionGeneration: Long,
    val lastVisitedSeq: Long,
    val currentUrl: String = app.homepageUrl,
    val canGoBack: Boolean = false,
) {
    /** Stable Compose `key(...)` tying the live native WebView to this server + App generation. */
    val compositionKey: String
        get() = "mobile-app-tab:$serverId:$clientId:$sessionGeneration"
}

/** Immutable state snapshot of top-level mobile App tabs inside the shell. */
internal data class AppShellMobileAppTabsState(
    /** Canonical `app:<clientId>` currently shown as a top-level tab, or null. */
    val activePlaceKey: String? = null,
    /** Up to [AppShellMobileAppTabKeepAliveCap] kept-alive App tabs (insertion order stable for Compose). */
    val keptTabs: List<AppShellMobileAppTabSlot> = emptyList(),
    /** Non-null when the active App tab was uninstalled or lost permission (no tab selected). */
    val unavailableApp: RaftUnavailableRailApp? = null,
    /** Canonical `app:<clientId>` whose re-tap / Android long-press action menu is open, or null. */
    val actionMenuPlaceKey: String? = null,
) {
    /** True when the App tab surface (live WebView or unavailable empty state) owns the shell body. */
    val isOverlayVisible: Boolean
        get() = activePlaceKey != null || unavailableApp != null

    val activeSlot: AppShellMobileAppTabSlot?
        get() = activePlaceKey?.let { key -> keptTabs.firstOrNull { it.placeKey == key } }

    fun slotFor(placeKey: String): AppShellMobileAppTabSlot? =
        keptTabs.firstOrNull { it.placeKey == placeKey }
}

/** Live imperative actions registered by a mounted [AppShellMobileAppTabWebView]. */
internal data class AppShellMobileAppTabWebActions(
    val reload: () -> Unit,
    val loadHomepage: () -> Unit,
    val goBack: () -> Boolean,
)

/** Actions offered in the top-level App tab re-tap / Android long-press menu (NEVER Open in browser). */
internal enum class AppShellMobileAppTabMenuAction {
    Reload,
    CopyLink,
    BackToAppHome,
    AppDetails,
    RemoveFromNavigationBar,
    EditNavigationBar,
}

/**
 * Whether the conditional `"Back to <App> home page"` action should appear in the App tab action
 * menu: only when the WebView's current URL is on a DIFFERENT origin from the App's registered
 * `homepageUrl` (Kirby v10 §7 / `navigation.md` Going back).
 */
internal fun appShellMobileAppTabShowBackToHome(
    currentUrl: String?,
    appHomepageUrl: String?,
): Boolean {
    val cleanCurrent = currentUrl?.trim().orEmpty()
    if (cleanCurrent.isEmpty() || cleanCurrent.equals("about:blank", ignoreCase = true)) return false
    val homeOrigin = appHomepageUrl?.trim()?.takeIf { it.isNotEmpty() }?.let(::raftAppEntryOriginOf) ?: return false
    val currentOrigin = raftAppEntryOriginOf(cleanCurrent) ?: return false
    return currentOrigin != homeOrigin
}

/**
 * Resolves the exact ordered action menu entries for a top-level mobile App tab (Kirby v10 §7):
 * 1. Reload
 * 2. Copy link
 * 3. Back to `<App>` home page (conditional: only when off `app.homepageUrl` origin)
 * 4. App details
 * 5. Remove from navigation bar (shown on phone bar; disabled when `tabBarPlaceCount <= 1`)
 * 6. Edit navigation bar (shown when [canEditNavigationBar] is true, i.e. phone bottom bar)
 *
 * Strictly NEVER includes `Open in browser`.
 */
internal fun appShellMobileAppTabMenuActions(
    showBackToHome: Boolean,
    showRemoveFromNavigationBar: Boolean = true,
    canEditNavigationBar: Boolean = true,
): List<AppShellMobileAppTabMenuAction> =
    buildList {
        add(AppShellMobileAppTabMenuAction.Reload)
        add(AppShellMobileAppTabMenuAction.CopyLink)
        if (showBackToHome) {
            add(AppShellMobileAppTabMenuAction.BackToAppHome)
        }
        add(AppShellMobileAppTabMenuAction.AppDetails)
        if (showRemoveFromNavigationBar) {
            add(AppShellMobileAppTabMenuAction.RemoveFromNavigationBar)
        }
        if (canEditNavigationBar) {
            add(AppShellMobileAppTabMenuAction.EditNavigationBar)
        }
    }

/**
 * Resolves the container-owned safe-area policy for a top-level mobile App tab WebView:
 * - Phone bottom bar (`topSafeAreaConsumed == false`): reserves the top status bar safe area
 *   (`applyTop = true`) painted `layer-canvas` on frame 1 ([fallbackBackdropArgb]) and adopting
 *   the page's `theme-color` via [WebContainerSafeAreaColorMode.AutoFromPage].
 * - Docked Android Compose bottom bar (`showBottomTabs && !bottomTabBarOverlaysContent`): the shell
 *   host already reserves the docked bar below content while the keyboard is closed, so
 *   `applyBottom = false` and `extraBottomDp = 0f` while `applyIme = true` lifts above IME.
 * - Floating iOS native `UITabBarController` (`showBottomTabs && bottomTabBarOverlaysContent`):
 *   reserves `bottomSafeArea + webViewBottomInset` and lifts cleanly above IME.
 * - Wide tablet rail (`!showBottomTabs`): reserves `applyTop = !topSafeAreaConsumed`, `applyBottom = true`,
 *   `applyHorizontal = true`, `applyIme = true`.
 */
internal fun appShellMobileAppTabSafeAreaPolicy(
    topSafeAreaConsumed: Boolean,
    showBottomTabs: Boolean,
    bottomTabBarOverlaysContent: Boolean,
    webViewBottomInset: Dp,
    fallbackBackdropArgb: Int,
): WebContainerSafeAreaPolicy {
    val extraBottom =
        if (showBottomTabs && bottomTabBarOverlaysContent) {
            webViewBottomInset.value.takeIf { it.isFinite() && it > 0f } ?: 0f
        } else {
            0f
        }
    val dockedPhoneTab = showBottomTabs && !bottomTabBarOverlaysContent
    return WebContainerSafeAreaPolicy(
        applyTop = !topSafeAreaConsumed,
        applyBottom = !dockedPhoneTab,
        applyHorizontal = true,
        applyIme = true,
        extraBottomDp = extraBottom,
        colorMode = WebContainerSafeAreaColorMode.AutoFromPage,
        fallbackBackdropArgb = fallbackBackdropArgb,
    )
}

/**
 * Pure remove + Undo plan when the user picks `"Remove from navigation bar"` from a top-level
 * App tab's action menu on the phone bottom bar.
 */
internal data class AppShellMobileAppTabRemovePlan(
    val placeKey: String,
    val nextOrderedVisibleIds: List<String>,
    val nextTabBarCount: Int,
    val nextPrimaryTabKey: String,
    val undoFullKeys: List<String>,
    val undoServerBarCount: Int?,
    val undoLocalTabCount: Int,
)

/**
 * Computes the atomic remove + Undo plan for moving [placeKey] off the phone bottom bar into
 * `More[0]` and decreasing `mobileBarCount` by 1. Returns null when [placeKey] is not on the tab
 * bar or is the last remaining place tab (`tabBarCount <= 1`).
 */
internal fun planRemoveMobileAppFromTabBar(
    placeKey: String,
    mobilePlaces: List<RaftRailPlace>?,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
    appsEnabled: Boolean,
    currentTabBarCount: Int,
    currentServerBarCount: Int?,
    maxTabBarCount: Int = AppShellPhoneMaxPlaceTabs,
): AppShellMobileAppTabRemovePlan? {
    val canonicalKey = raftRailAppPlaceClientId(placeKey)?.let { "$RaftRailAppPlacePrefix$it" } ?: return null
    val editState =
        MobilePlacesEditState.fromMobilePlaces(
            mobilePlaces = mobilePlaces,
            artifactsEnabled = artifactsEnabled,
            isGuest = isGuest,
            maxTabBarCount = maxTabBarCount,
            tabBarCount = currentTabBarCount,
            appsEnabled = appsEnabled,
        )
    if (!editState.canRemoveFromTabBar || canonicalKey !in editState.tabBarIds) return null
    val next = editState.removeFromTabBar(canonicalKey)
    if (next == editState) return null
    val nextPhoneKeys = next.tabBarIds.mapNotNull(::raftShellTabKeyForMobilePlace) + AppShellServerTabKey
    val nextPrimary = appShellPhonePrimaryTabKey(nextPhoneKeys)
    val undoFullKeys =
        mobilePlaces
            ?.map { it.key }
            ?.takeIf { it.isNotEmpty() }
            ?: editState.orderedVisibleIds
    return AppShellMobileAppTabRemovePlan(
        placeKey = canonicalKey,
        nextOrderedVisibleIds = next.orderedVisibleIds,
        nextTabBarCount = next.tabBarIds.size,
        nextPrimaryTabKey = nextPrimary,
        undoFullKeys = undoFullKeys,
        undoServerBarCount = currentServerBarCount,
        undoLocalTabCount = editState.tabBarIds.size,
    )
}

/**
 * Pure horizontal alignment bias (`-1f..1f`) anchoring the phone App tab action menu directly above
 * the App tab's horizontal slot on the bottom bar (works identically on Android Compose and iOS
 * native `UITabBarController`).
 */
internal fun appShellMobileAppTabMenuHorizontalBias(
    placeKey: String,
    phoneTabKeys: List<String>,
): Float {
    if (phoneTabKeys.size <= 1) return 0f
    val index = phoneTabKeys.indexOf(placeKey)
    if (index < 0) return 0f
    val centerFraction = (index + 0.5f) / phoneTabKeys.size.toFloat()
    return ((centerFraction * 2f) - 1f).coerceIn(-1f, 1f)
}

/**
 * Instance-owned controller managing top-level mobile App tab activation, 3-slot LRU keep-alive,
 * server/flag/uninstall reconciliation, WebView imperative handles, and action menu state.
 *
 * Kept purely in Kotlin (with Compose `mutableStateOf` strictly on the remembered instance, never
 * top-level or `object`) so every transition is unit-testable without Android/Compose.
 */
@Stable
internal class AppShellMobileAppTabController(
    private val keepAliveCap: Int = AppShellMobileAppTabKeepAliveCap,
    private val registerEntryToken: (url: String, request: RaftAppEntryRequest) -> String = { url, request ->
        RaftAppEntryRegistry.process.register(url, request)
    },
    private val releaseEntryToken: (token: String, owner: String) -> Unit = { token, owner ->
        RaftAppEntryRegistry.process.release(token, owner)
    },
) {
    init {
        require(keepAliveCap >= 1) { "keepAliveCap must be >= 1" }
    }

    var state by mutableStateOf(AppShellMobileAppTabsState())
        private set

    private var activeServerScope: String? = null
    private var visitSeq: Long = 0L
    private var generationSeq: Long = 0L
    private val webActionsByPlaceKey = HashMap<String, AppShellMobileAppTabWebActions>()

    /** Opens or activates [app] on [serverId], reusing a kept-alive slot or evicting oldest past [keepAliveCap]. */
    fun openOrActivate(
        serverId: String,
        app: RaftRailPlaceApp,
        resolveIconUrl: (String?) -> String? = { it },
    ): AppShellMobileAppTabSlot {
        val normalizedServerId = serverId.trim()
        val clientId = app.clientId.trim().lowercase()
        val placeKey = "$RaftRailAppPlacePrefix$clientId"
        val normalizedApp = app.copy(clientId = clientId)
        if (activeServerScope != null && activeServerScope != normalizedServerId) {
            clearAll()
        }
        activeServerScope = normalizedServerId
        visitSeq += 1L
        val current = state
        val existing = current.keptTabs.firstOrNull { it.serverId == normalizedServerId && it.placeKey == placeKey }
        if (existing != null) {
            val updated = existing.copy(app = normalizedApp, lastVisitedSeq = visitSeq)
            val nextTabs = current.keptTabs.map { if (it.placeKey == placeKey && it.serverId == normalizedServerId) updated else it }
            state =
                current.copy(
                    activePlaceKey = placeKey,
                    keptTabs = nextTabs,
                    unavailableApp = null,
                    actionMenuPlaceKey = null,
                )
            return updated
        }
        generationSeq += 1L
        val ownerId = "$AppShellMobileAppTabOwnerPrefix$normalizedServerId:$clientId:$generationSeq"
        val scopeOrigin = raftAppEntryOriginOf(normalizedApp.homepageUrl)
        val entryToken =
            if (scopeOrigin != null) {
                registerEntryToken(
                    normalizedApp.homepageUrl,
                    RaftAppEntryRequest(
                        scopeOrigin = scopeOrigin,
                        appName = normalizedApp.name,
                        preferredServerId = normalizedServerId,
                        appLogoUrl = resolveIconUrl(normalizedApp.iconUrl),
                    ),
                )
            } else {
                ""
            }
        val created =
            AppShellMobileAppTabSlot(
                serverId = normalizedServerId,
                clientId = clientId,
                placeKey = placeKey,
                app = normalizedApp,
                entryToken = entryToken,
                entryOwnerId = ownerId,
                sessionGeneration = generationSeq,
                lastVisitedSeq = visitSeq,
            )
        val nextTabs = current.keptTabs.toMutableList()
        while (nextTabs.size >= keepAliveCap) {
            val eldest = nextTabs.minByOrNull { it.lastVisitedSeq } ?: break
            nextTabs.remove(eldest)
            releaseSlotResources(eldest)
        }
        nextTabs += created
        state =
            current.copy(
                activePlaceKey = placeKey,
                keptTabs = nextTabs,
                unavailableApp = null,
                actionMenuPlaceKey = null,
            )
        return created
    }

    /** Leaves the App tab surface to a built-in tab while keeping all up-to-3 App tabs alive. */
    fun deactivateToBuiltInTab() {
        val current = state
        if (current.activePlaceKey == null && current.unavailableApp == null && current.actionMenuPlaceKey == null) return
        state =
            current.copy(
                activePlaceKey = null,
                unavailableApp = null,
                actionMenuPlaceKey = null,
            )
    }

    /**
     * Reconciles kept-alive and active App tabs against flag state, active server, and live
     * usable Apps (`appPlacesByKey` from `SharedMobileRailPlacesStore`):
     * - Flag OFF or server switch / logout -> disposes every slot and clears all state.
     * - Active App missing from [availableAppsByKey] after snapshot loaded -> disposes dead slot,
     *   clears tab selection (`activePlaceKey = null`), and shows [RaftUnavailableRailApp] empty
     *   state WITHOUT jumping away to another tab.
     * - Parked background App missing from [availableAppsByKey] -> disposes dead slot silently.
     */
    fun reconcileServerAndAvailability(
        serverId: String?,
        serverName: String,
        appsEnabled: Boolean,
        availableAppsByKey: Map<String, RaftRailPlaceApp>,
        snapshotLoaded: Boolean,
    ) {
        val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        if (!appsEnabled || normalizedServerId == null) {
            if (state != AppShellMobileAppTabsState() || activeServerScope != null) {
                clearAll()
            }
            return
        }
        if (activeServerScope != null && activeServerScope != normalizedServerId) {
            clearAll()
            activeServerScope = normalizedServerId
            return
        }
        activeServerScope = normalizedServerId
        if (!snapshotLoaded) return

        val current = state
        val surviving = mutableListOf<AppShellMobileAppTabSlot>()
        var droppedActive: AppShellMobileAppTabSlot? = null
        var changed = false
        for (slot in current.keptTabs) {
            val liveApp = availableAppsByKey[slot.placeKey]
            if (liveApp == null) {
                changed = true
                releaseSlotResources(slot)
                if (slot.placeKey == current.activePlaceKey) {
                    droppedActive = slot
                }
            } else {
                val refreshed = if (slot.app != liveApp) slot.copy(app = liveApp).also { changed = true } else slot
                surviving += refreshed
            }
        }
        val nextActionMenuKey =
            current.actionMenuPlaceKey?.takeIf { key ->
                key in availableAppsByKey && droppedActive?.placeKey != key
            }
        if (nextActionMenuKey != current.actionMenuPlaceKey) changed = true

        if (droppedActive != null) {
            state =
                current.copy(
                    activePlaceKey = null,
                    keptTabs = surviving,
                    unavailableApp =
                        RaftUnavailableRailApp(
                            serverId = normalizedServerId,
                            clientId = droppedActive.clientId,
                            appName = droppedActive.app.name,
                            serverName = serverName,
                        ),
                    actionMenuPlaceKey = null,
                )
            return
        }
        if (changed) {
            state =
                current.copy(
                    keptTabs = surviving,
                    actionMenuPlaceKey = nextActionMenuKey,
                )
        }
    }

    /**
     * Marks [app] as unavailable right away (for example if a stale tab key was tapped after
     * permission revocation before the snapshot refreshed).
     */
    fun markUnavailable(
        serverId: String,
        clientId: String,
        appName: String,
        serverName: String,
    ) {
        val normalizedClientId = clientId.trim().lowercase()
        val placeKey = "$RaftRailAppPlacePrefix$normalizedClientId"
        val current = state
        val remaining =
            current.keptTabs.filterNot { slot ->
                if (slot.placeKey == placeKey) {
                    releaseSlotResources(slot)
                    true
                } else {
                    false
                }
            }
        state =
            current.copy(
                activePlaceKey = null,
                keptTabs = remaining,
                unavailableApp =
                    RaftUnavailableRailApp(
                        serverId = serverId,
                        clientId = normalizedClientId,
                        appName = appName,
                        serverName = serverName,
                    ),
                actionMenuPlaceKey = null,
            )
    }

    fun updateNavigation(placeKey: String, currentUrl: String, canGoBack: Boolean) {
        val cleanUrl = currentUrl.trim()
        val current = state
        val index = current.keptTabs.indexOfFirst { it.placeKey == placeKey }
        if (index < 0) return
        val existing = current.keptTabs[index]
        val nextUrl = if (cleanUrl.isNotEmpty()) cleanUrl else existing.currentUrl
        if (existing.currentUrl == nextUrl && existing.canGoBack == canGoBack) return
        val updated = current.keptTabs.toMutableList()
        updated[index] = existing.copy(currentUrl = nextUrl, canGoBack = canGoBack)
        state = current.copy(keptTabs = updated)
    }

    fun openActionMenu(placeKey: String) {
        val canonical = raftRailAppPlaceClientId(placeKey)?.let { "$RaftRailAppPlacePrefix$it" } ?: return
        state = state.copy(actionMenuPlaceKey = canonical)
    }

    fun toggleActionMenu(placeKey: String) {
        val canonical = raftRailAppPlaceClientId(placeKey)?.let { "$RaftRailAppPlacePrefix$it" } ?: return
        val next = if (state.actionMenuPlaceKey == canonical) null else canonical
        state = state.copy(actionMenuPlaceKey = next)
    }

    fun dismissActionMenu() {
        if (state.actionMenuPlaceKey == null) return
        state = state.copy(actionMenuPlaceKey = null)
    }

    fun registerWebActions(placeKey: String, actions: AppShellMobileAppTabWebActions) {
        webActionsByPlaceKey[placeKey] = actions
    }

    fun unregisterWebActions(placeKey: String, actions: AppShellMobileAppTabWebActions) {
        if (webActionsByPlaceKey[placeKey] === actions) {
            webActionsByPlaceKey.remove(placeKey)
        }
    }

    fun reload(placeKey: String): Boolean {
        val actions = webActionsByPlaceKey[placeKey] ?: return false
        actions.reload()
        return true
    }

    fun loadHomepage(placeKey: String): Boolean {
        val actions = webActionsByPlaceKey[placeKey] ?: return false
        actions.loadHomepage()
        return true
    }

    fun goBackActive(): Boolean {
        val activeKey = state.activePlaceKey ?: return false
        val slot = state.activeSlot ?: return false
        if (!slot.canGoBack) return false
        return webActionsByPlaceKey[activeKey]?.goBack() == true
    }

    /** Evicts background non-active App tabs while keeping the active foreground App tab alive. */
    fun evictBackgroundTabs() {
        val current = state
        val activeKey = current.activePlaceKey
        val surviving = mutableListOf<AppShellMobileAppTabSlot>()
        var changed = false
        for (slot in current.keptTabs) {
            if (slot.placeKey == activeKey) {
                surviving += slot
            } else {
                changed = true
                releaseSlotResources(slot)
            }
        }
        if (changed) {
            state = current.copy(keptTabs = surviving)
        }
    }

    /** Disposes every kept-alive App tab and resets all state (server switch, logout, flag OFF, dispose). */
    fun clearAll() {
        val current = state
        current.keptTabs.forEach(::releaseSlotResources)
        webActionsByPlaceKey.clear()
        activeServerScope = null
        state = AppShellMobileAppTabsState()
    }

    private fun releaseSlotResources(slot: AppShellMobileAppTabSlot) {
        webActionsByPlaceKey.remove(slot.placeKey)
        if (slot.entryToken.isNotBlank()) {
            releaseEntryToken(slot.entryToken, slot.entryOwnerId)
        }
    }
}

/**
 * Compact shell environment bundle passed from `SettingsHomePage` into top-level App tab effects,
 * tap handlers, host, and action menu to keep `RaftAppShellReadyContent` well within its JVM
 * method-size budget.
 */
@Stable
internal class AppShellMobileAppTabShellEnv(
    val controller: AppShellMobileAppTabController,
    val mobilePlacesShell: AppShellMobilePlacesShellState,
    val sharedStores: RaftSharedStoreProvider,
    val storeScope: RaftShellStoreScope,
    val pager: Pager,
    val bridge: BridgeModule,
    val linkNavigator: RaftLinkNavigator,
    val accountId: String?,
    val serverId: String?,
    val serverName: String,
)

internal fun appShellResolveMobileAppTabServerName(
    serverMenuModel: RaftServerMenuModel?,
    readySession: StoredAuthSession?,
    readyServerId: String?,
): String =
    serverMenuModel?.currentServer?.name?.takeIf(String::isNotBlank)
        ?: readySession?.servers?.firstOrNull { it.id == readyServerId }?.name
        ?: readySession?.currentServerSummary()?.name
        ?: ""

/**
 * Handles the `app:<clientId>` branch inside `selectAppShellTab`. Returns the updated
 * [AppShellTabHistory] when [nextTab] activated a top-level mobile App tab (so the caller returns
 * immediately without changing built-in `selectedTab`), or null to fall through to built-in tab
 * selection (after deactivating any App tab overlay).
 */
internal fun appShellTrySelectMobileAppTab(
    nextTab: String,
    previousVisibleTab: String,
    navRail: Boolean,
    source: AppShellTabSwitchSource,
    currentHistory: AppShellTabHistory,
    controller: AppShellMobileAppTabController,
    mobilePlacesShell: AppShellMobilePlacesShellState,
    readyServerId: String?,
    bridge: BridgeModule,
    onRecordUserPickedServer: (String?) -> Unit,
): AppShellTabHistory? {
    val appClientId = raftRailAppPlaceClientId(nextTab)
    if (appClientId != null && mobilePlacesShell.appsEnabled) {
        val canonicalAppKey = "$RaftRailAppPlacePrefix$appClientId"
        val app = mobilePlacesShell.appPlacesByKey[canonicalAppKey]
        val cleanServerId = readyServerId?.trim()?.takeIf { it.isNotEmpty() }
        if (app != null && cleanServerId != null) {
            if (source == AppShellTabSwitchSource.User) {
                onRecordUserPickedServer(readyServerId)
            }
            val nextHistory =
                when (source) {
                    AppShellTabSwitchSource.User ->
                        currentHistory.selected(
                            from = previousVisibleTab,
                            to = canonicalAppKey,
                            roots = appShellTabHistoryRoots(navRail, mobilePlacesShell.activePhoneTabKeys),
                        )
                    AppShellTabSwitchSource.Back -> currentHistory.arrivedByBack(canonicalAppKey)
                    AppShellTabSwitchSource.Programmatic -> AppShellTabHistory()
                }
            controller.openOrActivate(
                serverId = cleanServerId,
                app = app,
                resolveIconUrl = mobilePlacesShell.resolveAppIconUrl,
            )
            bridge.log(
                "app_shell_select_tab next=$canonicalAppKey from=$previousVisibleTab " +
                    "mode=mobile_app_tab source=${source.name} history=${nextHistory.tabs.size}",
            )
            return nextHistory
        }
    }
    controller.deactivateToBuiltInTab()
    return null
}

internal enum class AppShellMobileAppBackResult { Handled, ExitApp, NotApplicable }

/**
 * Handles Android system Back for top-level mobile App tabs (action menu -> unavailable empty
 * state -> WebView `goBack()` -> tab history / primary tab -> exit app on 1st tab).
 */
internal fun appShellHandleMobileAppTabBack(
    controller: AppShellMobileAppTabController,
    backNavRail: Boolean,
    activePhoneTabKeys: List<String>,
    tabHistory: AppShellTabHistory,
    bridge: BridgeModule,
    onSelectBackTarget: (String) -> Unit,
): AppShellMobileAppBackResult {
    val appState = controller.state
    if (appState.actionMenuPlaceKey != null) {
        controller.dismissActionMenu()
        return AppShellMobileAppBackResult.Handled
    }
    if (appState.unavailableApp != null) {
        val primary = if (backNavRail) "home" else appShellPhonePrimaryTabKey(activePhoneTabKeys)
        onSelectBackTarget(primary)
        return AppShellMobileAppBackResult.Handled
    }
    val activeKey = appState.activePlaceKey ?: return AppShellMobileAppBackResult.NotApplicable
    if (controller.goBackActive()) {
        return AppShellMobileAppBackResult.Handled
    }
    val target =
        tabHistory.backTarget(
            current = activeKey,
            roots = appShellTabHistoryRoots(backNavRail, activePhoneTabKeys),
            primaryTab = if (backNavRail) "home" else appShellPhonePrimaryTabKey(activePhoneTabKeys),
        ) ?: return AppShellMobileAppBackResult.ExitApp
    bridge.log("app_back_tab_history from=$activeKey to=$target history=${tabHistory.tabs.size}")
    onSelectBackTarget(target)
    return AppShellMobileAppBackResult.Handled
}

/**
 * Reconciles an already-remembered [AppShellMobileAppTabController] against active server,
 * flag state, live usable Apps (`appPlacesByKey`), phone bar membership, and overlay visibility.
 * Extracted outside `RaftAppShellReadyContent` to preserve its JVM method-size budget.
 */
@Composable
@NonRestartableComposable
internal fun AppShellMobileAppTabEffects(
    env: AppShellMobileAppTabShellEnv,
    navRailActive: Boolean,
    showBottomTabs: Boolean,
    serverMenuOpen: Boolean,
    onSelectFallbackAfterMovedOffPhoneBar: (String) -> Unit,
) {
    AppShellMobileAppTabEffects(
        controller = env.controller,
        mobilePlacesShell = env.mobilePlacesShell,
        readyServerId = env.serverId,
        readyServerName = env.serverName,
        navRailActive = navRailActive,
        showBottomTabs = showBottomTabs,
        serverMenuOpen = serverMenuOpen,
        onSelectFallbackAfterMovedOffPhoneBar = onSelectFallbackAfterMovedOffPhoneBar,
    )
}

@Composable
internal fun AppShellMobileAppTabEffects(
    controller: AppShellMobileAppTabController,
    mobilePlacesShell: AppShellMobilePlacesShellState,
    readyServerId: String?,
    readyServerName: String,
    navRailActive: Boolean,
    showBottomTabs: Boolean,
    serverMenuOpen: Boolean,
    onSelectFallbackAfterMovedOffPhoneBar: (String) -> Unit,
) {
    val latestFallback by rememberUpdatedState(onSelectFallbackAfterMovedOffPhoneBar)
    val snapshotLoaded = mobilePlacesShell.activeSnapshot != null

    LaunchedEffect(
        controller,
        readyServerId,
        readyServerName,
        mobilePlacesShell.appsEnabled,
        mobilePlacesShell.appPlacesByKey,
        snapshotLoaded,
    ) {
        controller.reconcileServerAndAvailability(
            serverId = readyServerId,
            serverName = readyServerName,
            appsEnabled = mobilePlacesShell.appsEnabled,
            availableAppsByKey = mobilePlacesShell.appPlacesByKey,
            snapshotLoaded = snapshotLoaded,
        )
    }

    LaunchedEffect(controller, serverMenuOpen, navRailActive, showBottomTabs) {
        if (serverMenuOpen || (!navRailActive && !showBottomTabs)) {
            controller.dismissActionMenu()
        }
    }

    // When an active phone App tab is still installed (not unavailable) but moved off the phone
    // bottom bar into More (e.g., via Edit navigation bar or another device), switch cleanly to
    // the first remaining tab so the bar selection stays consistent.
    val activeKey = controller.state.activePlaceKey
    val unavailable = controller.state.unavailableApp
    LaunchedEffect(
        controller,
        activeKey,
        unavailable,
        mobilePlacesShell.activePhoneTabKeys,
        mobilePlacesShell.appsEnabled,
        navRailActive,
        snapshotLoaded,
    ) {
        if (
            !navRailActive &&
            mobilePlacesShell.appsEnabled &&
            snapshotLoaded &&
            activeKey != null &&
            unavailable == null &&
            activeKey !in mobilePlacesShell.activePhoneTabKeys
        ) {
            val nextPrimary = appShellPhonePrimaryTabKey(mobilePlacesShell.activePhoneTabKeys)
            latestFallback(nextPrimary)
        }
    }

    DisposableEffect(controller) {
        onDispose { controller.clearAll() }
    }
}

/**
 * Remembers and reconciles [AppShellMobileAppTabController] outside `RaftAppShellReadyContent`
 * to keep `SettingsHomePage.kt` within its JVM method-size budget.
 */
@Composable
internal fun rememberAppShellMobileAppTabController(
    mobilePlacesShell: AppShellMobilePlacesShellState,
    readyAccountId: String?,
    readyServerId: String?,
    readyServerName: String,
    navRailActive: Boolean,
    showBottomTabs: Boolean = !navRailActive,
    serverMenuOpen: Boolean = false,
    onSelectFallbackAfterMovedOffPhoneBar: (String) -> Unit,
): AppShellMobileAppTabController {
    val controller = remember(readyAccountId) { AppShellMobileAppTabController() }
    AppShellMobileAppTabEffects(
        controller = controller,
        mobilePlacesShell = mobilePlacesShell,
        readyServerId = readyServerId,
        readyServerName = readyServerName,
        navRailActive = navRailActive,
        showBottomTabs = showBottomTabs,
        serverMenuOpen = serverMenuOpen,
        onSelectFallbackAfterMovedOffPhoneBar = onSelectFallbackAfterMovedOffPhoneBar,
    )
    return controller
}

/** Convenience overload delegating through [AppShellMobileAppTabShellEnv] to keep call sites small. */
internal fun handleAppShellMobileAppTabTap(
    key: String,
    env: AppShellMobileAppTabShellEnv,
    dismissServerMenu: () -> Unit,
    dismissKeyboard: () -> Unit,
    onBeforeActivateAppTab: (targetKey: String) -> Unit,
    source: String,
): Boolean =
    handleAppShellMobileAppTabTap(
        key = key,
        controller = env.controller,
        mobilePlacesShell = env.mobilePlacesShell,
        serverId = env.serverId,
        serverName = env.serverName,
        dismissServerMenu = dismissServerMenu,
        dismissKeyboard = dismissKeyboard,
        onBeforeActivateAppTab = onBeforeActivateAppTab,
        log = { env.bridge.log(it) },
        source = source,
    )

/**
 * Handles tapping a top-level `app:<clientId>` tab on the phone bottom bar or native tablet rail
 * when `tab_bar_apps_v1` is ON:
 * - Re-tapping the ALREADY-SELECTED App tab opens/toggles its App action menu (Android + iOS).
 * - Tapping an unselected App tab activates it in the 3-slot LRU keep-alive host (no pushed page),
 *   and refreshes stale mobile places in background.
 */
internal fun handleAppShellMobileAppTabTap(
    key: String,
    controller: AppShellMobileAppTabController,
    mobilePlacesShell: AppShellMobilePlacesShellState,
    serverId: String?,
    serverName: String,
    dismissServerMenu: () -> Unit,
    dismissKeyboard: () -> Unit,
    onBeforeActivateAppTab: (targetKey: String) -> Unit,
    log: (String) -> Unit,
    source: String,
): Boolean {
    if (!mobilePlacesShell.appsEnabled) return false
    val clientId = raftRailAppPlaceClientId(key) ?: return false
    val canonicalKey = "$RaftRailAppPlacePrefix$clientId"
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false

    dismissServerMenu()
    val currentState = controller.state
    if (currentState.activePlaceKey == canonicalKey && currentState.unavailableApp == null) {
        log("app_shell_mobile_app_tab_retap_menu source=$source clientId=$clientId")
        controller.toggleActionMenu(canonicalKey)
        return true
    }

    val app = mobilePlacesShell.appPlacesByKey[canonicalKey]
    if (app == null) {
        log("app_shell_mobile_app_tab_unavailable source=$source clientId=$clientId")
        if (!mobilePlacesShell.store.isFresh(cleanServerId)) {
            mobilePlacesShell.store.reloadAsync(cleanServerId)
        }
        controller.markUnavailable(
            serverId = cleanServerId,
            clientId = clientId,
            appName = clientId,
            serverName = serverName,
        )
        return true
    }

    if (!mobilePlacesShell.store.isFresh(cleanServerId)) {
        mobilePlacesShell.store.reloadAsync(cleanServerId)
    }
    dismissKeyboard()
    onBeforeActivateAppTab(canonicalKey)
    log("app_shell_mobile_app_tab_activate source=$source clientId=$clientId")
    controller.openOrActivate(
        serverId = cleanServerId,
        app = app,
        resolveIconUrl = mobilePlacesShell.resolveAppIconUrl,
    )
    return true
}

/**
 * Wraps the shell's built-in tab content (`AppShellTabPager` / wide rail inline surfaces) so it
 * stays composed and warm while a top-level App tab or its unavailable empty state is visible,
 * without painting, intercepting touches, or competing for [LocalRaftStatusBarBackdrop].
 */
@Composable
internal fun AppShellBuiltInContentLayer(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val visibleState = remember { mutableStateOf(visible) }
    visibleState.value = visible
    // Read in measure ([raftPlacedWhen]), not in placement only: a placement-only flip replays the
    // cached MeasureResult and can place a child dropped in the same pass (iOS d180 / 66b84b7c).
    val placementModifier = remember(visibleState) { Modifier.raftPlacedWhen { visibleState.value } }
    val parentBackdrop = LocalRaftStatusBarBackdrop.current
    Box(modifier = modifier.fillMaxSize().then(placementModifier)) {
        CompositionLocalProvider(
            LocalRaftStatusBarBackdrop provides (if (visible) parentBackdrop else null),
        ) {
            content()
        }
    }
}

/**
 * Hosts up to [AppShellMobileAppTabKeepAliveCap] (3) kept-alive top-level App tabs and the
 * uninstalled/permission-lost empty state inside `RaftAppShellSurface`.
 */
@Composable
@NonRestartableComposable
internal fun AppShellMobileAppTabHost(
    env: AppShellMobileAppTabShellEnv,
    pageVisible: Boolean,
    showBottomTabs: Boolean,
    bottomTabBarOverlaysContent: Boolean,
    webViewBottomInset: Dp,
    onGoToApps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppShellMobileAppTabHost(
        controller = env.controller,
        pager = env.pager,
        bridge = env.bridge,
        sharedStores = env.sharedStores,
        storeScope = env.storeScope,
        linkNavigator = env.linkNavigator,
        pageVisible = pageVisible,
        showBottomTabs = showBottomTabs,
        bottomTabBarOverlaysContent = bottomTabBarOverlaysContent,
        webViewBottomInset = webViewBottomInset,
        onGoToApps = onGoToApps,
        modifier = modifier,
    )
}

@Composable
internal fun AppShellMobileAppTabHost(
    controller: AppShellMobileAppTabController,
    pager: Pager,
    bridge: BridgeModule,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    linkNavigator: RaftLinkNavigator,
    pageVisible: Boolean,
    showBottomTabs: Boolean,
    bottomTabBarOverlaysContent: Boolean,
    webViewBottomInset: Dp,
    onGoToApps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppShellMobileAppTabHostContent(
        controller = controller,
        onGoToApps = onGoToApps,
        modifier = modifier,
    ) { slot, active, onNavigationChanged, onRegisterActions, onUnregisterActions ->
        AppShellMobileAppTabWebView(
            slot = slot,
            active = active,
            pageVisible = pageVisible,
            pager = pager,
            bridge = bridge,
            sharedStores = sharedStores,
            storeScope = storeScope,
            linkNavigator = linkNavigator,
            showBottomTabs = showBottomTabs,
            bottomTabBarOverlaysContent = bottomTabBarOverlaysContent,
            webViewBottomInset = webViewBottomInset,
            onNavigationChanged = onNavigationChanged,
            onRegisterActions = onRegisterActions,
            onUnregisterActions = onUnregisterActions,
        )
    }
}

/**
 * Slot-level keep-alive host shared by [AppShellMobileAppTabHost] and Compose UI tests. Keeps up
 * to [AppShellMobileAppTabKeepAliveCap] (3) App tab compositions warm via unplaced [raftPlacedWhen]
 * and isolates [LocalRaftStatusBarBackdrop] to the single active tab.
 */
@Composable
internal fun AppShellMobileAppTabHostContent(
    controller: AppShellMobileAppTabController,
    onGoToApps: () -> Unit,
    modifier: Modifier = Modifier,
    slotContent: @Composable (
        slot: AppShellMobileAppTabSlot,
        active: Boolean,
        onNavigationChanged: (url: String, canGoBack: Boolean) -> Unit,
        onRegisterActions: (AppShellMobileAppTabWebActions) -> Unit,
        onUnregisterActions: (AppShellMobileAppTabWebActions) -> Unit,
    ) -> Unit,
) {
    val state = controller.state
    if (state.keptTabs.isEmpty() && state.unavailableApp == null) return
    val parentBackdrop = LocalRaftStatusBarBackdrop.current

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .testTag(RaftMobileAppTabTags.HOST),
    ) {
        for (slot in state.keptTabs) {
            key(slot.compositionKey) {
                val active = state.activePlaceKey == slot.placeKey && state.unavailableApp == null
                val placedState = remember { mutableStateOf(active) }
                placedState.value = active
                // Read in measure ([raftPlacedWhen]): see AppShellBuiltInContentLayer.
                val placementModifier = remember(placedState) { Modifier.raftPlacedWhen { placedState.value } }
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .zIndex(if (active) 2f else 0f)
                            .then(placementModifier)
                            .testTag(RaftMobileAppTabTags.slot(slot.clientId)),
                ) {
                    CompositionLocalProvider(
                        LocalRaftStatusBarBackdrop provides (if (active) parentBackdrop else null),
                    ) {
                        slotContent(
                            slot,
                            active,
                            { url, canGoBack -> controller.updateNavigation(slot.placeKey, url, canGoBack) },
                            { actions -> controller.registerWebActions(slot.placeKey, actions) },
                            { actions -> controller.unregisterWebActions(slot.placeKey, actions) },
                        )
                    }
                }
            }
        }

        val unavailable = state.unavailableApp
        if (unavailable != null) {
            AppShellMobileAppUnavailableEmptyState(
                unavailable = unavailable,
                onGoToApps = onGoToApps,
                modifier = Modifier.fillMaxSize().zIndex(3f),
            )
        }
    }
}

/**
 * Full-area empty state displayed when an active top-level App tab is uninstalled or loses
 * permission (`"{App} isn't on {server} anymore"` + `"Go to Apps"`), keeping the user on the
 * screen with no tab highlighted on the bottom bar or tablet rail.
 */
@Composable
internal fun AppShellMobileAppUnavailableEmptyState(
    unavailable: RaftUnavailableRailApp,
    onGoToApps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val topSafeAreaConsumed = LocalRaftTopSafeAreaConsumed.current
    val topSafeArea = if (topSafeAreaConsumed) 0.dp else raftPageWindowTopSafeAreaPadding()
    RaftDesignSystemTheme {
        val canvas = RaftTheme.colors.layerCanvas
        if (!topSafeAreaConsumed) {
            RaftStatusBarBackdropClaim(canvas, enabled = topSafeArea > 0.dp)
        }
        Box(
            modifier =
                modifier
                    .background(canvas)
                    .padding(top = topSafeArea)
                    .raftSafeAreaHorizontalPadding()
                    .testTag(RaftMobileAppTabTags.UNAVAILABLE_EMPTY_STATE),
            contentAlignment = Alignment.Center,
        ) {
            RaftEmptyState(
                title =
                    stringResource(
                        Res.string.rail_places_unavailable_title,
                        unavailable.appName,
                        unavailable.serverName,
                    ),
                modifier = Modifier.fillMaxSize(),
                icon = {
                    RaftContentLucideIcon(
                        name = RaftLucideIconName.Blocks,
                        size = RaftEmptyStateDefaults.IconSize,
                    )
                },
                actions = {
                    RaftButton(
                        text = stringResource(Res.string.rail_places_unavailable_go_to_apps),
                        onClick = onGoToApps,
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        modifier = Modifier.testTag(RaftMobileAppTabTags.UNAVAILABLE_GO_TO_APPS),
                    )
                },
            )
        }
    }
}

/**
 * Top-level App tab WebView surface (Kirby v10 §5 / §7):
 * - NO Back button, NO Raft 56px top app header.
 * - Starts below the top status bar safe area (`layer-canvas` on frame 1, adopting the page's
 *   `theme-color` via [WebContainerSafeAreaColorMode.AutoFromPage]).
 * - Top `PageLoadingLine` (`RaftWebPageLoadingBar`) below the status bar while loading, and clean
 *   failure empty state + Retry on load error (NEVER `Open in browser`).
 * - Full native Raft Agent Login sign-in sheet, JS dialogs, App Store 3.1.1 guards, and
 *   cross-origin outbound / installed-App routing parity with pushed App pages.
 */
@Composable
private fun AppShellMobileAppTabWebView(
    slot: AppShellMobileAppTabSlot,
    active: Boolean,
    pageVisible: Boolean,
    pager: Pager,
    bridge: BridgeModule,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    linkNavigator: RaftLinkNavigator,
    showBottomTabs: Boolean,
    bottomTabBarOverlaysContent: Boolean,
    webViewBottomInset: Dp,
    onNavigationChanged: (url: String, canGoBack: Boolean) -> Unit,
    onRegisterActions: (AppShellMobileAppTabWebActions) -> Unit,
    onUnregisterActions: (AppShellMobileAppTabWebActions) -> Unit,
) {
    val appStoreBillingRules = raftPlatformFollowsAppStoreBillingRules()
    val activeEnvironment by sharedStores.apiEnvironmentStore.state.collectAsState()
    val activeWebBaseUrl = activeEnvironment.webUrl
    val activeApiBaseUrl = activeEnvironment.apiBaseUrl
    val sessionKey = slot.compositionKey
    val launchUrl = slot.app.homepageUrl.trim().takeIf { it.isNotEmpty() }

    val launchBlocked =
        remember(launchUrl, activeWebBaseUrl, appStoreBillingRules) {
            launchUrl != null && raftInAppBrowserShouldBlockUrl(launchUrl, activeWebBaseUrl, appStoreBillingRules)
        }
    val effectiveLaunchUrl = remember(sessionKey, launchBlocked) { launchUrl?.takeUnless { launchBlocked } }
    val entryRequest =
        remember(slot.entryToken, effectiveLaunchUrl, slot.entryOwnerId) {
            if (slot.entryToken.isNotBlank() && effectiveLaunchUrl != null) {
                RaftAppEntryRegistry.process.claim(slot.entryToken, effectiveLaunchUrl, slot.entryOwnerId)
            } else {
                null
            }
        }
    val entryContext =
        remember(entryRequest, effectiveLaunchUrl, activeWebBaseUrl, activeApiBaseUrl) {
            if (entryRequest != null && effectiveLaunchUrl != null) {
                raftAppEntryContext(
                    request = entryRequest,
                    url = effectiveLaunchUrl,
                    raftHosts = raftBrowserRaftHosts(activeWebBaseUrl, activeApiBaseUrl),
                    debug = RaftCmpRouter.isDebugBuild,
                    platformName = raftPlatformName(),
                )
            } else {
                null
            }
        }
    val useEphemeralStore =
        remember(effectiveLaunchUrl, activeWebBaseUrl, appStoreBillingRules) {
            raftInAppBrowserUsesEphemeralStore(effectiveLaunchUrl, activeWebBaseUrl, appStoreBillingRules)
        }
    val storageResolution =
        remember(entryContext, useEphemeralStore) {
            resolveRaftMobileWebPanelStorage(
                isRaftAppEntry = entryContext != null,
                useEphemeralStore = useEphemeralStore,
                supportsIsolatedThirdPartyProfile = raftPlatformSupportsIsolatedWebViewProfile(),
            )
        }

    val webController = remember(sessionKey) { RaftWebViewController() }
    val externalNavigator =
        rememberRaftLinkNavigator(
            pager = pager,
            bridge = bridge,
            routeScope = RaftInAppBrowserRouteScope.Unscoped,
        )
    val raftHostNavigator =
        rememberRaftLinkNavigator(
            pager = pager,
            bridge = bridge,
            routeScope = RaftInAppBrowserRouteScope.InheritShell,
        )
    val pagerVisible = rememberRaftPagerAppeared(pager)
    val surfaceVisible = active && pageVisible && pagerVisible

    val authStore = remember(sharedStores, storeScope) { sharedStores.authStore(storeScope) }
    val authEvents = remember(authStore, sharedStores.authStore) { settingsWebViewAuthEventSource(authStore, sharedStores.authStore) }
    val initialSession =
        remember(sharedStores.authStore, storeScope) {
            val committed = runCatching { sharedStores.authStore.readCommittedSessionSnapshot() }.getOrNull()
            val expectedServerId = storeScope.initialServerId?.trim()?.takeIf { it.isNotEmpty() }
            if (committed != null && (expectedServerId == null || committed.currentServerId == expectedServerId)) {
                committed
            } else {
                null
            }
        }
    val authSnapshot = rememberSettingsWebViewAuthSnapshot(authStore, authEvents, initialSession = initialSession)
    var navigationState by
        remember(sessionKey, effectiveLaunchUrl) {
            mutableStateOf(
                RaftWebViewNavigationState(
                    url = effectiveLaunchUrl.orEmpty(),
                    isLoading = effectiveLaunchUrl != null,
                ),
            )
        }
    var loadError by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf<String?>(null) }
    var webViewAttachReady by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf(false) }
    var hasVisualCommit by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf(false) }
    var hasCommittedDocument by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf(false) }
    var committedDocumentUrl by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf("") }
    var lastObservedUrl by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf(effectiveLaunchUrl.orEmpty()) }
    var lastDeflectedNavigationKey by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf<String?>(null) }
    var lastCommittedGeneration by remember(sessionKey, effectiveLaunchUrl) { mutableIntStateOf(-1) }
    // One load watchdog per attempt (the first load, then each Retry / Reload / Home / new load after
    // a blank error): logs the load (`RaftWebViewLoad page=mobile_app_tab host=...`) and detects a
    // page that finished loading but stays blank ([appShellMobileAppTabShowsBlankError]).
    var loadAttempt by remember(sessionKey, effectiveLaunchUrl) { mutableIntStateOf(0) }
    // Retry / Reload / Home start their load after the attempt is bumped, from a live page: the next
    // watchdog waits for that load to start. A re-arm after a stall follows a load already started.
    var nextAttemptAwaitsLoadStart by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf(false) }
    val loadWatchdog =
        remember(sessionKey, effectiveLaunchUrl, storageResolution, loadAttempt) {
            if (effectiveLaunchUrl != null && storageResolution is RaftMobileWebPanelLaunchResolution.OpenInPanel) {
                RaftWebViewLoadWatchdog(
                    page = AppShellMobileAppTabDiagnosticsSurface,
                    url = effectiveLaunchUrl,
                    retry = loadAttempt,
                    stallTimeoutMs = AppShellMobileAppTabBlankTimeoutMs,
                    probeUntilContent = true,
                    awaitLoadStart = loadAttempt > 0 && nextAttemptAwaitsLoadStart,
                    stallShowsError = ::appShellMobileAppTabShowsBlankError,
                )
            } else {
                null
            }
        }
    val blankAfterLoad = loadWatchdog != null && appShellMobileAppTabShowsBlankError(loadWatchdog.state)
    // Latched once any attempt in this tab showed content: later loads keep the page and the loading
    // bar instead of covering it with the first-load spinner again.
    var hasShownContent by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf(false) }
    val loadReady = loadWatchdog?.state?.phase == RaftWebViewLoadPhase.Ready
    LaunchedEffect(loadReady) {
        if (loadReady) hasShownContent = true
    }
    // The stalled watchdog a new load already replaced (callbacks before the next recomposition still see it).
    var restartedAfterStall by remember(sessionKey, effectiveLaunchUrl) { mutableStateOf<RaftWebViewLoadWatchdog?>(null) }
    LaunchedEffect(loadWatchdog, blankAfterLoad) {
        if (blankAfterLoad) {
            bridge.logWarn(
                "mobile_app_tab_blank clientId=${slot.clientId} host=${raftWebViewLogHost(effectiveLaunchUrl.orEmpty())} " +
                    "attempt=${loadAttempt + 1} finished=${loadWatchdog?.state?.finished} timeoutMs=$AppShellMobileAppTabBlankTimeoutMs",
            )
        }
    }
    val latestHomepageUrl by rememberUpdatedState(slot.app.homepageUrl)

    fun handleAppStoreRestrictedPurchase(targetUrl: String): Boolean {
        if (!raftInAppBrowserShouldBlockUrl(targetUrl, activeWebBaseUrl, appStoreBillingRules)) return false
        bridge.logWarn("mobile_app_tab_appstore_purchase_blocked url=${raftOwnWebUrlForLog(targetUrl)}")
        if (
            raftUrlIsOwnBillingPath(targetUrl, activeWebBaseUrl) &&
            settingsBillingOpenTarget() != SettingsBillingOpenTarget.ExternalBrowser
        ) {
            pager.openSettingsBillingPage(storeScope, replaceCurrentPage = false)
        }
        return true
    }

    fun openSignInInSystemBrowser(authorizeUrl: String) {
        val targetUrl =
            resolveRaftBrowserSignInExternalBrowserUrlForEnvironment(
                currentUrl = navigationState.url,
                fallbackUrls = listOf(committedDocumentUrl, effectiveLaunchUrl, latestHomepageUrl),
                declinedAuthorizeUrl = authorizeUrl,
                activeApiBaseUrl = activeApiBaseUrl,
                activeWebBaseUrl = activeWebBaseUrl,
                allowLoopback = RaftCmpRouter.isDebugBuild,
            ) ?: return
        if (handleAppStoreRestrictedPurchase(targetUrl)) return
        externalNavigator.open(targetUrl, RaftLinkOpenIntent.ForceExternal)
    }

    val signInHost =
        rememberInAppBrowserSignInHost(
            pager = pager,
            bridge = bridge,
            sharedStores = sharedStores,
            storeScope = storeScope,
            entryContext = entryContext,
            activeWebBaseUrl = activeWebBaseUrl,
            activeApiBaseUrl = activeApiBaseUrl,
            controller = webController,
            sessionKey = sessionKey,
            panelVisible = surfaceVisible,
            onOpenInBrowser = ::openSignInInSystemBrowser,
        )
    val signInUiState by signInHost.session.uiState.collectAsState()
    val stepUpState by signInHost.stepUp.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()

    var pendingExternalAppLaunch by remember(sessionKey) {
        mutableStateOf<RaftExternalAppLaunchDecision.ConfirmExternalApp?>(null)
    }
    LaunchedEffect(surfaceVisible) {
        if (!surfaceVisible) pendingExternalAppLaunch = null
    }
    val jsDialogsEnabled = surfaceVisible && signInUiState.sheet == null && pendingExternalAppLaunch == null
    val jsDialogState = remember(sessionKey) { RaftWebJsDialogState(initialVisible = jsDialogsEnabled) }
    LaunchedEffect(jsDialogState, jsDialogsEnabled) {
        jsDialogState.onVisibilityChanged(jsDialogsEnabled)
    }

    LaunchedEffect(sessionKey, effectiveLaunchUrl) {
        if (effectiveLaunchUrl == null) return@LaunchedEffect
        withFrameNanos { }
        webViewAttachReady = true
    }

    val latestSurfaceVisible by rememberUpdatedState(surfaceVisible)
    val latestOnNavigationChanged by rememberUpdatedState(onNavigationChanged)

    // On iOS, let edge-swipe navigate WebView history when canGoBack is true.
    RaftBlockBackSwipe(enabled = surfaceVisible && navigationState.canGoBack)

    fun reloadCurrentPage() {
        loadError = null
        nextAttemptAwaitsLoadStart = true
        loadAttempt += 1
        if (signInUiState.declinedAuthorizeUrl != null) {
            signInHost.session.dismissDeclinedNotice()
        }
        val freshTarget =
            resolveRaftMobileWebPanelReloadTargetUrl(
                currentUrl = navigationState.url,
                effectiveLaunchUrl = effectiveLaunchUrl,
                hasCommittedDocument = hasCommittedDocument,
            )
        if (freshTarget != null && webController.loadUrl(freshTarget)) {
            return
        }
        webController.reload()
    }

    fun loadAppHomepage() {
        val home = latestHomepageUrl.trim().takeIf { it.isNotEmpty() } ?: return
        loadError = null
        nextAttemptAwaitsLoadStart = true
        loadAttempt += 1
        if (signInUiState.declinedAuthorizeUrl != null) {
            signInHost.session.dismissDeclinedNotice()
        }
        webController.loadUrl(home)
    }

    fun goBackInWebView(): Boolean {
        if (!navigationState.canGoBack) return false
        loadError = null
        webController.goBack()
        return true
    }

    val actionsHandle =
        remember(sessionKey) {
            AppShellMobileAppTabWebActions(
                reload = ::reloadCurrentPage,
                loadHomepage = ::loadAppHomepage,
                goBack = ::goBackInWebView,
            )
        }
    DisposableEffect(slot.placeKey, actionsHandle) {
        onRegisterActions(actionsHandle)
        onDispose { onUnregisterActions(actionsHandle) }
    }

    fun routeRaftHostOut(targetUrl: String) {
        if (entryContext != null || !appStoreBillingRules) {
            val ownTarget =
                if (raftOwnLinkIsWebPage(targetUrl, activeWebBaseUrl)) {
                    pager.openRaftOwnWebPage(targetUrl, storeScopeOverride = storeScope, activeWebBaseUrl = activeWebBaseUrl)
                } else {
                    false
                }
            if (!ownTarget) {
                val decision =
                    if (raftOwnLinkShellOpener(webUrl = { activeWebBaseUrl })(targetUrl)) {
                        RaftLinkOpenDecision(RaftLinkOpenTarget.InAppDestination, targetUrl)
                    } else {
                        raftHostNavigator.open(targetUrl, RaftLinkOpenIntent.RaftWebPageInBrowser)
                    }
                if (decision.target == RaftLinkOpenTarget.Rejected) {
                    externalNavigator.open(targetUrl, RaftLinkOpenIntent.RaftWebPageInBrowser)
                }
            }
            return
        }
        externalNavigator.open(targetUrl, RaftLinkOpenIntent.RaftWebPageInBrowser)
    }

    fun lookupOtherInstalledAppSync(candidateOrigin: String): Pair<RaftInstalledAppOriginMatch, String>? {
        val serverId =
            entryContext?.preferredServerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: authSnapshot.session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
        val scope = sharedStores.currentInstalledAppScopeSync(serverId)
        val cached = scope?.let { sharedStores.installedAppOriginsCache.lookupSync(it, candidateOrigin) }
        if (cached is RaftInstalledAppSyncLookup.Matched && cached.match.origin == candidateOrigin) {
            return sharedStores.enrichInstalledAppOriginMatch(cached.serverId, cached.match) to cached.serverId
        }
        return sharedStores.installedAppOriginMatchFromPlaces(serverId, candidateOrigin)?.let { match ->
            match to serverId
        }
    }

    fun routeCrossOriginOutboundFromApp(targetUrl: String): Boolean {
        val scopeOrigin = entryContext?.scopeOrigin ?: return false
        if (useEphemeralStore) return false
        if (
            !raftAppShouldRouteCrossOriginOutbound(
                candidateUrl = targetUrl,
                scopeOrigin = scopeOrigin,
                activeWebBaseUrl = activeWebBaseUrl,
                activeApiBaseUrl = activeApiBaseUrl,
                appStoreBillingRules = appStoreBillingRules,
                isRedirect = false,
                committedDocumentUrl = committedDocumentUrl,
            )
        ) {
            return false
        }
        val candidateOrigin = raftAppEntryOriginOf(targetUrl) ?: return false
        val installedOther = lookupOtherInstalledAppSync(candidateOrigin)
        if (installedOther != null) {
            val (match, targetServerId) = installedOther
            linkNavigator.openAppEntry(
                targetUrl,
                RaftAppEntryRequest(
                    scopeOrigin = match.origin,
                    appName = match.appName,
                    preferredServerId = targetServerId,
                    appLogoUrl = match.logoUrl,
                ),
            )
        } else if (raftPlatformSupportsIsolatedWebViewProfile()) {
            pager.openRaftInAppBrowserOutboundChild(
                rawUrl = targetUrl,
                storeScopeOverride = storeScope,
            )
        } else {
            bridge.openUrl(targetUrl, systemInAppBrowser = true)
        }
        return true
    }

    RaftDesignSystemTheme {
        val canvasColor = RaftTheme.colors.layerCanvas
        val canvasArgb = canvasColor.toArgb()
        val topSafeAreaConsumed = LocalRaftTopSafeAreaConsumed.current
        val topSafeArea = if (topSafeAreaConsumed) 0.dp else raftPageWindowTopSafeAreaPadding()
        val safeAreaPolicy =
            remember(
                topSafeAreaConsumed,
                showBottomTabs,
                bottomTabBarOverlaysContent,
                webViewBottomInset,
                canvasArgb,
            ) {
                appShellMobileAppTabSafeAreaPolicy(
                    topSafeAreaConsumed = topSafeAreaConsumed,
                    showBottomTabs = showBottomTabs,
                    bottomTabBarOverlaysContent = bottomTabBarOverlaysContent,
                    webViewBottomInset = webViewBottomInset,
                    fallbackBackdropArgb = canvasArgb,
                )
            }

        Box(modifier = Modifier.fillMaxSize().background(canvasColor)) {
            when {
                effectiveLaunchUrl == null || storageResolution !is RaftMobileWebPanelLaunchResolution.OpenInPanel -> {
                    AppShellMobileAppLoadError(
                        message = stringResource(Res.string.in_app_browser_invalid_link),
                        onRetry = null,
                        topSafeArea = topSafeArea,
                    )
                }
                webViewAttachReady -> {
                    RaftWebView(
                        url = effectiveLaunchUrl,
                        modifier = Modifier.fillMaxSize(),
                        controller = webController,
                        backgroundArgb = canvasArgb,
                        safeAreaPolicy = safeAreaPolicy,
                        allowScripts = true,
                        allowNavigation = true,
                        allowedNavigationSchemes = setOf("http", "https"),
                        domStorageEnabled = true,
                        cacheEnabled = true,
                        ephemeral = useEphemeralStore,
                        storagePartition = storageResolution.storagePartition,
                        allowsBackForwardNavigationGestures = true,
                        raftHost = if (signInHost.flagEnabled) entryContext?.raftHost else null,
                        injectedJavaScript = "",
                        diagnosticsSurface = AppShellMobileAppTabDiagnosticsSurface,
                        loadWatchdog = loadWatchdog,
                        loadWatchdogHostVisible = surfaceVisible,
                        showsFormAccessoryBar = true,
                        allowJsDialogs = jsDialogsEnabled,
                        allowNewWindows = false,
                        keepAliveKey = null,
                        onJsDialog = { request -> jsDialogState.show(request) },
                        catchesMainFrameNavigation = { ask ->
                            signInHost.session.onMainFrameNavigation(ask)
                        },
                        routesMainFrameNavigationWithContext = { ask ->
                            raftInAppBrowserShouldRouteNavigation(
                                candidateUrl = ask.url,
                                activeWebBaseUrl = activeWebBaseUrl,
                                appStoreBillingRules = appStoreBillingRules,
                                useEphemeralStore = useEphemeralStore,
                                activeApiBaseUrl = activeApiBaseUrl,
                            ) ||
                                (
                                    !useEphemeralStore &&
                                        entryContext != null &&
                                        raftAppShouldRouteCrossOriginOutbound(
                                            candidateUrl = ask.url,
                                            scopeOrigin = entryContext.scopeOrigin,
                                            activeWebBaseUrl = activeWebBaseUrl,
                                            activeApiBaseUrl = activeApiBaseUrl,
                                            appStoreBillingRules = appStoreBillingRules,
                                            isRedirect = ask.isRedirect,
                                            committedDocumentUrl = ask.committedUrl,
                                        )
                                    )
                        },
                        onUrlChange = { observedUrl ->
                            val cleanObserved = observedUrl.trim()
                            if (cleanObserved.isNotEmpty()) {
                                lastObservedUrl = cleanObserved
                            }
                        },
                        onLoadCommit = {
                            hasVisualCommit = true
                            hasCommittedDocument = true
                            val observed =
                                lastObservedUrl.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
                            if (observed != null) {
                                committedDocumentUrl = observed
                            }
                            lastCommittedGeneration = navigationState.loadGeneration
                            pendingExternalAppLaunch = null
                            signInHost.session.onPageCommitted()
                        },
                        onLoadSuccess = {
                            hasVisualCommit = true
                            hasCommittedDocument = true
                            val observed =
                                lastObservedUrl.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
                            if (observed != null) {
                                committedDocumentUrl = observed
                            }
                            loadError = null
                            if (navigationState.loadGeneration != lastCommittedGeneration) {
                                lastCommittedGeneration = navigationState.loadGeneration
                                signInHost.session.onPageCommitted()
                            }
                        },
                        onLoadFailure = { reason ->
                            loadError = reason.ifBlank { "webview_load_failed" }
                            bridge.logWarn(
                                "mobile_app_tab_load_failed clientId=${slot.clientId} " +
                                    "reason=${raftMobileAppTabLogToken(reason)}",
                            )
                        },
                        onNavigationBlockedWithGesture = { blockedUrl, isUserGesture ->
                            if (handleAppStoreRestrictedPurchase(blockedUrl)) {
                                return@RaftWebView
                            }
                            if (!useEphemeralStore && raftInAppBrowserIsRaftHost(blockedUrl, activeWebBaseUrl, activeApiBaseUrl)) {
                                routeRaftHostOut(blockedUrl)
                                return@RaftWebView
                            }
                            if (routeCrossOriginOutboundFromApp(blockedUrl)) {
                                return@RaftWebView
                            }
                            when (
                                val decision =
                                    classifyRaftExternalAppLaunch(
                                        rawUrl = blockedUrl,
                                        isUserGesture = isUserGesture,
                                        panelVisible = latestSurfaceVisible,
                                    )
                            ) {
                                is RaftExternalAppLaunchDecision.OpenExternalWeb -> {
                                    if (!routeCrossOriginOutboundFromApp(decision.url)) {
                                        externalNavigator.open(decision.url, RaftLinkOpenIntent.ForceExternal)
                                    }
                                }
                                is RaftExternalAppLaunchDecision.ConfirmExternalApp -> {
                                    pendingExternalAppLaunch = decision
                                }
                                is RaftExternalAppLaunchDecision.Drop -> {
                                    bridge.logWarn(
                                        "mobile_app_tab_external_launch_blocked reason=${decision.reason} scheme=${decision.scheme.orEmpty()}",
                                    )
                                }
                            }
                        },
                        onNavigationStateChange = { nextState ->
                            val nextUrl = nextState.url.trim()
                            when (
                                classifyRaftInAppBrowserObservedNavigation(
                                    candidateUrl = nextUrl,
                                    activeWebBaseUrl = activeWebBaseUrl,
                                    appStoreBillingRules = appStoreBillingRules,
                                    useEphemeralStore = useEphemeralStore,
                                    activeApiBaseUrl = activeApiBaseUrl,
                                    nativeSignInEnabled = signInHost.flagEnabled,
                                    allowLoopback = RaftCmpRouter.isDebugBuild,
                                )
                            ) {
                                RaftInAppBrowserObservedNavAction.IgnoreSignInAuthorize -> return@RaftWebView
                                RaftInAppBrowserObservedNavAction.Deflect -> {
                                    val navigationKey = "${nextState.loadGeneration}|$nextUrl"
                                    if (lastDeflectedNavigationKey != navigationKey) {
                                        lastDeflectedNavigationKey = navigationKey
                                        bridge.logWarn("mobile_app_tab_state_deflected")
                                        if (nextState.isLoading) webController.stop()
                                        if (!handleAppStoreRestrictedPurchase(nextUrl)) {
                                            routeRaftHostOut(nextUrl)
                                        }
                                    }
                                    return@RaftWebView
                                }
                                RaftInAppBrowserObservedNavAction.Accept -> Unit
                            }
                            val guardedLoad = loadWatchdog
                            if (
                                nextState.isLoading &&
                                !navigationState.isLoading &&
                                guardedLoad != null &&
                                guardedLoad.state.phase == RaftWebViewLoadPhase.Stalled &&
                                restartedAfterStall !== guardedLoad
                            ) {
                                // A new load (loading rose) after this attempt ran out of time (blank error
                                // shown, or a slow load that kept its loading bar): guard it with a fresh
                                // attempt, once. A load stuck below 100% never rises again, so never re-arms.
                                restartedAfterStall = guardedLoad
                                nextAttemptAwaitsLoadStart = false
                                loadAttempt += 1
                            }
                            navigationState = nextState
                            if (nextUrl.isNotEmpty()) {
                                lastObservedUrl = nextUrl
                                latestOnNavigationChanged(nextUrl, nextState.canGoBack)
                            } else {
                                latestOnNavigationChanged(effectiveLaunchUrl, nextState.canGoBack)
                            }
                            if (nextState.progress >= 25) {
                                hasVisualCommit = true
                            }
                            if (nextState.isLoading) loadError = null
                        },
                    )

                    val declinedAuthorizeUrl = signInUiState.declinedAuthorizeUrl
                    if (declinedAuthorizeUrl != null) {
                        AppShellMobileAppLoadError(
                            message = raftBrowserSignInDeclinedMessage(signInUiState.declinedReason),
                            onRetry = {
                                signInHost.session.dismissDeclinedNotice()
                                reloadCurrentPage()
                            },
                            topSafeArea = topSafeArea,
                        )
                    } else if (loadError != null || blankAfterLoad) {
                        AppShellMobileAppLoadError(
                            message = stringResource(Res.string.in_app_browser_load_error),
                            onRetry = ::reloadCurrentPage,
                            topSafeArea = topSafeArea,
                        )
                    } else if (signInUiState.resolving) {
                        RaftBrowserSignInResolvingOverlay()
                    }
                }
                else -> Unit
            }

            val showInitialLoadingPlaceholder =
                if (loadWatchdog != null) {
                    appShellMobileAppTabShowsLoadingPlaceholder(
                        loadState = loadWatchdog.state,
                        hasShownContent = hasShownContent,
                        hasLoadError = loadError != null,
                        isSignInResolving = signInUiState.resolving,
                        hasDeclinedSignIn = signInUiState.declinedAuthorizeUrl != null,
                    )
                } else {
                    shouldShowRaftMobileWebPanelLoadingPlaceholder(
                        hasLaunchUrl = effectiveLaunchUrl != null,
                        hasVisualCommit = hasVisualCommit,
                        hasLoadError = loadError != null,
                        isSignInResolving = signInUiState.resolving,
                        hasDeclinedSignIn = signInUiState.declinedAuthorizeUrl != null,
                        isLoading = navigationState.isLoading,
                        progress = navigationState.progress,
                    )
                }
            if (showInitialLoadingPlaceholder) {
                RaftMobileWebPanelLoadingPlaceholder(
                    modifier = Modifier.padding(top = topSafeArea),
                )
            }
            if (effectiveLaunchUrl != null) {
                RaftWebPageLoadingBar(
                    state =
                        raftWebPageLoadState(
                            isLoading = navigationState.isLoading,
                            progress = navigationState.progress,
                            failed = loadError != null,
                            loadGeneration = navigationState.loadGeneration,
                        ),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = topSafeArea),
                    appearDelayMillis = 0,
                )
            }
        }
    }

    RaftWebJsDialogHost(state = jsDialogState)

    RaftExternalAppLaunchDialogHost(
        request = pendingExternalAppLaunch,
        onConfirm = { confirmed ->
            pendingExternalAppLaunch = null
            bridge.openUrl(confirmed.url, inBrowser = false)
        },
        onDismiss = { pendingExternalAppLaunch = null },
    )

    RaftBrowserSignInSheetHost(
        sheet = signInUiState.sheet,
        stepUpState = stepUpState,
        onStepUpIntent = { intent -> coroutineScope.launch { signInHost.stepUp.accept(intent) } },
        appForeground = signInHost.appForeground,
        onSelectServer = signInHost.session::selectServer,
        onApprove = signInHost.session::approveCurrent,
        onCancel = signInHost.session::cancelSheet,
        onOpenInBrowser = signInHost.session::openOriginalAuthorizeInBrowser,
    )
}

@Composable
private fun AppShellMobileAppLoadError(
    message: String,
    onRetry: (() -> Unit)?,
    topSafeArea: Dp,
) {
    val canvas = RaftTheme.colors.layerCanvas
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(canvas)
                .padding(top = topSafeArea)
                .raftSafeAreaHorizontalPadding()
                .testTag(RaftMobileAppTabTags.LOAD_ERROR),
        contentAlignment = Alignment.Center,
    ) {
        RaftEmptyState(
            title = message,
            modifier = Modifier.fillMaxSize(),
            icon = {
                RaftContentLucideIcon(
                    name = RaftLucideIconName.TriangleAlert,
                    size = RaftEmptyStateDefaults.IconSize,
                )
            },
            actions =
                if (onRetry != null) {
                    {
                        RaftButton(
                            text = stringResource(Res.string.common_retry),
                            onClick = onRetry,
                            leadingIcon = { RaftSlotIcon(RaftLucideIconName.RefreshCw) },
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag(RaftMobileAppTabTags.LOAD_ERROR_RETRY),
                        )
                    }
                } else {
                    null
                },
        )
    }
}

/**
 * Action menu opened when re-tapping an already-selected App tab (iOS & Android) or long-pressing
 * an App tab on Android (Kirby v10 §7). Anchored directly above the App tab on the phone bottom
 * bar or beside the rail on tablet/foldable.
 *
 * Strictly NEVER includes `"Open in browser"`.
 */
@Composable
internal fun AppShellMobileAppTabActionMenuOverlay(
    app: RaftRailPlaceApp?,
    currentUrl: String?,
    hasLivePage: Boolean,
    canRemoveFromNavigationBar: Boolean,
    showRemoveFromNavigationBar: Boolean,
    canEditNavigationBar: Boolean,
    navRailActive: Boolean,
    phoneTabKeys: List<String>,
    bottomInset: Dp,
    topInset: Dp,
    resolveIconUrl: (String?) -> String?,
    onDismiss: () -> Unit,
    onReload: () -> Unit,
    onCopyLink: () -> Unit,
    onBackToAppHome: () -> Unit,
    onAppDetails: () -> Unit,
    onRemoveFromNavigationBar: () -> Unit,
    onEditNavigationBar: () -> Unit,
) {
    if (app == null) return
    val placeKey = "$RaftRailAppPlacePrefix${app.clientId.lowercase()}"
    val showBackToHome = appShellMobileAppTabShowBackToHome(currentUrl, app.homepageUrl)
    val actions =
        remember(showBackToHome, showRemoveFromNavigationBar, canEditNavigationBar) {
            appShellMobileAppTabMenuActions(
                showBackToHome = showBackToHome,
                showRemoveFromNavigationBar = showRemoveFromNavigationBar,
                canEditNavigationBar = canEditNavigationBar,
            )
        }
    val horizontalBias =
        remember(placeKey, phoneTabKeys) {
            appShellMobileAppTabMenuHorizontalBias(placeKey, phoneTabKeys)
        }

    RaftBackHandler(
        enabled = true,
        label = "mobile_app_tab_action_menu",
        blocksBackSwipe = true,
        onBack = onDismiss,
    )

    RaftFloatingOverlayHost(
        onDismiss = onDismiss,
        dismissActivationDelayMillis = RaftFloatingOverlayClickTriggeredDismissDelayMillis,
    ) { _ ->
        RaftDesignSystemTheme {
            val colors = RaftTheme.colors
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(
                            start = if (navRailActive) RaftAppRailOuterWidth + 8.dp else 8.dp,
                            end = 8.dp,
                            top = topInset + 8.dp,
                            bottom = bottomInset + 8.dp,
                        ),
                contentAlignment =
                    if (navRailActive) {
                        Alignment.TopStart
                    } else {
                        BiasAlignment(horizontalBias = horizontalBias, verticalBias = 1f)
                    },
            ) {
                RaftMenuSurface(
                    modifier =
                        Modifier
                            .raftFloatingContentClickTarget()
                            .testTag(RaftMobileAppTabTags.ACTION_MENU),
                    header = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                        .testTag(RaftMobileAppTabTags.ACTION_MENU_HEADER),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RaftConnectedAppLogo(
                                    name = app.name,
                                    logoUrl = resolveIconUrl(app.iconUrl),
                                    size = RaftAvatarSize.Xs,
                                )
                                RaftText(
                                    text = app.name,
                                    style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            RaftMenuSeparator()
                        }
                    },
                ) {
                    for (action in actions) {
                        when (action) {
                            AppShellMobileAppTabMenuAction.Reload ->
                                RaftMenuItem(
                                    text = stringResource(Res.string.in_app_browser_reload),
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.RefreshCw) },
                                    enabled = hasLivePage,
                                    onClick = {
                                        onDismiss()
                                        onReload()
                                    },
                                    modifier = Modifier.testTag(RaftMobileAppTabTags.ACTION_RELOAD),
                                )
                            AppShellMobileAppTabMenuAction.CopyLink ->
                                RaftMenuItem(
                                    text = stringResource(Res.string.thread_link_menu_copy_link),
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Link) },
                                    onClick = {
                                        onDismiss()
                                        onCopyLink()
                                    },
                                    modifier = Modifier.testTag(RaftMobileAppTabTags.ACTION_COPY_LINK),
                                )
                            AppShellMobileAppTabMenuAction.BackToAppHome ->
                                RaftMenuItem(
                                    text = stringResource(Res.string.mobile_app_tab_back_to_home, app.name),
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.House) },
                                    onClick = {
                                        onDismiss()
                                        onBackToAppHome()
                                    },
                                    modifier = Modifier.testTag(RaftMobileAppTabTags.ACTION_BACK_TO_HOME),
                                )
                            AppShellMobileAppTabMenuAction.AppDetails ->
                                RaftMenuItem(
                                    text = stringResource(Res.string.rail_places_app_details),
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Info) },
                                    onClick = {
                                        onDismiss()
                                        onAppDetails()
                                    },
                                    modifier = Modifier.testTag(RaftMobileAppTabTags.ACTION_APP_DETAILS),
                                )
                            AppShellMobileAppTabMenuAction.RemoveFromNavigationBar -> {
                                RaftMenuSeparator()
                                RaftMenuItem(
                                    text = stringResource(Res.string.rail_places_remove),
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.X) },
                                    enabled = canRemoveFromNavigationBar,
                                    onClick = {
                                        onDismiss()
                                        onRemoveFromNavigationBar()
                                    },
                                    modifier = Modifier.testTag(RaftMobileAppTabTags.ACTION_REMOVE),
                                )
                            }
                            AppShellMobileAppTabMenuAction.EditNavigationBar -> {
                                if (!showRemoveFromNavigationBar) {
                                    RaftMenuSeparator()
                                }
                                RaftMenuItem(
                                    text = stringResource(Res.string.rail_places_edit),
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.SlidersHorizontal) },
                                    onClick = {
                                        onDismiss()
                                        onEditNavigationBar()
                                    },
                                    modifier = Modifier.testTag(RaftMobileAppTabTags.ACTION_EDIT_NAV_BAR),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Shell-level wrapper for [AppShellMobileAppTabActionMenuOverlay] that binds controller, clipboard,
 * App details navigation, Remove + Undo, and Edit navigation bar outside `RaftAppShellReadyContent`.
 */
@Composable
@NonRestartableComposable
internal fun AppShellMobileAppTabActionMenuHost(
    env: AppShellMobileAppTabShellEnv,
    navRailActive: Boolean,
    bottomInset: Dp,
    topInset: Dp,
    onSwitchToTab: (String) -> Unit,
    onEditNavigationBar: () -> Unit,
) {
    AppShellMobileAppTabActionMenuHost(
        controller = env.controller,
        mobilePlacesShell = env.mobilePlacesShell,
        sharedStores = env.sharedStores,
        storeScope = env.storeScope,
        pager = env.pager,
        bridge = env.bridge,
        accountId = env.accountId,
        serverId = env.serverId,
        navRailActive = navRailActive,
        bottomInset = bottomInset,
        topInset = topInset,
        onSwitchToTab = onSwitchToTab,
        onEditNavigationBar = onEditNavigationBar,
    )
}

@Composable
internal fun AppShellMobileAppTabActionMenuHost(
    controller: AppShellMobileAppTabController,
    mobilePlacesShell: AppShellMobilePlacesShellState,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    pager: Pager,
    bridge: BridgeModule,
    accountId: String?,
    serverId: String?,
    navRailActive: Boolean,
    bottomInset: Dp,
    topInset: Dp,
    onSwitchToTab: (String) -> Unit,
    onEditNavigationBar: () -> Unit,
) {
    val menuKey = controller.state.actionMenuPlaceKey ?: return
    val app = mobilePlacesShell.appPlacesByKey[menuKey] ?: return
    val slot = controller.state.slotFor(menuKey)
    val coroutineScope = rememberCoroutineScope()
    val copiedLabel = stringResource(Res.string.common_copied)
    val removedToastText = stringResource(Res.string.rail_places_removed, app.name)
    val undoLabel = stringResource(Res.string.common_undo)
    val currentUrl =
        slot?.currentUrl?.trim()?.takeIf { it.isNotEmpty() && !it.equals("about:blank", ignoreCase = true) }
            ?: app.homepageUrl
    val showRemove = !navRailActive && menuKey in mobilePlacesShell.activePhoneTabKeys
    val canRemove = showRemove && mobilePlacesShell.placeTabCount > AppShellPhoneMinPlaceTabs

    AppShellMobileAppTabActionMenuOverlay(
        app = app,
        currentUrl = currentUrl,
        hasLivePage = slot != null,
        canRemoveFromNavigationBar = canRemove,
        showRemoveFromNavigationBar = showRemove,
        canEditNavigationBar = !navRailActive,
        navRailActive = navRailActive,
        phoneTabKeys = mobilePlacesShell.activePhoneTabKeys,
        bottomInset = bottomInset,
        topInset = topInset,
        resolveIconUrl = mobilePlacesShell.resolveAppIconUrl,
        onDismiss = controller::dismissActionMenu,
        onReload = { controller.reload(menuKey) },
        onCopyLink = {
            val target = currentUrl.trim().takeIf { it.isNotEmpty() } ?: return@AppShellMobileAppTabActionMenuOverlay
            bridge.copyToPasteboard(target)
            bridge.briefToast(copiedLabel)
        },
        onBackToAppHome = { controller.loadHomepage(menuKey) },
        onAppDetails = {
            pager.openSettingsMarketplacePage(
                storeScope = storeScope,
                installedAppId = app.clientId,
            )
        },
        onRemoveFromNavigationBar = {
            val wasActive = controller.state.activePlaceKey == menuKey
            executeRemoveMobileAppFromTabBarWithUndo(
                app = app,
                wasActiveTab = wasActive,
                mobilePlacesShell = mobilePlacesShell,
                sharedStores = sharedStores,
                accountId = accountId,
                serverId = serverId,
                scope = coroutineScope,
                bridge = bridge,
                removedToastTemplate = removedToastText,
                undoLabel = undoLabel,
                onSwitchToTab = onSwitchToTab,
                onRestoreRemovedAppTab = { restoredApp ->
                    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return@executeRemoveMobileAppFromTabBarWithUndo
                    controller.openOrActivate(
                        serverId = cleanServerId,
                        app = restoredApp,
                        resolveIconUrl = mobilePlacesShell.resolveAppIconUrl,
                    )
                },
            )
        },
        onEditNavigationBar = onEditNavigationBar,
    )
}

/**
 * Executes `"Remove from navigation bar"` for [app] on [serverId]:
 * - Immediately moves `app:<clientId>` to `More[0]` and decreases `mobileBarCount` by 1 in one
 *   atomic PATCH + local tab-count cache update.
 * - When [wasActiveTab] is true, switches cleanly to the first remaining tab on the phone bar.
 * - Shows toast `"Removed <App> from your navigation bar"` + `"Undo"`, which restores the exact
 *   previous `mobilePlaces` order and `mobileBarCount` (and re-activates the App tab if it was active).
 */
internal fun executeRemoveMobileAppFromTabBarWithUndo(
    app: RaftRailPlaceApp,
    wasActiveTab: Boolean,
    mobilePlacesShell: AppShellMobilePlacesShellState,
    sharedStores: RaftSharedStoreProvider,
    accountId: String?,
    serverId: String?,
    scope: CoroutineScope,
    bridge: BridgeModule,
    removedToastTemplate: String,
    undoLabel: String,
    onSwitchToTab: (String) -> Unit,
    onRestoreRemovedAppTab: (RaftRailPlaceApp) -> Unit,
): Boolean {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val placeKey = "$RaftRailAppPlacePrefix${app.clientId.lowercase()}"
    val activeSnapshot = mobilePlacesShell.activeSnapshot
    val supportedSnapshot = activeSnapshot?.takeIf { it.serverSupportsMobileBarCount }
    val serverSupportsBarCount = supportedSnapshot != null
    val plan =
        planRemoveMobileAppFromTabBar(
            placeKey = placeKey,
            mobilePlaces = activeSnapshot?.mobilePlaces,
            artifactsEnabled = mobilePlacesShell.artifactsEnabled,
            isGuest = mobilePlacesShell.isGuest,
            appsEnabled = mobilePlacesShell.appsEnabled,
            currentTabBarCount = mobilePlacesShell.placeTabCount,
            currentServerBarCount = supportedSnapshot?.mobileBarCount,
            maxTabBarCount = mobilePlacesShell.maxPlaceTabs,
        ) ?: return false

    if (!serverSupportsBarCount) {
        sharedStores.mobilePhoneTabCountStore.setTabCount(
            accountId = accountId,
            serverId = cleanServerId,
            count = plan.nextTabBarCount,
        )
    }
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        mobilePlacesShell.store.saveOrder(
            serverId = cleanServerId,
            keys = plan.nextOrderedVisibleIds,
            mobileBarCount = MobilePlacesPatchField.Set(plan.nextTabBarCount),
        )
    }
    if (wasActiveTab) {
        onSwitchToTab(plan.nextPrimaryTabKey)
    }

    bridge.toastWithAction(
        content = removedToastTemplate,
        actionLabel = undoLabel,
        onAction = {
            val undoWireBarCount: Int? =
                plan.undoServerBarCount
                    ?: plan.undoLocalTabCount.takeIf { serverSupportsBarCount && it != AppShellPhoneDefaultPlaceTabs }
            if (!serverSupportsBarCount) {
                if (plan.undoLocalTabCount == AppShellPhoneDefaultPlaceTabs) {
                    sharedStores.mobilePhoneTabCountStore.resetServer(accountId, cleanServerId)
                } else {
                    sharedStores.mobilePhoneTabCountStore.setTabCount(
                        accountId = accountId,
                        serverId = cleanServerId,
                        count = plan.undoLocalTabCount,
                    )
                }
            } else if (undoWireBarCount == null) {
                sharedStores.mobilePhoneTabCountStore.resetServer(accountId, cleanServerId)
            }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                mobilePlacesShell.store.saveOrder(
                    serverId = cleanServerId,
                    keys = plan.undoFullKeys,
                    mobileBarCount = MobilePlacesPatchField.Set(undoWireBarCount),
                )
            }
            if (wasActiveTab) {
                onRestoreRemovedAppTab(app)
            }
        },
    )
    return true
}
