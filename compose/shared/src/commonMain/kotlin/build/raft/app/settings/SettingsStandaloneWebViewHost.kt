package build.raft.app.settings

import build.raft.designsystem.theme.RaftTheme
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.thread.accepts
import build.raft.app.thread.icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalUriHandler
import build.raft.app.base.Utils
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftPageLoadState
import build.raft.designsystem.components.RaftPageLoadingBar
import build.raft.designsystem.components.RaftPageLoadingBarAppearDelayMillis
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftStatusBarBackdropClaim
import build.raft.designsystem.components.RaftStickerTile
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.AppLocale
import build.raft.app.data.KeyValueLocalePreferenceStore
import build.raft.app.data.RaftAuthSessionEventSource
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.isArtifactContentHost
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.resolveAppLinkIconUrl
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.displayTitle
import build.raft.app.fill
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.members.iconName
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.Alignment
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.app.AuthenticatedProductPager
import build.raft.app.AuthenticatedProductRoute
import build.raft.app.shell.LocalRaftAppShellTopLevelPage
import build.raft.app.shell.LocalRaftLinkNavigator
import build.raft.app.NetworkRaftBrowserSignInApi
import build.raft.app.shell.RAFT_SHELL_INSTANCE_ID
import build.raft.app.shell.RAFT_SHELL_SERVER_ID
import build.raft.app.RAFT_WEB_VIEW_LOAD_STALL_TIMEOUT_MS
import build.raft.app.RaftBackHandler
import build.raft.app.RaftColor
import build.raft.app.RaftInstalledAppOriginMatch
import build.raft.app.RaftLucideIconName
import build.raft.app.shell.RaftNativeNavBarAction
import build.raft.app.shell.RaftNativeNavBarDecline
import build.raft.app.RaftSettingsComputersRoute
import build.raft.app.RaftTopPageHeader
import build.raft.app.RaftType
import build.raft.app.RaftWebView
import build.raft.app.RaftWebViewController
import build.raft.app.RaftWebViewDownload
import build.raft.app.RaftWebViewLoadPhase
import build.raft.app.RaftWebViewLoadWatchdog
import build.raft.app.RaftWebViewNavigationState
import build.raft.app.RememberKmmResourceLocaleSeedFromLocalActivity
import build.raft.app.SETTINGS_WEB_PAGE_DIAGNOSTICS_NAME
import build.raft.app.accepts
import build.raft.app.compat.pager.Page
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.Pager
import build.raft.app.currentAttachmentOwnerLease
import build.raft.app.nav.ProvideRaftPushedPaneDepth
import build.raft.app.nav.RAFT_REPLACE_CURRENT_PAGE
import build.raft.app.nav.raftEffectivePaneContext
import build.raft.app.optString
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.raftPageWindowTopSafeAreaPadding
import build.raft.app.raftEmbeddedWebLangTag
import build.raft.app.raftOwnWebUrlForLog
import build.raft.app.raftPlatformUsesEphemeralAuthWebView
import build.raft.app.raftSaveWebViewDownloadWithOpenToast
import build.raft.app.shell.raftShellStoreScope
import build.raft.app.raftWebOriginOf
import build.raft.app.raftWebUrlWithLang
import build.raft.app.raftWebViewUrlForLog
import build.raft.app.rememberRaftWebViewController
import build.raft.app.rememberRaftWebViewDownloadToastStrings
import kotlinx.coroutines.launch
import build.raft.webcontainer.WebContainerAndroidInsetMode
import build.raft.webcontainer.WebContainerSafeAreaColorMode
import build.raft.webcontainer.WebContainerSafeAreaPolicy

const val SETTINGS_WEB_VIEW_PAGE = "compose_settings_webview"
internal const val SETTINGS_WEB_VIEW_SURFACE = "settingsWebViewSurface"
internal const val SETTINGS_WEB_VIEW_VERSION_CODE = "versionCode"
internal const val SETTINGS_WEB_VIEW_INSTALLED_APP_ID = "installedAppId"
internal const val SETTINGS_WEB_VIEW_MCP_APP_ID = "mcpAppId"
internal const val SETTINGS_WEB_VIEW_MCP_ACCOUNT_PARAM = "mcpAccountParam"
internal const val SETTINGS_WEB_VIEW_DATA_EXPORT_ID = "dataExportId"
internal const val SETTINGS_WEB_VIEW_DATA_EXPORT_SERVER_ID = "dataExportServerId"
internal const val SETTINGS_WEB_VIEW_IM_BRIDGE_PROVIDER = "imBridgeProvider"
internal const val SETTINGS_WEB_VIEW_IM_BRIDGE_SECTION = "imBridgeSection"

@Page(SETTINGS_WEB_VIEW_PAGE, supportInLocal = true)
internal class ComposeSettingsWebViewPage : AuthenticatedProductPager(AuthenticatedProductRoute.SettingsWebView) {
    override fun willInit() {
        super.willInit()
        setAuthenticatedContent { SettingsWebViewScreen() }
    }
}

internal fun settingsWebViewPageData(
    surface: SettingsWebViewSurface,
    storeScope: build.raft.app.data.RaftShellStoreScope,
    versionCode: String = "",
    /** A search result's setting: the web page opens at `#<id>` (Billing, Administration). */
    anchor: SettingsSearchAnchorRequest? = null,
    /** An App bot's owning App row id (`?installed_app=<id>`, botiverse/slock #14286). */
    installedAppId: String? = null,
    /** An MCP App's id (`?mcp_app=<id>`, botiverse/slock #18150). */
    mcpAppId: String? = null,
    /** Optional account row to highlight on the MCP App's Accounts tab (`&mcp_account=shared|<accountId>`). */
    mcpAccountParam: String? = null,
    /** A data-export deep link's export UUID (`?data_export=<id>`, botiverse/slock #15427). */
    dataExportId: String? = null,
    /** Optional server UUID for a server data-export deep link (`&data_export_server=<id>`, botiverse/slock #15451). */
    dataExportServerId: String? = null,
    /** Optional provider slug (`slack`, `feishu`) for Settings › IM bridges deep links. */
    imBridgeProvider: String? = null,
    /** Optional section wire name (`groupMsgStatement`) for Settings › IM bridges deep links. */
    imBridgeSection: String? = null,
    replaceCurrentPage: Boolean = false,
    clearToShellRoot: Boolean = false,
): JSONObject =
    JSONObject().apply {
        put("pageName", SETTINGS_WEB_VIEW_PAGE)
        putSettingsSearchAnchor(anchor)
        put(SETTINGS_WEB_VIEW_SURFACE, surface.diagnosticsName)
        put(RAFT_SHELL_INSTANCE_ID, storeScope.shellInstanceId)
        storeScope.initialServerId?.let { put(RAFT_SHELL_SERVER_ID, it) }
        if (replaceCurrentPage) put(RAFT_REPLACE_CURRENT_PAGE, true)
        if (clearToShellRoot) put(build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT, true)
        if (surface == SettingsWebViewSurface.ReleaseNotes) {
            releaseNotesSanitizeVersionCode(versionCode).takeIf { it.isNotBlank() }?.let {
                put(SETTINGS_WEB_VIEW_VERSION_CODE, it)
            }
        }
        if (surface == SettingsWebViewSurface.Marketplace) {
            installedAppId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put(SETTINGS_WEB_VIEW_INSTALLED_APP_ID, it)
            }
            mcpAppId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put(SETTINGS_WEB_VIEW_MCP_APP_ID, it)
                mcpAccountParam?.trim()?.takeIf { param -> param.isNotEmpty() }?.let { param ->
                    put(SETTINGS_WEB_VIEW_MCP_ACCOUNT_PARAM, param)
                }
            }
        }
        if (surface == SettingsWebViewSurface.DataPrivacy) {
            dataExportUuidOrNull(dataExportId)?.let { put(SETTINGS_WEB_VIEW_DATA_EXPORT_ID, it) }
            dataExportUuidOrNull(dataExportServerId)?.let { put(SETTINGS_WEB_VIEW_DATA_EXPORT_SERVER_ID, it) }
        }
        if (surface == SettingsWebViewSurface.ImBridges) {
            sanitizeImBridgeProviderSegment(imBridgeProvider)?.let { put(SETTINGS_WEB_VIEW_IM_BRIDGE_PROVIDER, it) }
            ImBridgeConnectionSection.fromWire(imBridgeSection)?.let { put(SETTINGS_WEB_VIEW_IM_BRIDGE_SECTION, it.wireName) }
        }
    }

internal fun settingsInstalledAppIdFromPageData(params: JSONObject): String? =
    params.optString(SETTINGS_WEB_VIEW_INSTALLED_APP_ID).trim().takeIf { it.isNotEmpty() }

internal fun settingsMcpAppIdFromPageData(params: JSONObject): String? =
    params.optString(SETTINGS_WEB_VIEW_MCP_APP_ID).trim().takeIf { it.isNotEmpty() }

internal fun settingsMcpAccountParamFromPageData(params: JSONObject): String? =
    params.optString(SETTINGS_WEB_VIEW_MCP_ACCOUNT_PARAM).trim().takeIf { it.isNotEmpty() }

internal fun settingsDataExportIdFromPageData(params: JSONObject): String? =
    dataExportUuidOrNull(params.optString(SETTINGS_WEB_VIEW_DATA_EXPORT_ID))

internal fun settingsDataExportServerIdFromPageData(params: JSONObject): String? =
    dataExportUuidOrNull(params.optString(SETTINGS_WEB_VIEW_DATA_EXPORT_SERVER_ID))

internal fun settingsImBridgeProviderFromPageData(params: JSONObject): String? =
    sanitizeImBridgeProviderSegment(params.optString(SETTINGS_WEB_VIEW_IM_BRIDGE_PROVIDER))

internal fun settingsImBridgeSectionFromPageData(params: JSONObject): ImBridgeConnectionSection? =
    ImBridgeConnectionSection.fromWire(params.optString(SETTINGS_WEB_VIEW_IM_BRIDGE_SECTION))

internal fun settingsWebViewSurfaceFromPageData(params: JSONObject): SettingsWebViewSurface? {
    val surfaceName = params.optString(SETTINGS_WEB_VIEW_SURFACE).trim()
    return SettingsWebViewSurface.entries.firstOrNull { it.diagnosticsName == surfaceName }
}

internal fun Pager.openSettingsWebViewPage(
    surface: SettingsWebViewSurface,
    storeScope: build.raft.app.data.RaftShellStoreScope,
    versionCode: String = "",
    anchor: SettingsSearchAnchorRequest? = null,
    installedAppId: String? = null,
    mcpAppId: String? = null,
    mcpAccountParam: String? = null,
    dataExportId: String? = null,
    dataExportServerId: String? = null,
    imBridgeProvider: String? = null,
    imBridgeSection: String? = null,
    replaceCurrentPage: Boolean = false,
    clearToShellRoot: Boolean = false,
) {
    acquireModule<RouterModule>(RouterModule.MODULE_NAME).openPage(
        SETTINGS_WEB_VIEW_PAGE,
        settingsWebViewPageData(
            surface = surface,
            storeScope = storeScope,
            versionCode = versionCode,
            anchor = anchor,
            installedAppId = installedAppId,
            mcpAppId = mcpAppId,
            mcpAccountParam = mcpAccountParam,
            dataExportId = dataExportId,
            dataExportServerId = dataExportServerId,
            imBridgeProvider = imBridgeProvider,
            imBridgeSection = imBridgeSection,
            replaceCurrentPage = replaceCurrentPage,
            clearToShellRoot = clearToShellRoot,
        ),
    )
}

internal enum class SettingsWebViewBackAction {
    NavigateWebHistory,
    ClosePage,
}

internal fun settingsWebViewBackAction(canGoBack: Boolean): SettingsWebViewBackAction =
    if (canGoBack) SettingsWebViewBackAction.NavigateWebHistory else SettingsWebViewBackAction.ClosePage

/**
 * Whether a Settings web page handles Back itself (header arrow and system Back): always as a
 * pushed page; in the wide detail pane only to step back through the web page's own history (the
 * list beside it, and the pane's Back to the default section, cover the rest).
 */
internal fun settingsWebViewHandlesBack(wideDetail: Boolean, canGoBack: Boolean): Boolean = !wideDetail || canGoBack

internal fun performSettingsWebViewBack(
    canGoBack: Boolean,
    goBack: () -> Unit,
    closePage: () -> Unit,
): SettingsWebViewBackAction =
    settingsWebViewBackAction(canGoBack).also { action ->
        when (action) {
            SettingsWebViewBackAction.NavigateWebHistory -> goBack()
            SettingsWebViewBackAction.ClosePage -> closePage()
        }
    }

/**
 * What a Settings web page shows over its WebView. There is no cover: the WebView is shown as soon
 * as it is attached (it paints the page as it arrives, like the system browser), with a thin
 * load line on top while the document is loading. Only a failed, stalled or crashed load
 * replaces it, with the error state.
 */
internal enum class SettingsWebViewPresentation {
    /** The WebView, with the top progress bar. */
    Loading,
    Error,
    Content,
}

internal fun settingsWebViewPresentation(
    committed: Boolean,
    isLoading: Boolean,
    hasLoadError: Boolean,
): SettingsWebViewPresentation =
    when {
        hasLoadError -> SettingsWebViewPresentation.Error
        !committed || isLoading -> SettingsWebViewPresentation.Loading
        else -> SettingsWebViewPresentation.Content
    }

@Composable
private fun SettingsWebViewScreen() {
    RememberKmmResourceLocaleSeedFromLocalActivity()
    val pager = LocalActivity.current.getPager() as Pager
    val surface =
        remember(pager.pageData.params) {
            settingsWebViewSurfaceFromPageData(pager.pageData.params)
        }
    // A Settings search result opens the web page at its setting (`#<id>`, web useScrollToSettingsSection).
    val searchAnchor = remember(pager.pageData.params) { settingsSearchAnchorFromPageData(pager.pageData.params) }
    when (surface) {
        SettingsWebViewSurface.Onboarding,
        // The Artifact viewer is its own page (RAFT_ARTIFACT_VIEWER_PAGE), never a Settings route.
        SettingsWebViewSurface.ArtifactViewer -> SettingsWebViewInvalidRoute(pager)
        // Computers is a native page now; keep old settings-webview route payloads
        // (list, or one machine via settingsComputerId) compatible by rendering it here.
        SettingsWebViewSurface.Computers -> RaftSettingsComputersRoute()
        SettingsWebViewSurface.Billing ->
            // iOS: never the in-app WebView (its page offers Stripe payment; artin 11-02).
            when (settingsBillingOpenTarget()) {
                SettingsBillingOpenTarget.ExternalBrowser -> SettingsBillingExternalPage(pager)
                SettingsBillingOpenTarget.InAppWebView ->
                    StandaloneSettingsWebViewPage(
                        pager = pager,
                        title = stringResource(Res.string.settings_billing_title),
                        iconName = RaftLucideIconName.CreditCard,
                        spec = remember(searchAnchor) { settingsBillingWebViewSpec.withSettingsSearchAnchor(searchAnchor) },
                    )
                SettingsBillingOpenTarget.ViewOnly -> SettingsBillingViewOnlyPage(pager)
            }
        SettingsWebViewSurface.Marketplace -> {
            val installedAppId =
                remember(pager.pageData.params) { settingsInstalledAppIdFromPageData(pager.pageData.params) }
            val mcpAppId =
                remember(pager.pageData.params) { settingsMcpAppIdFromPageData(pager.pageData.params) }
            val mcpAccountParam =
                remember(pager.pageData.params) { settingsMcpAccountParamFromPageData(pager.pageData.params) }
            StandaloneSettingsWebViewPage(
                pager = pager,
                title = stringResource(Res.string.settings_connected_apps_title),
                iconName = RaftLucideIconName.AppWindow,
                spec =
                    remember(installedAppId, mcpAppId, mcpAccountParam) {
                        settingsMarketplaceWebViewSpec(
                            installedAppId = installedAppId,
                            mcpAppId = mcpAppId,
                            mcpAccountParam = mcpAccountParam,
                        )
                    },
            )
        }
        SettingsWebViewSurface.Administration ->
            StandaloneSettingsWebViewPage(
                pager = pager,
                title = stringResource(Res.string.settings_server_administration_title),
                iconName = RaftLucideIconName.Shield,
                spec = remember(searchAnchor) { settingsAdministrationWebViewSpec.withSettingsSearchAnchor(searchAnchor) },
            )
        SettingsWebViewSurface.ImBridges -> {
            val imBridgeProvider =
                remember(pager.pageData.params) { settingsImBridgeProviderFromPageData(pager.pageData.params) }
            val imBridgeSection =
                remember(pager.pageData.params) { settingsImBridgeSectionFromPageData(pager.pageData.params) }
            StandaloneSettingsWebViewPage(
                pager = pager,
                title = stringResource(Res.string.settings_im_bridges_title),
                iconName = RaftLucideIconName.ArrowLeftRight,
                spec =
                    remember(imBridgeProvider, imBridgeSection) {
                        settingsImBridgesWebViewSpec(
                            provider = imBridgeProvider,
                            section = imBridgeSection,
                        )
                    },
            )
        }
        SettingsWebViewSurface.AppAuthorizations ->
            StandaloneSettingsWebViewPage(
                pager = pager,
                title = stringResource(Res.string.settings_app_authorizations_title),
                iconName = RaftLucideIconName.KeyRound,
                spec = remember(searchAnchor) { settingsAppAuthorizationsWebViewSpec.withSettingsSearchAnchor(searchAnchor) },
            )
        SettingsWebViewSurface.AccountDeletion -> SettingsAccountDeletionWebViewPage(pager)
        SettingsWebViewSurface.DataPrivacy -> {
            val dataExportId =
                remember(pager.pageData.params) { settingsDataExportIdFromPageData(pager.pageData.params) }
            val dataExportServerId =
                remember(pager.pageData.params) { settingsDataExportServerIdFromPageData(pager.pageData.params) }
            StandaloneSettingsWebViewPage(
                pager = pager,
                title = stringResource(Res.string.settings_account_data_privacy_title),
                iconName = RaftLucideIconName.Download,
                spec =
                    remember(dataExportId, dataExportServerId) {
                        settingsDataPrivacyWebViewSpec(
                            exportId = dataExportId,
                            serverId = dataExportServerId,
                        )
                    },
            )
        }
        // Keep old settings-webview route payloads compatible while rendering
        // the Hands-hosted Release Notes WebView.
        SettingsWebViewSurface.ReleaseNotes -> ReleaseNotesScreen()
        SettingsWebViewSurface.WebPage -> SettingsOwnWebViewPage(pager)
        null -> SettingsWebViewInvalidRoute(pager)
    }
}

@Composable
internal fun SettingsWebViewInvalidRoute(pager: Pager) {
    Column(modifier = Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        RaftTopPageHeader(
            title = stringResource(Res.string.settings_title),
            iconName = RaftLucideIconName.Settings,
            backgroundColor = RaftColor.SurfaceWhite,
            onBack = { pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage() },
        )
        SettingsWebViewErrorContent(
            actionLabel = stringResource(Res.string.common_close),
            actionIcon = RaftLucideIconName.X,
            onAction = { pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage() },
        )
    }
}

/**
 * Product-specific parameters for a standalone Settings Web surface. Route/pageData continues to
 * carry only shell identity; canonical environment and auth bootstrap are resolved by the shared
 * host from the shell stores, while product state remains owned by the embedded Web app. There is
 * deliberately no [build.raft.app.data.SharedSettingsDestination] here: a Web surface must not
 * start a second native Settings store load for content that the SPA is already fetching.
 */
/** [this] spec, its page opened at [anchor]'s setting (`#<id>`); unchanged without one. */
internal fun StandaloneSettingsWebViewSpec.withSettingsSearchAnchor(anchor: SettingsSearchAnchorRequest?): StandaloneSettingsWebViewSpec {
    if (anchor == null) return this
    val build = buildWebUrl
    return copy(buildWebUrl = { webBaseUrl, session, localeTag -> settingsSearchWebUrlWithAnchor(build(webBaseUrl, session, localeTag), anchor) })
}

internal data class StandaloneSettingsWebViewSpec(
    val surface: SettingsWebViewSurface,
    val headerFollowsDocumentTitle: Boolean = false,
    val resolveDocumentTitle: (String) -> SettingsWebViewDocumentTitleResolution =
        ::defaultSettingsWebViewDocumentTitleResolver,
    /**
     * When false, the native host admits only the original document URL (same
     * scheme/host/port/path/query); in-page history remains available.
     */
    val allowNavigation: Boolean = true,
    val allowedNavigationSchemes: Set<String> = setOf("http", "https"),
    /**
     * When true, locks main-frame navigation to the origin of [buildWebUrl] (`mainFrameOrigin`),
     * routing off-origin navigations through `onNavigationBlocked` instead of loading third-party
     * sites inside the authenticated Settings WebView.
     */
    val lockToWebOrigin: Boolean = false,
    /** [RaftWebViewConfig.frameHosts] for embedded sub-frames (e.g. Artifact content fallback on Desktop). */
    val frameHosts: Set<String> = emptySet(),
    val bottomContentPadding: Dp = 0.dp,
    val hostEventsEnabled: Boolean = false,
    /**
     * When true (Marketplace / Connected Apps surface only), `#host=open-app&to=...` opens verified
     * installed Apps via [RaftLinkNavigator.openAppEntry] (#proj-workspace:#356). Other surfaces
     * treat `#host=open-app` as an ordinary external link.
     */
    val opensAppEntries: Boolean = false,
    /**
     * When true, in-page `blob:` / `data:` / same-origin downloads save through the app's native
     * download pipeline (Android Downloads / iOS Files) instead of being dropped as blocked links.
     */
    val allowDownloads: Boolean = false,
    /** Additional per-surface gate for same-origin `http(s)` downloads (e.g. App Store allowlists). */
    val allowUrlDownload: (String) -> Boolean = { true },
    /** Uses non-persistent/incognito WebView storage (e.g. Desktop Wry or iOS own-web fallback). */
    val ephemeral: Boolean = raftPlatformUsesEphemeralAuthWebView(),
    /**
     * When true, omits the native [RaftTopPageHeader] so the web page renders full-screen with its
     * own close affordance (`#host=close`), while preserving [RaftBackHandler] (Android Back / iOS
     * edge swipe-back).
     */
    val chromeless: Boolean = false,
    /** Optional container safe-area policy override (null keeps [settingsWebViewSafeAreaPolicy]). */
    val safeAreaPolicy: WebContainerSafeAreaPolicy? = null,
    val buildWebUrl: (webBaseUrl: String?, session: StoredAuthSession?, localeTag: String) -> String,
)

/**
 * Shared native page shell for every Settings Web surface, including Release Notes.
 *
 * The header is committed on the first frame and the heavier store/WebView body is attached on the
 * next frame. This keeps the native header stable while the native WebView is created.
 */
@Composable
internal fun StandaloneSettingsWebViewPage(
    pager: Pager,
    title: String,
    iconName: RaftLucideIconName,
    spec: StandaloneSettingsWebViewSpec,
    controller: RaftWebViewController = rememberRaftWebViewController(),
    onHostMessage: (String, JSONObject) -> Unit = { _, _ -> },
    trailingContent: (@Composable BoxScope.() -> Unit)? = null,
    nativeActions: List<RaftNativeNavBarAction> = emptyList(),
    onNavigationStateChange: (SettingsWebViewNavigationUpdate) -> Unit = {},
    onOpenExternalLink: ((String) -> Unit)? = null,
    onOpenBlockedNavigation: ((String) -> Unit)? = null,
    routesMainFrameNavigation: ((String) -> Boolean)? = null,
    onDownloadRequested: ((RaftWebViewDownload) -> Unit)? = null,
) {
    SettingsWebViewPageScaffold(
        pager = pager,
        surface = spec.surface,
        title = title,
        iconName = iconName,
        headerFollowsDocumentTitle = spec.headerFollowsDocumentTitle,
        resolveDocumentTitle = spec.resolveDocumentTitle,
        webViewController = controller,
        trailingContent = trailingContent,
        nativeActions = nativeActions,
        showHeader = !spec.chromeless,
    ) { scaffoldController, onScaffoldNavigationStateChange ->
        StandaloneSettingsWebViewBody(
            pager = pager,
            spec = spec,
            controller = scaffoldController,
            onNavigationStateChange = { update ->
                onScaffoldNavigationStateChange(update)
                onNavigationStateChange(update)
            },
            onHostMessage = onHostMessage,
            onOpenExternalLink = onOpenExternalLink,
            onOpenBlockedNavigation = onOpenBlockedNavigation,
            routesMainFrameNavigation = routesMainFrameNavigation,
            onDownloadRequested = onDownloadRequested,
        )
    }
}

@Composable
internal fun SettingsWebViewPageScaffold(
    pager: Pager,
    surface: SettingsWebViewSurface,
    title: String,
    iconName: RaftLucideIconName,
    headerFollowsDocumentTitle: Boolean = false,
    resolveDocumentTitle: (String) -> SettingsWebViewDocumentTitleResolution =
        ::defaultSettingsWebViewDocumentTitleResolver,
    webViewController: RaftWebViewController = rememberRaftWebViewController(),
    trailingContent: (@Composable BoxScope.() -> Unit)? = null,
    nativeActions: List<RaftNativeNavBarAction> = emptyList(),
    showHeader: Boolean = true,
    content: @Composable (
        controller: RaftWebViewController,
        onNavigationStateChange: (SettingsWebViewNavigationUpdate) -> Unit,
    ) -> Unit,
) {
    var bodyReady by remember { mutableStateOf(false) }
    var navigationState by remember { mutableStateOf(RaftWebViewNavigationState()) }
    var headerTitleState by remember(surface) { mutableStateOf(SettingsWebViewHeaderTitleState()) }
    LaunchedEffect(Unit) {
        // LaunchedEffect itself does not establish a rendered-frame boundary. Without awaiting a
        // frame, the heavy environment/WebView body can join the page's initial render transaction
        // and briefly obscure the header while Android attaches the native view (task #88).
        repeat(SETTINGS_WEB_VIEW_HEADER_SETTLE_FRAMES) { withFrameNanos { } }
        bodyReady = true
    }

    // Driven by LocalRaftPaneContext (RaftPaneNavDisplay): at depth 1 of a wide DetailSubStack
    // pane there is no root Back unless the web page has history; at depth > 1 (e.g. Account ->
    // Data & Privacy / Account Deletion) ‹ pops WebView history first, then pops the pane sub-stack.
    // As a promoted phone bottom-bar tab (`LocalRaftPhoneTabRoot`), suppress root Back while keeping
    // the phone status-bar inset and optional floating tab-bar clearance.
    val paneContext = raftEffectivePaneContext()
    val phoneTabRoot = LocalRaftPhoneTabRoot.current
    val suppressRootBack = !paneContext.headChrome().showBack || phoneTabRoot

    fun closePage() {
        pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
    }

    fun goBackOrClose() {
        performSettingsWebViewBack(
            canGoBack = navigationState.canGoBack,
            goBack = webViewController::goBack,
            closePage = ::closePage,
        )
    }

    RaftBackHandler(
        enabled = settingsWebViewHandlesBack(suppressRootBack, navigationState.canGoBack),
        label = "settings_webview_${surface.diagnosticsName}",
        blocksBackSwipe = false,
        onBack = ::goBackOrClose,
    )

    if (!showHeader) {
        // Chromeless WebView pages / tabs omit RaftTopPageHeader; decline the iOS native nav bar
        // so cold launch or state restore never leaves an empty UINavigationBar stuck on screen.
        RaftNativeNavBarDecline()
        Box(modifier = Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
            content(webViewController) { update ->
                navigationState = update.state
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        // This wrapper, rather than RaftTopPageHeader's inner content Box, is the sibling of the
        // WebView body. The layer must live here so it can order those two layout siblings.
        Box(modifier = Modifier.fillMaxWidth().zIndex(SETTINGS_WEB_VIEW_HEADER_Z_INDEX)) {
            ProvideRaftPushedPaneDepth(
                pushed = suppressRootBack && navigationState.canGoBack,
                onNavigateBack = ::goBackOrClose,
            ) {
                RaftTopPageHeader(
                    title =
                        if (headerFollowsDocumentTitle) {
                            headerTitleState.displayTitle(title)
                        } else {
                            title
                        },
                    iconName = iconName.takeUnless { paneContext.isEmbeddedInWidePane || phoneTabRoot },
                    backgroundColor = RaftTheme.colors.layerCanvas,
                    applyTopSafeArea = !paneContext.topBarCleared,
                    onBack = if (settingsWebViewHandlesBack(suppressRootBack, navigationState.canGoBack)) ::goBackOrClose else null,
                    nativeInterceptsBack = navigationState.canGoBack,
                    trailingContent = trailingContent,
                    nativeActions = nativeActions,
                    topLevelPage = LocalRaftAppShellTopLevelPage.current,
                )
            }
        }
        // One load line for the body: it stays composed while the placeholder gives way to the page.
        RaftWebPageLoadLineHost(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .zIndex(SETTINGS_WEB_VIEW_BODY_Z_INDEX)
                    .background(RaftTheme.colors.layerCanvas),
        ) {
            if (bodyReady) {
                content(webViewController) { update ->
                    val nextState = update.state
                    navigationState = nextState
                    if (headerFollowsDocumentTitle) {
                        headerTitleState =
                            headerTitleState.accept(
                                owner = update.owner,
                                candidate = nextState.title,
                                navigationIsLoading = nextState.isLoading,
                                resolveTitle = resolveDocumentTitle,
                            )
                    }
                }
            } else {
                SettingsWebViewLoadingPlaceholder()
            }
        }
    }
}

/** How a Settings WebView maps an observed `document.title` onto the native top bar. */
internal sealed interface SettingsWebViewDocumentTitleResolution {
    /** Commit [title] as the native top bar title. */
    data class Accept(val title: String) : SettingsWebViewDocumentTitleResolution

    /** Clear any committed document title so the native top bar returns to its localized fallback. */
    data object ResetToFallback : SettingsWebViewDocumentTitleResolution

    /** Ignore transient or unusable titles (blank strings, raw URLs before `<title>` parses). */
    data object Ignore : SettingsWebViewDocumentTitleResolution
}

internal fun defaultSettingsWebViewDocumentTitleResolver(candidate: String): SettingsWebViewDocumentTitleResolution {
    val normalized = candidate.trim()
    return if (normalized.isEmpty()) {
        SettingsWebViewDocumentTitleResolution.Ignore
    } else {
        SettingsWebViewDocumentTitleResolution.Accept(normalized)
    }
}

/**
 * Commits only a nonblank title from a completed navigation and keeps the last committed value
 * while a subsequent navigation is loading or temporarily reports an empty title. This prevents
 * initial HTML metadata and SPA/full-document transitions from flashing through the native header.
 */
internal data class SettingsWebViewHeaderTitleState(
    val documentTitle: String? = null,
    val pendingTitle: String? = null,
    val pendingResetToFallback: Boolean = false,
    val activeOwner: Long? = null,
) {
    fun accept(
        candidate: String,
        navigationIsLoading: Boolean = false,
        owner: Long = 0L,
        resolveTitle: (String) -> SettingsWebViewDocumentTitleResolution =
            ::defaultSettingsWebViewDocumentTitleResolver,
    ): SettingsWebViewHeaderTitleState {
        val ownedState =
            if (activeOwner == owner) this else copy(pendingTitle = null, pendingResetToFallback = false, activeOwner = owner)
        val resolved = resolveTitle(candidate)
        if (navigationIsLoading) {
            return when (resolved) {
                is SettingsWebViewDocumentTitleResolution.Accept ->
                    ownedState.copy(pendingTitle = resolved.title, pendingResetToFallback = false)
                SettingsWebViewDocumentTitleResolution.ResetToFallback ->
                    ownedState.copy(pendingTitle = null, pendingResetToFallback = true)
                SettingsWebViewDocumentTitleResolution.Ignore -> ownedState
            }
        }
        return when (resolved) {
            is SettingsWebViewDocumentTitleResolution.Accept ->
                ownedState.copy(documentTitle = resolved.title, pendingTitle = null, pendingResetToFallback = false)
            SettingsWebViewDocumentTitleResolution.ResetToFallback ->
                ownedState.copy(documentTitle = null, pendingTitle = null, pendingResetToFallback = false)
            SettingsWebViewDocumentTitleResolution.Ignore ->
                when {
                    ownedState.pendingTitle != null ->
                        ownedState.copy(documentTitle = ownedState.pendingTitle, pendingTitle = null, pendingResetToFallback = false)
                    ownedState.pendingResetToFallback ->
                        ownedState.copy(documentTitle = null, pendingTitle = null, pendingResetToFallback = false)
                    else -> ownedState
                }
        }
    }

    fun displayTitle(fallbackTitle: String): String =
        documentTitle ?: fallbackTitle.trim()
}

internal data class SettingsWebViewNavigationUpdate(
    val owner: Long,
    val state: RaftWebViewNavigationState,
)

/** Invalidates callbacks retained by a detached native WebView generation. */
internal class SettingsWebViewNavigationAuthority {
    private var activeOwner: Long = 0L

    fun acquire(): Long {
        activeOwner = if (activeOwner == Long.MAX_VALUE) 1L else activeOwner + 1L
        return activeOwner
    }

    fun accepts(owner: Long): Boolean = owner == activeOwner

    fun release(owner: Long) {
        if (accepts(owner)) acquire()
    }
}

@Composable
private fun StandaloneSettingsWebViewBody(
    pager: Pager,
    spec: StandaloneSettingsWebViewSpec,
    controller: RaftWebViewController,
    onNavigationStateChange: (SettingsWebViewNavigationUpdate) -> Unit,
    onHostMessage: (String, JSONObject) -> Unit,
    onOpenExternalLink: ((String) -> Unit)? = null,
    onOpenBlockedNavigation: ((String) -> Unit)? = null,
    routesMainFrameNavigation: ((String) -> Boolean)? = null,
    onDownloadRequested: ((RaftWebViewDownload) -> Unit)? = null,
) {
    val bridge = Utils.bridgeModule(pager.pagerId)
    val sharedStores = remember(bridge) { build.raft.app.data.RaftSharedStoreRegistry.get(bridge) }
    // The Web settings surfaces own their product data in the embedded SPA. Keep this host path
    // limited to shell identity, canonical environment, and auth bootstrap; constructing a full
    // native SharedSettingsDataSource here would only prepare repositories that this page cannot
    // render or mutate.
    val storeScope = remember(pager.pageData.params.toString(), pager.pagerId) {
        pager.pageData.params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId)
    }
    val authStore =
        remember(sharedStores, storeScope) {
            sharedStores.authStore(storeScope)
        }
    // Subscribe to the shell-scoped auth store's own event stream when available (which forwards
    // all process-level auth events AND emits BindingMetadataChanged after every shell-local
    // server switch, even when the process store already selected the target server; #247).
    val authEvents =
        remember(authStore, sharedStores.authStore) {
            settingsWebViewAuthEventSource(authStore, sharedStores.authStore)
        }
    val authSnapshot = rememberSettingsWebViewAuthSnapshot(authStore, authEvents)
    val webBaseUrl = standaloneSettingsWebBaseUrl(sharedStores.apiEnvironmentStore)
    // #300: the page holds only the access token; it is refreshed ahead of its expiry while shown.
    val accessTokenRefresher =
        remember(sharedStores, storeScope, authStore) {
            SettingsWebViewAccessTokenRefresher(authStore, sharedStores.createAuthDataSourceForCurrentEnvironment(storeScope))
        }
    val verifyInstalledAppOrigin: (suspend (serverId: String, targetOrigin: String) -> RaftInstalledAppOriginMatch?)? =
        remember(sharedStores, storeScope, spec.opensAppEntries) {
            if (spec.opensAppEntries) {
                val api =
                    NetworkRaftBrowserSignInApi(
                        networkClient = sharedStores.networkClient(storeScope),
                        resolveLogoUrl = { logo ->
                            resolveAppLinkIconUrl(logo, sharedStores.apiEnvironmentStore.current().apiBaseUrl)
                        },
                    )
                val verifier: suspend (serverId: String, targetOrigin: String) -> RaftInstalledAppOriginMatch? = { serverId, targetOrigin ->
                    api.findInstalledAppByOrigin(serverId, targetOrigin)?.let { matched ->
                        sharedStores.enrichInstalledAppOriginMatch(serverId, matched)
                    }
                }
                verifier
            } else {
                null
            }
        }
    if (spec.opensAppEntries) {
        DisposableEffect(sharedStores) {
            onDispose { sharedStores.invalidateInstalledAppOriginsCache() }
        }
    }
    val downloadScope = rememberCoroutineScope()
    val downloadToastStrings = if (onDownloadRequested == null && spec.allowDownloads) rememberRaftWebViewDownloadToastStrings() else null
    val currentSession by rememberUpdatedState(authSnapshot.session)
    val currentWebOrigin by rememberUpdatedState(
        raftWebOriginOf(build.raft.app.sharedSettingsResolvedWebBaseUrl(webBaseUrl)).orEmpty(),
    )
    val currentAllowUrlDownload by rememberUpdatedState(spec.allowUrlDownload)
    val effectiveOnDownloadRequested: ((RaftWebViewDownload) -> Unit)? =
        when {
            onDownloadRequested != null -> onDownloadRequested
            spec.allowDownloads && downloadToastStrings != null -> {
                { download ->
                    val sessionSnapshot = currentSession
                    val serverId = sessionSnapshot?.currentServerId?.trim().orEmpty()
                    val accountId = sessionSnapshot?.user?.id?.trim().orEmpty()
                    val webOrigin = currentWebOrigin
                    val owner = currentAttachmentOwnerLease(storeScope)
                    downloadScope.launch {
                        raftSaveWebViewDownloadWithOpenToast(
                            bridge = bridge,
                            logPrefix = "settings_${spec.surface.diagnosticsName}_download",
                            cachePrefix = "webview",
                            serverId = serverId,
                            accountId = accountId,
                            webOrigin = webOrigin,
                            owner = owner,
                            readSession = {
                                runCatchingPreservingCancellation { authStore.readSession() }.getOrNull()
                            },
                            download = download,
                            strings = downloadToastStrings,
                            allowUrlDownload = currentAllowUrlDownload,
                        )
                    }
                }
            }
            else -> null
        }
    LaunchedEffect(spec.surface, spec) {
        bridge.log("settings_${spec.surface.diagnosticsName}_open")
    }
    StandaloneSettingsWebViewContent(
        authSnapshot = authSnapshot,
        webBaseUrl = webBaseUrl,
        spec = spec,
        controller = controller,
        accessTokenSyncLogger = bridge::log,
        accessTokenRefresher = accessTokenRefresher,
        accessTokenRefreshVisible = rememberRaftPagerAppeared(pager),
        onUrlChange = { url ->
            // Never the query; WebPage also drops path segments past the first (invite/share tokens).
            val loggedUrl =
                if (spec.surface == SettingsWebViewSurface.WebPage) raftOwnWebUrlForLog(url) else raftWebViewUrlForLog(url)
            bridge.log("settings_${spec.surface.diagnosticsName}_webview_url_changed url=$loggedUrl")
        },
        onLoadCommit = {
            bridge.log("settings_${spec.surface.diagnosticsName}_webview_load_commit")
        },
        onLoadSuccess = {
            bridge.log("settings_${spec.surface.diagnosticsName}_webview_load_success")
        },
        onLoadFailure = { reason ->
            bridge.log("settings_${spec.surface.diagnosticsName}_webview_load_failure reason=$reason")
        },
        onNavigationStateChange = onNavigationStateChange,
        onHostMessage = onHostMessage,
        onOpenExternalLink = onOpenExternalLink,
        onOpenBlockedNavigation = onOpenBlockedNavigation,
        routesMainFrameNavigation = routesMainFrameNavigation,
        onDownloadRequested = effectiveOnDownloadRequested,
        verifyInstalledAppOrigin = verifyInstalledAppOrigin,
    )
}

@Composable
internal fun StandaloneSettingsWebViewContent(
    authSnapshot: SettingsWebViewAuthSnapshot,
    webBaseUrl: String?,
    spec: StandaloneSettingsWebViewSpec,
    modifier: Modifier = Modifier,
    controller: RaftWebViewController = rememberRaftWebViewController(),
    onLoadCommit: () -> Unit = {},
    onLoadSuccess: () -> Unit = {},
    onUrlChange: (String) -> Unit = {},
    onLoadFailure: (String) -> Unit = {},
    onNavigationStateChange: (SettingsWebViewNavigationUpdate) -> Unit = {},
    onHostMessage: (String, JSONObject) -> Unit = { _, _ -> },
    accessTokenSyncLogger: (String) -> Unit = {},
    accessTokenRefresher: SettingsWebViewAccessTokenRefresher? = null,
    accessTokenRefreshVisible: Boolean = true,
    onOpenExternalLink: ((String) -> Unit)? = null,
    onOpenBlockedNavigation: ((String) -> Unit)? = null,
    routesMainFrameNavigation: ((String) -> Boolean)? = null,
    onDownloadRequested: ((RaftWebViewDownload) -> Unit)? = null,
    verifyInstalledAppOrigin: (suspend (serverId: String, targetOrigin: String) -> RaftInstalledAppOriginMatch?)? = null,
) {
    val linkNavigator = LocalRaftLinkNavigator.current
    val uriHandler = LocalUriHandler.current
    val defaultOpenExternalLink: (String) -> Unit =
        remember(linkNavigator, uriHandler) {
            { targetUrl ->
                if (linkNavigator != null) linkNavigator.open(targetUrl) else uriHandler.openUri(targetUrl)
            }
        }
    val openExternalLink = onOpenExternalLink ?: defaultOpenExternalLink
    val currentOpenExternalLink by rememberUpdatedState(openExternalLink)
    val currentOpenBlockedNavigation by rememberUpdatedState(onOpenBlockedNavigation ?: openExternalLink)
    val currentLogger by rememberUpdatedState(accessTokenSyncLogger)
    val currentVerifyInstalledAppOrigin by rememberUpdatedState(verifyInstalledAppOrigin)
    val session = authSnapshot.session
    // Every Raft web page the App embeds opens in the App's UI language (#proj-workspace:#388):
    // `lang=` is added here, after the page's own builder, so no page can leave it out.
    val localeTag = remember { raftEmbeddedWebLangTag() }
    val webUrl =
        remember(spec, session, webBaseUrl, localeTag) {
            raftWebUrlWithLang(spec.buildWebUrl(webBaseUrl, session, localeTag), localeTag)
        }
    val mainFrameOrigin =
        remember(spec.lockToWebOrigin, webUrl) {
            if (spec.lockToWebOrigin) raftWebOriginOf(webUrl) else null
        }
    val audioCaptureAllowedOrigin =
        remember(spec.lockToWebOrigin, mainFrameOrigin, webBaseUrl) {
            settingsWebViewAudioCaptureAllowedOrigin(
                lockToWebOrigin = spec.lockToWebOrigin,
                mainFrameOrigin = mainFrameOrigin,
                webBaseUrl = webBaseUrl,
            )
        }
    val hostAuthBinding = rememberSettingsWebViewHostAuthBinding(authSnapshot, controller)
    val hostOpenExternalDeduper =
        remember(webUrl, hostAuthBinding?.webViewGeneration) {
            SettingsWebViewHostOpenExternalDeduper()
        }
    val hostOpenExternalClock =
        remember(webUrl, hostAuthBinding?.webViewGeneration) {
            kotlin.time.TimeSource.Monotonic.markNow()
        }
    // Deferred out of synchronous onUrlChange (iOS decidePolicyForNavigationAction runs before
    // decisionHandler(Allow), so running replaceState synchronously would test the old hash).
    var pendingHostOpenExternal by
        remember(webUrl, hostAuthBinding?.webViewGeneration) {
            mutableStateOf<SettingsWebViewHostOpenExternalDecision?>(null)
        }
    val injectedJavaScript =
        remember(spec.surface, session, hostAuthBinding, webUrl) {
            standaloneSettingsWebViewInjectedJavaScript(session, hostAuthBinding, spec.surface, webOrigin = webUrl)
        }
    var documentReady by remember(webUrl, hostAuthBinding?.webViewGeneration) { mutableStateOf(false) }

    LaunchedEffect(pendingHostOpenExternal) {
        val decision = pendingHostOpenExternal ?: return@LaunchedEffect
        val clearScript = settingsWebViewHostOpenExternalTakenScript(webUrl, decision.previousHash)
        if (clearScript.isNotEmpty()) {
            controller.evaluateJavaScript(clearScript)
        }
        val target = decision.targetUrl
        if (target != null) {
            val loggedUrl =
                if (spec.surface == SettingsWebViewSurface.WebPage) raftOwnWebUrlForLog(target) else raftWebViewUrlForLog(target)
            val result =
                dispatchSettingsWebViewHostOpen(
                    decision = decision,
                    opensAppEntries = spec.opensAppEntries,
                    currentServerId = session?.currentServerId,
                    verifyInstalledAppOrigin = currentVerifyInstalledAppOrigin,
                    openAppEntry =
                        linkNavigator?.let { navigator ->
                            { url, request -> navigator.openAppEntry(url, request) }
                        },
                    openExternal = currentOpenExternalLink,
                )
            currentLogger(
                "settings_${spec.surface.diagnosticsName}_host_open_${if (decision.kind == SettingsWebViewHostOpenKind.App) "app" else "external"} " +
                    "result=$result url=$loggedUrl"
            )
        } else {
            currentLogger(
                "settings_${spec.surface.diagnosticsName}_host_open_external " +
                    "result=dropped reason=not_http_url"
            )
        }
        pendingHostOpenExternal = null
    }

    fun handleHostOpenExternal(candidateUrl: String, retryClearWhenSettled: Boolean = false) {
        val decision =
            hostOpenExternalDeduper.observe(
                pageUrl = candidateUrl,
                webOrigin = webUrl,
                nowMs = hostOpenExternalClock.elapsedNow().inWholeMilliseconds,
            )
        if (decision != null) {
            pendingHostOpenExternal = decision
        } else if (
            retryClearWhenSettled &&
            pendingHostOpenExternal == null &&
            hostOpenExternalDeduper.awaitingHashClear &&
            settingsWebViewAsksHostOpen(candidateUrl, webUrl)
        ) {
            // If an earlier replaceState was queued or overwritten while the document was still loading,
            // retry clearing the stuck hash once loading settles without re-opening the external link.
            val clearScript = settingsWebViewHostOpenExternalTakenScript(webUrl, hostOpenExternalDeduper.activePreviousHash)
            if (clearScript.isNotEmpty()) controller.evaluateJavaScript(clearScript)
        }
    }

    // The page's session goes in at document start (injectedJavaScript), so it cannot load before
    // the session is known (it would open signed out). The load starts as soon as it is. One load
    // line for both (the page scaffold's, when there is one): it stays up across the swap.
    RaftWebPageLoadLineHost(Modifier.fillMaxSize()) {
        if (session == null) {
            SettingsWebViewLoadingPlaceholder()
        } else {
            SettingsWebViewContent(
                url = webUrl,
                modifier = modifier,
                diagnosticsName = "settings_${spec.surface.diagnosticsName}",
                allowedNavigationSchemes = spec.allowedNavigationSchemes,
                mainFrameOrigin = mainFrameOrigin,
                audioCaptureAllowedOrigin = audioCaptureAllowedOrigin,
                frameHosts = spec.frameHosts,
                allowNavigation = spec.allowNavigation,
                hostEventsEnabled = spec.hostEventsEnabled,
                bottomContentPadding = spec.bottomContentPadding,
                ephemeral = spec.ephemeral,
                safeAreaPolicy = spec.safeAreaPolicy,
                injectedJavaScript = injectedJavaScript,
                controller = controller,
                // Key the WebView on both auth binding generation and selected server id so a page
                // kept on screen across a server switch reloads cleanly even if its URL has no
                // server slug or hostAuthBinding was temporarily null (#247).
                generationKey = hostAuthBinding?.webViewGeneration to session.currentServerId,
                onLoadCommit = onLoadCommit,
                onLoadSuccess = onLoadSuccess,
                onUrlChange = { changedUrl ->
                    handleHostOpenExternal(changedUrl)
                    onUrlChange(changedUrl)
                },
                filterStaleUrlCallbacks = true,
                onLoadFailure = onLoadFailure,
                onNavigationBlocked = { blockedUrl ->
                    val target = settingsWebViewBlockedNavigationUrlOrNull(blockedUrl)
                    if (target != null) {
                        val loggedUrl =
                            if (spec.surface == SettingsWebViewSurface.WebPage) raftOwnWebUrlForLog(target) else raftWebViewUrlForLog(target)
                        currentLogger(
                            "settings_${spec.surface.diagnosticsName}_navigation_blocked " +
                                "action=open url=$loggedUrl"
                        )
                        currentOpenBlockedNavigation(target)
                    } else {
                        currentLogger(
                            "settings_${spec.surface.diagnosticsName}_navigation_blocked " +
                                "action=ignored scheme=${settingsWebViewSchemeForLog(blockedUrl)}"
                        )
                    }
                },
                onNavigationStateChange = { update ->
                    if (update.state.url.isNotBlank()) {
                        handleHostOpenExternal(
                            candidateUrl = update.state.url,
                            retryClearWhenSettled = !update.state.isLoading,
                        )
                    }
                    onNavigationStateChange(update)
                },
                onHostMessage = onHostMessage,
                onDocumentReadyChange = { documentReady = it },
                routesMainFrameNavigation = routesMainFrameNavigation,
                onDownloadRequested = onDownloadRequested,
            )
        }
    }
    if (session == null) return

    SettingsWebViewAccessTokenSyncEffect(
        snapshot = authSnapshot,
        documentReady = documentReady,
        controller = controller,
        binding = hostAuthBinding,
        surface = spec.surface,
        logger = accessTokenSyncLogger,
        refresher = accessTokenRefresher,
        visible = accessTokenRefreshVisible,
        webOrigin = webUrl,
    )
}

/**
 * The only production WebView renderer used by standalone Settings surfaces.
 *
 * It owns the measured native-view attach gate, the top progress bar, the commit-ready
 * transition, failure/retry state, and navigation callbacks. Surface pages may provide
 * identity/configuration, but cannot change this first-frame sequence.
 *
 * The WebView is shown as soon as it is attached (no cover until the page commits): a page paints
 * progressively, as in the system browser, under a progress bar while it loads.
 *
 * Every attempt is guarded by a [RaftWebViewLoadWatchdog] (dm #102): a page that is not ready
 * [stallTimeoutMs] after it started, or whose web content process died before it was, is replaced
 * by the error state; its WebView is dropped, and Retry builds a new one (new timer).
 */
/**
 * Resolves the container-owned safe-area policy for standalone Settings web surfaces
 * (`SettingsStandaloneWebViewHost` and `ReleaseNotesPage`) rendered below a native top header.
 *
 * - Docked phone bottom tab (`phoneTabRoot == true` and no floating-bar overlay inset):
 *   `RaftAppShellSurface` already reserves the docked bar below this page while the keyboard is
 *   closed, so bottom system-bar padding stays off while IME lifting remains enabled.
 * - Floating overlay phone tab (`phoneTabWebViewBottomInset > 0`): reserves `bottomSafeArea +
 *   phoneTabWebViewBottomInset` inside the container's auto-colored backdrop while the keyboard is
 *   closed and lifts cleanly above IME when open without stacking both.
 * - Pushed page / wide detail pane: reserves bottom safe area, horizontal cutouts, and IME.
 */
internal fun settingsWebViewSafeAreaPolicy(
    phoneTabRoot: Boolean,
    phoneTabWebViewBottomInset: Dp?,
    bottomContentPadding: Dp = 0.dp,
): WebContainerSafeAreaPolicy {
    val extraFromTabBar = phoneTabWebViewBottomInset?.value?.takeIf { it.isFinite() && it > 0f } ?: 0f
    val extraFromSpec = bottomContentPadding.value.takeIf { it.isFinite() && it > 0f } ?: 0f
    val dockedPhoneTab = phoneTabRoot && extraFromTabBar <= 0f
    return WebContainerSafeAreaPolicy(
        applyTop = false,
        applyBottom = !dockedPhoneTab,
        applyHorizontal = true,
        applyIme = true,
        extraBottomDp = extraFromTabBar + extraFromSpec,
        colorMode = WebContainerSafeAreaColorMode.AutoFromPage,
    )
}

@Composable
internal fun SettingsWebViewContent(
    url: String,
    modifier: Modifier = Modifier,
    /** Fixed page name for the load diagnostics (`settings_billing`, `release_notes`, ...). */
    diagnosticsName: String = "settings_webview",
    stallTimeoutMs: Long = RAFT_WEB_VIEW_LOAD_STALL_TIMEOUT_MS,
    hostEventsEnabled: Boolean = false,
    allowedNavigationSchemes: Set<String> = setOf("http", "https"),
    mainFrameOrigin: String? = null,
    audioCaptureAllowedOrigin: String? = null,
    frameHosts: Set<String> = emptySet(),
    allowNavigation: Boolean = true,
    bottomContentPadding: Dp = 0.dp,
    ephemeral: Boolean = raftPlatformUsesEphemeralAuthWebView(),
    injectedJavaScript: String = "",
    controller: RaftWebViewController = rememberRaftWebViewController(),
    generationKey: Any? = null,
    backgroundColor: Color = RaftTheme.colors.layerCanvas,
    persistBackgroundAfterPaint: Boolean = false,
    androidInsetMode: WebContainerAndroidInsetMode = WebContainerAndroidInsetMode.HostHandled,
    safeAreaPolicy: WebContainerSafeAreaPolicy? = null,
    onLoadCommit: () -> Unit = {},
    onLoadSuccess: () -> Unit = {},
    onUrlChange: (String) -> Unit = {},
    filterStaleUrlCallbacks: Boolean = false,
    onLoadFailure: (String) -> Unit = {},
    onNavigationBlocked: (String) -> Unit = {},
    onNavigationStateChange: (SettingsWebViewNavigationUpdate) -> Unit = {},
    onHostMessage: (String, JSONObject) -> Unit = { _, _ -> },
    onWebViewInvalidated: () -> Unit = {},
    onDocumentReadyChange: (Boolean) -> Unit = {},
    routesMainFrameNavigation: ((String) -> Boolean)? = null,
    onDownloadRequested: ((RaftWebViewDownload) -> Unit)? = null,
) {
    var reloadKey by remember(url, generationKey) { mutableStateOf(0) }
    /** The document committed (first content on its way); gates [documentReady], not visibility. */
    var committed by remember(url, generationKey, reloadKey) { mutableStateOf(false) }
    var loadError by remember(url, generationKey, reloadKey) { mutableStateOf<String?>(null) }
    var navigationState by
        remember(url, generationKey, reloadKey) {
            mutableStateOf(RaftWebViewNavigationState(url = url, isLoading = true))
        }
    // The WebView attaches once this frame has been measured at a real place: a native view
    // attached before layout would draw over the page header for a frame (task #227). Once
    // measured, keep the attach gate open across URL / generation / retry swaps at identical
    // bounds so switching servers never drops the WebView waiting for a relayout (#247).
    var webViewAttachReady by remember { mutableStateOf(false) }
    val navigationAuthority = remember { SettingsWebViewNavigationAuthority() }
    val loadWatchdog =
        remember(url, generationKey, reloadKey) {
            RaftWebViewLoadWatchdog(page = diagnosticsName, url = url, retry = reloadKey, stallTimeoutMs = stallTimeoutMs)
        }
    val documentReady = committed && !navigationState.isLoading && navigationState.progress >= 100
    val phoneTabRoot = LocalRaftPhoneTabRoot.current
    val phoneTabWebViewBottomInset = LocalRaftPhoneTabRootWebViewBottomInset.current
    val effectiveSafeAreaPolicy =
        safeAreaPolicy
            ?: settingsWebViewSafeAreaPolicy(
                phoneTabRoot = phoneTabRoot,
                phoneTabWebViewBottomInset = phoneTabWebViewBottomInset,
                bottomContentPadding = bottomContentPadding,
            )

    LaunchedEffect(documentReady) { onDocumentReadyChange(documentReady) }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(backgroundColor)
                .onGloballyPositioned { coordinates ->
                    // Once attached, the WebView stays (a later re-layout must not drop it).
                    if (!webViewAttachReady &&
                        settingsWebViewFrameIsReady(
                            positionY = coordinates.positionInRoot().y,
                            width = coordinates.size.width,
                            height = coordinates.size.height,
                        )
                    ) {
                        webViewAttachReady = true
                    }
                },
    ) {
        // A stalled or crashed attempt's WebView goes (its timer and probe with it): Retry builds a new one.
        if (webViewAttachReady && !loadWatchdog.showsError) {
            key(generationKey, reloadKey, url) {
                val navigationOwner = remember { navigationAuthority.acquire() }
                DisposableEffect(navigationOwner) {
                    onDispose {
                        navigationAuthority.release(navigationOwner)
                        onWebViewInvalidated()
                    }
                }
                RaftWebView(
                    url = url,
                    modifier = Modifier.fillMaxSize(),
                    allowNavigation = allowNavigation,
                    allowedNavigationSchemes = allowedNavigationSchemes,
                    mainFrameOrigin = mainFrameOrigin,
                    audioCaptureAllowedOrigin = audioCaptureAllowedOrigin,
                    frameHosts = frameHosts,
                    domStorageEnabled = true,
                    cacheEnabled = true,
                    ephemeral = ephemeral,
                    injectedJavaScript = injectedJavaScript,
                    hostEventsEnabled = hostEventsEnabled,
                    controller = controller,
                    loadWatchdog = loadWatchdog,
                    backgroundArgb = backgroundColor.toArgb(),
                    persistBackgroundAfterPaint = persistBackgroundAfterPaint,
                    androidInsetMode = androidInsetMode,
                    safeAreaPolicy = effectiveSafeAreaPolicy,
                    diagnosticsSurface =
                        if (diagnosticsName == SETTINGS_WEB_PAGE_DIAGNOSTICS_NAME) {
                            SETTINGS_WEB_PAGE_DIAGNOSTICS_NAME
                        } else {
                            "settings_web_view"
                        },
                    onLoadCommit = {
                        loadError = null
                        committed = true
                        onLoadCommit()
                    },
                    onLoadSuccess = {
                        loadError = null
                        committed = true
                        onLoadSuccess()
                    },
                    onUrlChange = { changedUrl ->
                        if (!filterStaleUrlCallbacks || navigationAuthority.accepts(navigationOwner)) onUrlChange(changedUrl)
                    },
                    onLoadFailure = { reason ->
                        if (navigationAuthority.accepts(navigationOwner)) {
                            committed = false
                            loadError = reason
                            onWebViewInvalidated()
                            onLoadFailure(reason)
                        }
                    },
                    onNavigationBlocked = { blockedUrl ->
                        if (navigationAuthority.accepts(navigationOwner)) onNavigationBlocked(blockedUrl)
                    },
                    onDownloadRequested =
                        onDownloadRequested?.let { handler ->
                            { download ->
                                if (navigationAuthority.accepts(navigationOwner)) handler(download)
                            }
                        },
                    onHostMessage = { kind, payload ->
                        if (navigationAuthority.accepts(navigationOwner)) {
                            // The page's own bridge `ready` is a ready signal too.
                            if (kind == "ready") loadWatchdog.onPageReadyMessage()
                            onHostMessage(kind, payload)
                        }
                    },
                    routesMainFrameNavigation = routesMainFrameNavigation,
                    onNavigationStateChange = { state ->
                        if (navigationAuthority.accepts(navigationOwner)) {
                            if (state.isLoading && !navigationState.isLoading) onWebViewInvalidated()
                            navigationState = state
                            onNavigationStateChange(
                                SettingsWebViewNavigationUpdate(
                                    owner = navigationOwner,
                                    state = state,
                                ),
                            )
                        }
                    },
                )
            }
        }
        val presentation =
            settingsWebViewPresentation(
                committed = committed,
                isLoading = navigationState.isLoading,
                hasLoadError = loadError != null || loadWatchdog.showsError,
            )
        if (presentation == SettingsWebViewPresentation.Error) {
            SettingsWebViewErrorContent(
                actionLabel = stringResource(Res.string.common_retry),
                actionIcon = RaftLucideIconName.RefreshCw,
                body = settingsWebViewErrorBody(loadWatchdog.state.phase),
                onAction = { reloadKey += 1 },
                backgroundColor = backgroundColor,
                applyTopSafeArea = effectiveSafeAreaPolicy.applyTop,
                applyBottomSafeArea = effectiveSafeAreaPolicy.applyBottom,
                extraBottomPadding = effectiveSafeAreaPolicy.extraBottomDp.dp,
            )
        }
        // Always composed: the line plays its own end when the load finishes, and goes at once
        // when it fails. Drawn by the host around this page when there is one, else here.
        val loadLineState =
            raftWebPageLoadState(
                isLoading = presentation == SettingsWebViewPresentation.Loading,
                progress = navigationState.progress,
                failed = presentation == SettingsWebViewPresentation.Error,
                loadGeneration = navigationState.loadGeneration,
            )
        if (effectiveSafeAreaPolicy.applyTop && LocalRaftWebPageLoadLineHost.current == null) {
            Box(Modifier.fillMaxWidth().padding(top = raftPageWindowTopSafeAreaPadding())) {
                RaftWebPageLoadLine(loadLineState)
            }
        } else {
            RaftWebPageLoadLine(loadLineState)
        }
    }
}

/** A plain canvas, for a non-web wait (server setup admission). Web pages use [SettingsWebViewLoadingPlaceholder]. */
@Composable
internal fun SettingsWebViewLoadingCover(
    backgroundColor: Color = RaftTheme.colors.layerCanvas,
    claimStatusBarBackdrop: Boolean = false,
) {
    if (claimStatusBarBackdrop) {
        RaftStatusBarBackdropClaim(backgroundColor, enabled = raftPageWindowTopSafeAreaPadding() > 0.dp)
    }
    Box(modifier = Modifier.fillMaxSize().background(backgroundColor))
}

/**
 * A web page that cannot start its load yet (its session or URL is not known): canvas, and the load
 * line resting with no progress. Inside a [RaftWebPageLoadLineHost] the line is the host's, so it
 * stays up when the page takes this placeholder's place.
 */
@Composable
internal fun SettingsWebViewLoadingPlaceholder() {
    Box(modifier = Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        RaftWebPageLoadLine(RaftPageLoadState.Loading())
    }
}

/**
 * The one load line of a web page host: what the pieces under a [RaftWebPageLoadLineHost] report
 * with [RaftWebPageLoadLine]. The piece that entered last speaks (a page that took its
 * placeholder's place); with none, there is no load.
 */
@Stable
internal class RaftWebPageLoadLineHostState {
    private val reports = mutableStateListOf<RaftWebPageLoadLineReport>()

    val state: RaftPageLoadState
        get() = reports.lastOrNull()?.state ?: RaftPageLoadState.Idle

    fun add(report: RaftWebPageLoadLineReport) {
        if (report !in reports) reports += report
    }

    fun remove(report: RaftWebPageLoadLineReport) {
        reports -= report
    }
}

/** One piece's word on the load, under a [RaftWebPageLoadLineHost]. */
@Stable
internal class RaftWebPageLoadLineReport(state: RaftPageLoadState) {
    var state: RaftPageLoadState by mutableStateOf(state)
}

internal val LocalRaftWebPageLoadLineHost = compositionLocalOf<RaftWebPageLoadLineHostState?> { null }

/**
 * The container in which a web page's placeholder gives way to the page: a Box with one load line
 * over its [content], on its top edge. The line belongs to the container, not to the placeholder
 * or the page, so it stays composed while one replaces the other and goes on from where it was.
 * Inside another host this is a plain Box: the outer host keeps the line.
 */
@Composable
internal fun RaftWebPageLoadLineHost(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    if (LocalRaftWebPageLoadLineHost.current != null) {
        Box(modifier, content = content)
        return
    }
    val host = remember { RaftWebPageLoadLineHostState() }
    Box(modifier) {
        CompositionLocalProvider(LocalRaftWebPageLoadLineHost provides host) { content() }
        RaftWebPageLoadingBar(host.state)
    }
}

/**
 * Reports [state] as the load of the in-app web page this is part of. Under a
 * [RaftWebPageLoadLineHost] the host draws the line (and this takes no room); with no host the
 * line is drawn here, on the top edge of the parent.
 */
@Composable
internal fun RaftWebPageLoadLine(state: RaftPageLoadState) {
    val host = LocalRaftWebPageLoadLineHost.current
    if (host == null) {
        RaftWebPageLoadingBar(state)
        return
    }
    val report = remember(host) { RaftWebPageLoadLineReport(state) }
    SideEffect { if (report.state != state) report.state = state }
    DisposableEffect(host, report) {
        host.add(report)
        onDispose { host.remove(report) }
    }
}

/**
 * The load line on the top edge of an in-app web page ([RaftPageLoadingBar]: flat, square ends,
 * from the start edge). Keep it composed for as long as the page is and report the load with
 * [raftWebPageLoadState]: the line waits before it first shows, follows the page's progress, runs
 * to the end and fades out when the load finishes, and goes at once when it fails. A page whose
 * placeholder and content swap uses [RaftWebPageLoadLineHost] and [RaftWebPageLoadLine] instead.
 */
@Composable
internal fun RaftWebPageLoadingBar(
    state: RaftPageLoadState,
    modifier: Modifier = Modifier,
    appearDelayMillis: Int = RaftPageLoadingBarAppearDelayMillis,
) {
    RaftPageLoadingBar(
        state = state,
        modifier = modifier.testTag(RAFT_WEB_PAGE_LOADING_BAR_TAG),
        contentDescription = stringResource(Res.string.common_loading),
        appearDelayMillis = appearDelayMillis,
    )
}

/**
 * What a web view's navigation state means for the load line. [progress] is the engine's 0..100,
 * [loadGeneration] the web view's count of main-frame loads started
 * ([RaftWebViewNavigationState.loadGeneration]).
 *
 * - [failed] (the page shows its error state): [RaftPageLoadState.Failed].
 * - [isLoading]: [RaftPageLoadState.Loading] with the progress (none while the engine reports 0)
 *   and [loadGeneration] as the load's name: when the web view starts another load, the line
 *   starts again. That is the host's own signal, the same on every platform; nothing is read
 *   into the progress going down.
 * - Not loading at 100: [RaftPageLoadState.Finished]. Android and iOS set 100 only when the
 *   load finished (`onPageFinished`, `didFinish`).
 * - Not loading short of 100: the load was stopped, or it failed and the failure callback has
 *   not arrived yet (the engines report "not loading" first). These cannot be told apart from
 *   the state, so the line goes at once ([RaftPageLoadState.Idle]) instead of running to the end.
 */
internal fun raftWebPageLoadState(
    isLoading: Boolean,
    progress: Int,
    failed: Boolean,
    loadGeneration: Int = 0,
): RaftPageLoadState =
    when {
        failed -> RaftPageLoadState.Failed
        isLoading ->
            RaftPageLoadState.Loading(
                progress = progress.takeIf { it > 0 }?.let { it.coerceAtMost(100) / 100f },
                load = loadGeneration,
            )
        progress >= 100 -> RaftPageLoadState.Finished
        else -> RaftPageLoadState.Idle
    }

internal const val RAFT_WEB_PAGE_LOADING_BAR_TAG = "raft_web_page_loading_bar"

@Composable
internal fun SettingsWebViewErrorContent(
    actionLabel: String,
    actionIcon: RaftLucideIconName,
    onAction: () -> Unit,
    body: String = stringResource(Res.string.settings_webview_error_body),
    backgroundColor: Color = RaftTheme.colors.layerCanvas,
    applyTopSafeArea: Boolean = false,
    applyBottomSafeArea: Boolean = false,
    extraBottomPadding: Dp = 0.dp,
) {
    val topSafeArea = if (applyTopSafeArea) raftPageWindowTopSafeAreaPadding() else 0.dp
    val bottomSafeArea = if (applyBottomSafeArea) raftBottomSafeAreaPadding() else 0.dp
    if (applyTopSafeArea) {
        RaftStatusBarBackdropClaim(backgroundColor, enabled = topSafeArea > 0.dp)
    }
    build.raft.app.components.RaftDesignSystemTheme {
        build.raft.designsystem.components.RaftEmptyState(
            title = stringResource(Res.string.settings_webview_error_title),
            description = body,
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(backgroundColor)
                    .raftSafeAreaHorizontalPadding()
                    .padding(
                        top = topSafeArea,
                        bottom = bottomSafeArea + extraBottomPadding.coerceAtLeast(0.dp),
                    ),
            icon = { RaftSlotIcon(RaftLucideIconName.TriangleAlert) },
            actions = {
                RaftButton(
                    text = actionLabel,
                    onClick = onAction,
                    variant = build.raft.designsystem.components.RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftSlotIcon(actionIcon) },
                )
            },
        )
    }
}

/** The error state's line: a crashed page says so; a stalled or failed load keeps the connection hint. */
@Composable
internal fun settingsWebViewErrorBody(phase: RaftWebViewLoadPhase): String =
    if (phase == RaftWebViewLoadPhase.ProcessGone) {
        stringResource(Res.string.settings_webview_crash_body)
    } else {
        stringResource(Res.string.settings_webview_error_body)
    }

internal fun settingsWebViewFrameIsReady(
    positionY: Float,
    width: Int,
    height: Int,
): Boolean = positionY.isFinite() && positionY >= 0f && width > 0 && height > 0

private const val SETTINGS_WEB_VIEW_HEADER_SETTLE_FRAMES = 1
internal const val SETTINGS_WEB_VIEW_HEADER_Z_INDEX = 1f
internal const val SETTINGS_WEB_VIEW_BODY_Z_INDEX = 0f

/** The in-app language's tag for a Settings web page's `lang` query (the default when unreadable). */
internal fun readStandaloneSettingsLocaleTag(): String =
    try {
        KeyValueLocalePreferenceStore(raftSharedPreferenceStore()).readLocaleSync().languageTag
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (_: Throwable) {
        AppLocale.Default.languageTag
    }

internal fun settingsWebViewAuthEventSource(
    shellAuthStore: RaftAuthSessionStore,
    fallbackProcessAuthEvents: RaftAuthSessionEventSource,
): RaftAuthSessionEventSource = (shellAuthStore as? RaftAuthSessionEventSource) ?: fallbackProcessAuthEvents

internal fun standaloneSettingsServerSlug(session: StoredAuthSession?): String? =
    session?.selectedServerSlug
        ?: session?.servers?.firstOrNull { it.id == session.currentServerId }?.slug
        ?: session?.servers?.firstOrNull()?.slug

internal fun standaloneSettingsWebViewInjectedJavaScript(
    session: StoredAuthSession?,
    hostBinding: SettingsWebViewHostAuthBinding?,
    surface: SettingsWebViewSurface,
    webOrigin: String,
): String {
    val writes = settingsWebViewAuthStorageJavaScript(session, hostBinding)
    return settingsWebViewGuardedAuthJavaScript(
        webOrigin = webOrigin,
        body = "$writes;",
        errorTag = "slock_mobile_${surface.diagnosticsName}_injected_js_error",
    )
}

/**
 * Resolves the Android and iOS WebView own-origin audio-capture allowlist for standalone Settings
 * web surfaces (`#proj-workspace:#463`, `#wg-mobile-sync:#362`): admitted strictly when
 * [lockToWebOrigin] is enabled AND [mainFrameOrigin] matches Raft's explicitly configured
 * [webBaseUrl] origin (never an unlocked surface, never a non-Raft host such as Hands Release
 * Notes, and never an Artifact content host).
 */
internal fun settingsWebViewAudioCaptureAllowedOrigin(
    lockToWebOrigin: Boolean,
    mainFrameOrigin: String?,
    webBaseUrl: String?,
): String? {
    if (!lockToWebOrigin) return null
    val locked = mainFrameOrigin?.let(::raftWebOriginOf) ?: return null
    val ownRaftOrigin =
        webBaseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let(::raftWebOriginOf)
            ?: return null
    if (locked != ownRaftOrigin) return null
    val host = locked.substringAfter("://").substringBefore(':').lowercase().trimEnd('.')
    if (isArtifactContentHost(host)) return null
    return locked
}
