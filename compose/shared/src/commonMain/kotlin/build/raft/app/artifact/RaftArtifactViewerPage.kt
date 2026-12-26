package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import build.raft.webcontainer.WebContainerAndroidInsetMode
import build.raft.app.base.BridgeModule
import build.raft.app.base.Utils
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.ui.raftImeBottomPx
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Page
import build.raft.app.compat.pager.Pager
import build.raft.app.RaftWebViewDownloadToastStrings
import build.raft.app.raftSaveWebViewDownloadWithOpenToast
import build.raft.app.raftWebViewDownloadCacheId
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.ArtifactViewerDesktopModePreferenceRepository
import build.raft.app.data.ARTIFACT_CONTENT_DOMAIN
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.artifactIdOrNull
import build.raft.app.data.ArtifactSummaryAnswer
import build.raft.app.data.answersFor
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.resources.*
import build.raft.app.settings.ProcessSettingsWebViewTokenClock
import build.raft.app.settings.SettingsWebViewAccessTokenRefresher
import build.raft.app.settings.SettingsWebViewAccessTokenSyncEffect
import build.raft.app.settings.SettingsWebViewErrorContent
import build.raft.app.settings.SettingsWebViewHostAuthBinding
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.settings.openRaftOwnWebPage
import build.raft.app.settings.openSettingsBillingPage
import build.raft.app.settings.raftUrlIsAppStoreRestrictedPurchaseUrl
import build.raft.app.settings.raftUrlIsOwnBillingPath
import build.raft.app.settings.rememberRaftPagerAppeared
import build.raft.app.settings.rememberSettingsWebViewAuthSnapshot
import build.raft.app.settings.rememberSettingsWebViewHostAuthBinding
import build.raft.app.settings.settingsWebViewAuthStorageJavaScript
import build.raft.app.settings.settingsWebViewErrorBody
import build.raft.app.settings.standaloneSettingsWebBaseUrl
import build.raft.app.shell.authenticatedRouteOwnerOrNull
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.raftShellStoreScope
import build.raft.app.thread.RaftArtifactLinkInbox
import build.raft.app.thread.RaftMessageLinkIngress
import build.raft.app.thread.openTarget
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.app.shell.RaftArtifactExpandControl
import build.raft.designsystem.components.RaftPaneGridExpandControl
import build.raft.designsystem.gesture.RaftTakeBackSwipe
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val RAFT_ARTIFACT_VIEWER_PAGE = "compose_artifact_viewer"
internal const val RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_KEY = "slockArtifactStandaloneWindow"
private const val VIEWER_ARTIFACT_ID = "artifactId"
private const val VIEWER_VERSION = "artifactVersion"
private const val VIEWER_CONVERSATION_ID = "conversationId"
private const val VIEWER_ARTIFACT_TITLE = "artifactTitle"
private const val VIEWER_OPENING_PANEL = "openingPanel"
private const val VIEWER_OPENING_COMMENT_ID = "openingCommentId"

@Page(RAFT_ARTIFACT_VIEWER_PAGE, supportInLocal = true)
internal class ComposeRaftArtifactViewerPage : AuthenticatedProductPager(AuthenticatedProductRoute.ArtifactViewer) {
    override fun willInit() {
        super.willInit()
        setAuthenticatedContent { RaftArtifactViewerScreen() }
    }
}

/**
 * Identity only (the Route / PageData rule): the Artifact, its pinned version and the conversation
 * it was opened from (`hostConversation`, [raftArtifactViewerHostConversationOrNull]; absent: none).
 * The header the page paints at once comes from [RaftArtifactViewerMemory], where the opener put its
 * card, read only in the same scope.
 */
internal fun raftArtifactViewerPageData(
    target: ArtifactLinkTarget,
    conversationId: String? = null,
    opening: RaftArtifactViewerOpening? = null,
): JSONObject =
    JSONObject().apply {
        put("pageName", RAFT_ARTIFACT_VIEWER_PAGE)
        put(VIEWER_ARTIFACT_ID, target.id)
        target.version?.let { put(VIEWER_VERSION, it) }
        raftArtifactViewerHostConversationOrNull(conversationId)?.let { put(VIEWER_CONVERSATION_ID, it) }
        opening.normalizedOrNull()?.let { clean ->
            clean.panel?.let { put(VIEWER_OPENING_PANEL, it) }
            clean.commentId?.let { put(VIEWER_OPENING_COMMENT_ID, it) }
        }
    }

/** The conversation the viewer was opened from ([raftArtifactViewerPageData]); null: none. */
internal fun JSONObject.raftArtifactViewerConversationOrNull(): String? =
    raftArtifactViewerHostConversationOrNull(optString(VIEWER_CONVERSATION_ID))

/** Optional initial panel/comment opening from [raftArtifactViewerPageData]; null: default view. */
internal fun JSONObject.raftArtifactViewerOpeningOrNull(): RaftArtifactViewerOpening? =
    RaftArtifactViewerOpening(
        panel = optString(VIEWER_OPENING_PANEL),
        commentId = optString(VIEWER_OPENING_COMMENT_ID),
    ).normalizedOrNull()

/** True when this viewer is the root of an independent iPadOS Artifact `UIWindowScene` (`#proj-mobile:#742`). */
internal fun JSONObject.raftArtifactViewerIsStandaloneWindow(): Boolean =
    optBoolean(RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_KEY, false)

/** Optional initial title carried by a standalone Artifact window's launch/restoration payload. */
internal fun JSONObject.raftArtifactViewerInitialTitleOrNull(): String? =
    optString(VIEWER_ARTIFACT_TITLE).trim().takeIf { it.isNotEmpty() }

internal fun JSONObject.raftArtifactViewerTargetOrNull(): ArtifactLinkTarget? {
    // `pt_…` or a short id, as the link wrote it.
    val id = artifactIdOrNull(optString(VIEWER_ARTIFACT_ID).trim()) ?: return null
    val version = optInt(VIEWER_VERSION, 0).takeIf { it > 0 }
    return ArtifactLinkTarget(id, version)
}

/** What a viewer page's (or a prewarm's) WebView is configured with. */
internal fun raftArtifactViewerWebViewConfig(
    url: String,
    scope: RaftArtifactViewerScope,
    injectedJavaScript: String,
    /** Desktop Mode: the page laid out at a desktop width and fitted ([raftArtifactViewerInjectedScript]). */
    desktopMode: Boolean = false,
    backgroundArgb: Int = 0,
    persistBackgroundAfterPaint: Boolean = true,
    androidInsetMode: WebContainerAndroidInsetMode = WebContainerAndroidInsetMode.HostHandled,
    keepAliveKeyOverride: String? = null,
    /** [raftArtifactViewerHostCapabilities]: empty (no bridge) unless on a phone. */
    hostCapabilities: List<String> = emptyList(),
): RaftWebViewConfig =
    RaftWebViewConfig(
        url = url,
        allowScripts = true,
        allowNavigation = true,
        domStorageEnabled = true,
        useWideViewPort = desktopMode,
        cacheEnabled = true,
        ephemeral = raftPlatformUsesEphemeralAuthWebView(),
        injectedJavaScript = injectedJavaScript,
        allowedNavigationSchemes = setOf("http", "https"),
        // Rule 3: no bridge into the app for the content frame (agent-made content), ever. The one
        // exception (#proj-workspace:#512): on a phone the top-level Raft web page (web origin,
        // main frame only) gets `RaftHost` advertising only `viewport:orientation` and
        // `navigation:back-intercept`, and the viewer
        // drops every other kind it might post (RAFT_ARTIFACT_VIEWER_ACCEPTED_HOST_KINDS). Tablets
        // and desktop: no bridge at all.
        hostEventsEnabled = raftArtifactViewerHostEventsEnabled(hostCapabilities),
        hostCapabilities = hostCapabilities,
        // Rule 2: top-level documents stay on the web origin.
        mainFrameOrigin = scope.webOrigin,
        frameHosts = setOf(ARTIFACT_CONTENT_DOMAIN),
        keepAliveKey = keepAliveKeyOverride ?: scope.keepAliveKey,
        backgroundArgb = backgroundArgb,
        persistBackgroundAfterPaint = persistBackgroundAfterPaint,
        androidInsetMode = androidInsetMode,
        diagnosticsSurface = RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE,
        // #proj-workspace:#360: pinch-to-zoom stays available outside Desktop Mode too.
        allowPinchZoom = true,
        // #proj-workspace:#463: own-origin microphone capture for Artifact comment voice dictation.
        audioCaptureAllowedOrigin = scope.webOrigin,
    )

/** [RaftWebViewConfig.diagnosticsSurface] of the Artifact viewer (its prewarmed view too). */
internal const val RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE = "artifact_viewer"

/** The session writes (rule 1: guarded to a top-level document of the web origin). */
internal fun raftArtifactViewerSessionScript(
    scope: RaftArtifactViewerScope,
    session: StoredAuthSession?,
    binding: SettingsWebViewHostAuthBinding?,
    includeLastServerSlug: Boolean = true,
): String =
    raftArtifactViewerGuardedScript(
        scope.webOrigin,
        settingsWebViewAuthStorageJavaScript(session, binding, includeLastServerSlug = includeLastServerSlug),
    )

/** The viewer's shell context from any page: stores, scope, environment. */
private class RaftArtifactViewerHost(
    val pager: Pager,
    val bridge: BridgeModule,
    val sharedStores: RaftSharedStoreProvider,
    val storeScope: RaftShellStoreScope,
    /** [LocalRaftArtifactOpenStoreScope]: the scope the viewer page is opened with, if given. */
    val openStoreScope: RaftShellStoreScope? = null,
) {
    val webBaseUrl: String get() = build.raft.app.sharedSettingsResolvedWebBaseUrl(standaloneSettingsWebBaseUrl(sharedStores.apiEnvironmentStore))

    fun scope(): RaftArtifactViewerScope? =
        RaftArtifactViewerScope.of(webBaseUrl, sharedStores.currentAuthenticatedRouteOwner(storeScope))

    /**
     * Lock-free, zero-I/O in-memory session matching [scope] for Frame-1 composition so a warm
     * parked Artifact WebView attaches immediately without a 1-frame empty-session splash flash.
     */
    fun inMemorySessionForScope(scope: RaftArtifactViewerScope): StoredAuthSession? {
        val raw = runCatching { sharedStores.authStore.readInMemorySessionSnapshot()?.session }.getOrNull() ?: return null
        if (raw.user.id.trim() != scope.accountId) return null
        if (raw.currentServerId?.trim() == scope.serverId) return raw
        val server = raw.servers.firstOrNull { it.id.trim() == scope.serverId } ?: return null
        return raw.copy(selectedServerId = server.id, selectedServerSlug = server.slug)
    }
}

/**
 * The shell scope an opener here opens the viewer with, for a surface whose page data carries none.
 * An app-shell tab (Activity) is composed in a child page whose data is only its tab, and the
 * Compose 版 shell page has none either: [openRaftPage] rejected the viewer there
 * (`missing_source_scope`) and the Artifact opened in the browser instead.
 */
internal val LocalRaftArtifactOpenStoreScope = compositionLocalOf<RaftShellStoreScope?> { null }

/**
 * The conversation an Artifact opened here is opened from (`hostConversation`,
 * [RAFT_ARTIFACT_VIEWER_HOST_CONVERSATION_PARAM]): a conversation page provides it (ThreadPage: the
 * channel or DM; for a thread, the channel it belongs to). Null elsewhere (a task conversation, whose
 * web dialog records nothing; Artifacts home, Activity, links from outside the app).
 */
internal val LocalRaftArtifactOpenConversation = compositionLocalOf<String?> { null }

/**
 * True for the viewer in the wide layout's Artifact column (#189 step 4, RaftWidePanes.kt `RaftArtifactColumnCell`):
 * the column owns Back (its own handler, on only while the column is on screen), the bar is drawn as on the window
 * page but without touching the window's top ([RaftArtifactViewerFrame] `inColumn`), the page is told the shell's
 * head height so its own bar lines up with the conversation's head (`hostHead`, [raftArtifactViewerHostHeadHere]), and
 * an Artifact the page navigates to opens in the same column.
 */
internal val LocalRaftArtifactViewerInColumn = compositionLocalOf { false }

/**
 * The width the Artifact column lays its page out at (#189 step 6; its content keeps 480 and clips below that), in
 * dp; null outside a column. Desktop Mode is offered by it there, not by the window's.
 */
internal val LocalRaftArtifactViewerColumnWidthDp = compositionLocalOf<Float?> { null }

/**
 * The Expand / Restore control for the Artifact viewer in a wide pane (in-window full screen inside
 * the shell, or the row's `RaftPaneGridExpand` outside one); null on a standalone phone page. The
 * page draws it after its ⋯ (`#host=row-expand`), told its state by `hostExpanded`
 * ([raftArtifactViewerHostExpanded]).
 */
internal val LocalRaftArtifactColumnExpand = compositionLocalOf<RaftArtifactExpandControl?> { null }

/**
 * `hostExpanded` for [control] ([LocalRaftArtifactColumnExpand]): on while expanded / full screen,
 * off while offered and not expanded, null (absent: the page draws none) elsewhere.
 */
internal fun raftArtifactViewerHostExpanded(control: RaftArtifactExpandControl?): Boolean? =
    control?.takeIf { it.shown }?.pressed

/**
 * `hostExpanded` for a pane-grid [RaftPaneGridExpandControl]: kept alongside the
 * [RaftArtifactExpandControl] overload for row-plan contract tests (non-null so `null` resolves
 * unambiguously to the [RaftArtifactExpandControl] overload).
 */
internal fun raftArtifactViewerHostExpanded(control: RaftPaneGridExpandControl): Boolean? =
    control.takeIf { it.shown }?.pressed

/**
 * True where an Artifact opened here opens in a wide split viewer pane: a conversation, its thread
 * and the columns beside them (`RaftWorkspaceDetailGrid`, wide), wide Artifacts home
 * (`ArtifactsHomeSplitLayout`), or wide Activity (`ActivityWideArtifactPane`). False elsewhere,
 * where the viewer opens as a page of its own (a phone / narrow viewport). What a prewarm here
 * boots and what an opener here reuses carry the `hostHead` that viewer sends
 * ([raftArtifactViewerOpenHostHead]).
 */
internal val LocalRaftArtifactOpenInColumn = compositionLocalOf { false }

/**
 * The `hostHead` of the viewer composed here ([raftArtifactViewerHostHead]): the shell's head height in the Artifact
 * column ([LocalRaftArtifactViewerInColumn]), 56 by touch and 44 with a mouse as the input in use changes; null as a
 * page of its own.
 */
@Composable
@ReadOnlyComposable
internal fun raftArtifactViewerHostHeadHere(): Int? =
    raftArtifactViewerHostHead(LocalRaftArtifactViewerInColumn.current, RaftTheme.controls.headHeight)

/** The `hostHead` a viewer opened from here sends ([LocalRaftArtifactOpenInColumn]): the one a prewarm or a reuse here needs. */
@Composable
@ReadOnlyComposable
internal fun raftArtifactViewerOpenHostHead(): Int? =
    raftArtifactViewerHostHead(LocalRaftArtifactOpenInColumn.current, RaftTheme.controls.headHeight)

/**
 * The viewer screen's frame as the screen decides it: whether the App's bar is left out ([pageSaysItDrawsBar]: the
 * page said `hostToolbar=1`, it shows the Artifact, [viewing], and the subject is known, [scopeKnown]) and where it
 * stands ([LocalRaftArtifactViewerInColumn]). One bar in a column too (#4635, web #14672): where the page draws it,
 * its Back (`#host=close`) closes the page, and so the column; where it doesn't (an older web), the App's bar has the
 * column's Close. Its own composable so a test composes this decision, not a frame built by hand (PR #4666 review).
 */
@Composable
internal fun RaftArtifactViewerScreenFrame(
    title: String,
    onBack: () -> Unit,
    pageSaysItDrawsBar: Boolean,
    viewing: Boolean,
    scopeKnown: Boolean,
    desktopMode: Boolean? = null,
    actions: RaftArtifactViewerBarActions = RaftArtifactViewerBarActions(),
    overlayHeaderOverContent: Boolean = false,
    content: @Composable () -> Unit,
) {
    RaftArtifactViewerFrame(
        title = title,
        onBack = onBack,
        actions = actions,
        desktopMode = desktopMode,
        pageDrawsBar = pageSaysItDrawsBar && viewing && scopeKnown,
        inColumn = LocalRaftArtifactViewerInColumn.current,
        overlayHeaderOverContent = overlayHeaderOverContent && viewing && scopeKnown,
        content = content,
    )
}

/**
 * Opens the viewer page for [target] from [this] page, with [storeScope] when given (else the
 * page's own scope). False when no page can be opened from here (no scope): the caller falls back.
 */
internal fun Pager.openRaftArtifactViewerPage(
    target: ArtifactLinkTarget,
    storeScope: RaftShellStoreScope?,
    conversationId: String? = null,
    opening: RaftArtifactViewerOpening? = null,
): Boolean =
    openRaftPage(
        pageName = RAFT_ARTIFACT_VIEWER_PAGE,
        pageData = raftArtifactViewerPageData(target, conversationId, opening),
        storeScopeOverride = storeScope,
    )

@Composable
private fun rememberRaftArtifactViewerHost(openStoreScope: RaftShellStoreScope? = null): RaftArtifactViewerHost? {
    val pager = LocalActivity.current.getPager() as? Pager ?: return null
    // Null where there is no live page (fixtures, screenshots): no viewer, no prewarm.
    return remember(pager.pagerId, pager.pageData.params.toString(), openStoreScope) {
        runCatching {
            val bridge = Utils.bridgeModule(pager.pagerId)
            RaftArtifactViewerHost(
                pager = pager,
                bridge = bridge,
                sharedStores = RaftSharedStoreRegistry.get(bridge),
                storeScope = openStoreScope ?: pager.pageData.params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId),
                openStoreScope = openStoreScope,
            )
        }.getOrNull()
    }
}

/** Opens Artifacts in the in-app viewer (the chat card's Open, an Activity row). */
internal class RaftArtifactOpener(
    private val openTarget: (
        target: ArtifactLinkTarget,
        header: RaftArtifactViewerHeader?,
        source: String,
        opening: RaftArtifactViewerOpening?,
    ) -> Unit,
    private val openTargetInNewWindow: (
        target: ArtifactLinkTarget,
        header: RaftArtifactViewerHeader?,
        source: String,
        serverIdOverride: String?,
        conversationIdOverride: String?,
    ) -> Boolean = { _, _, _, _, _ -> false },
) {
    fun open(
        target: ArtifactLinkTarget,
        header: RaftArtifactViewerHeader?,
        source: String,
        opening: RaftArtifactViewerOpening? = null,
    ) = openTarget(target, header, source, opening)

    fun openInNewWindow(
        target: ArtifactLinkTarget,
        header: RaftArtifactViewerHeader?,
        source: String,
        serverIdOverride: String? = null,
        conversationIdOverride: String? = null,
    ): Boolean = openTargetInNewWindow(target, header, source, serverIdOverride, conversationIdOverride)
}

/**
 * The opener for the current page. [fallback] (the web URL in the browser, as before) is used only
 * when no page can be opened from here. [conversationId]: the conversation the Artifact is opened
 * from ([LocalRaftArtifactOpenConversation]; null: none). [openPageOverride]: optional in-page
 * opener (e.g. Artifacts Home's wide split column, slock #16418) that receives the prepared target,
 * scope and conversation after the opener primes the header cache and kept WebView.
 */
@Composable
internal fun rememberRaftArtifactOpener(
    conversationId: String? = LocalRaftArtifactOpenConversation.current,
    storeScope: RaftShellStoreScope? = LocalRaftArtifactOpenStoreScope.current,
    openPageOverride: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?) -> Boolean)? = null,
    openPageWithOpeningOverride: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?, opening: RaftArtifactViewerOpening?) -> Boolean)? = null,
    openInColumn: Boolean = LocalRaftArtifactOpenInColumn.current,
    fallback: (ArtifactLinkTarget) -> Unit,
): RaftArtifactOpener {
    val host = rememberRaftArtifactViewerHost(storeScope)
    val coroutineScope = rememberCoroutineScope()
    val currentFallback by rememberUpdatedState(fallback)
    val currentOpenPageOverride by rememberUpdatedState(openPageOverride)
    val currentOpenPageWithOpeningOverride by rememberUpdatedState(openPageWithOpeningOverride)
    val currentStoreScope by rememberUpdatedState(storeScope)
    val conversation = raftArtifactViewerHostConversationOrNull(conversationId)
    // The head height the viewer opened from here sends (the split pane's; none elsewhere), as at the tap.
    val currentHostHead by rememberUpdatedState(raftArtifactViewerHostHead(openInColumn, RaftTheme.controls.headHeight))
    val useMultiSlot = rememberRaftWebContainerV1Enabled()
    return remember(host, coroutineScope, conversation, useMultiSlot) {
        RaftArtifactOpener(
            openTarget = openTarget@{ target, header, source, opening ->
            val cleanOpening = opening.normalizedOrNull()
            RaftArtifactOpenTrace.tap(source, target.id)
            if (host == null) {
                if (currentOpenPageWithOpeningOverride?.invoke(target, currentStoreScope, conversation, cleanOpening) == true ||
                    currentOpenPageOverride?.invoke(target, currentStoreScope, conversation) == true
                ) {
                    return@openTarget
                }
                RaftArtifactOpenTrace.mark("browser_fallback", "reason=no_host")
                currentFallback(target)
                return@openTarget
            }
            val scope = host.scope()
            header?.let { RaftArtifactViewerMemory.cache.remember(scope, it) }
            if (scope != null) {
                val hostHead = currentHostHead
                val langTag = raftEmbeddedWebLangTag()
                if (useMultiSlot) {
                    // Multi-slot keep-alive (`compose/web-container`): NEVER navigate another parked
                    // Artifact's WebView on tap. Only promote & pre-navigate a compatible shared
                    // `raft-app-warm` prewarm slot when this Artifact does not yet have its own slot.
                    val slotKey = scope.artifactKeepAliveKey(target, conversation, hostHead, langTag)
                    val prewarmKey = scope.keepAliveKey
                    if (raftWebViewKeptDocument(slotKey) == null) {
                        val warmKept = raftWebViewKeptDocument(prewarmKey)
                        if (
                            warmKept != null &&
                            raftArtifactViewerIsWarmUrl(warmKept.currentUrl, scope.webOrigin) &&
                            raftArtifactViewerKeptDocumentHasEmbedContract(warmKept)
                        ) {
                            coroutineScope.launch {
                                val session =
                                    runCatchingPreservingCancellation { host.sharedStores.authStore(host.storeScope).readSession() }.getOrNull()
                                if (session == null || session.user.id.trim() != scope.accountId) return@launch
                                if (raftWebViewKeptDocument(slotKey) != null) return@launch
                                if (!RaftArtifactViewerMemory.cache.keptDocumentUsable(scope, session.accessToken, conversation, hostHead, langTag, prewarmKey)) {
                                    return@launch
                                }
                                if (!raftWebViewKeepAlivePromote(prewarmKey, slotKey)) return@launch
                                RaftArtifactViewerMemory.cache.promoteKeptSlot(scope, prewarmKey, slotKey)
                                val warmOffersDesktop = raftArtifactViewerHostMenuOffersDesktop(warmKept.src)
                                val warmOffersFloatWindow = raftArtifactViewerHostMenuOffersFloatWindow(warmKept.src)
                                val warmOffersOpenInNewWindow = raftArtifactViewerHostMenuOffersOpenInNewWindow(warmKept.src)
                                val script =
                                    raftArtifactViewerNavigateScript(
                                        scope.webOrigin,
                                        settingsWebViewAuthStorageJavaScript(session, null),
                                        target,
                                        conversation,
                                        hostHead,
                                        langTag,
                                        cleanOpening,
                                        desktopModeOffered = warmOffersDesktop,
                                        floatWindowOffered = warmOffersFloatWindow,
                                        openInNewWindowOffered = warmOffersOpenInNewWindow,
                                    )
                                if (raftWebViewEvaluateInKept(slotKey, scope.webOrigin, script)) {
                                    RaftArtifactViewerMemory.cache.rememberKeptDocument(
                                        scope,
                                        target,
                                        raftArtifactViewerEmbeddedPageUrl(
                                            host.webBaseUrl,
                                            target,
                                            conversation,
                                            hostHead,
                                            langTag,
                                            cleanOpening,
                                            desktopModeOffered = warmOffersDesktop,
                                            floatWindowOffered = warmOffersFloatWindow,
                                            openInNewWindowOffered = warmOffersOpenInNewWindow,
                                        ),
                                        session.accessToken,
                                        slotKey = slotKey,
                                        renderedArtifact = false,
                                    )
                                    RaftArtifactOpenTrace.mark("viewer_nav_started", "where=tap_promoted")
                                }
                            }
                        }
                    }
                } else if (!RaftArtifactViewerMemory.cache.keptDocumentShows(scope, target)) {
                    // Legacy single-slot keep-alive: start the web viewer's reads now while the page opens.
                    coroutineScope.launch {
                        val session =
                            runCatchingPreservingCancellation { host.sharedStores.authStore(host.storeScope).readSession() }.getOrNull()
                        if (session == null || session.user.id.trim() != scope.accountId) return@launch
                        // Only with the session it was parked with, and booted for this conversation, head height, and language.
                        if (!RaftArtifactViewerMemory.cache.keptDocumentUsable(scope, session.accessToken, conversation, hostHead, langTag)) return@launch
                        val script =
                            raftArtifactViewerNavigateScript(
                                scope.webOrigin,
                                settingsWebViewAuthStorageJavaScript(session, null),
                                target,
                                conversation,
                                hostHead,
                                langTag,
                                cleanOpening,
                            )
                        if (raftWebViewEvaluateInKept(scope.keepAliveKey, scope.webOrigin, script)) {
                            RaftArtifactViewerMemory.cache.rememberKeptDocument(
                                scope,
                                target,
                                raftArtifactViewerEmbeddedPageUrl(host.webBaseUrl, target, conversation, hostHead, langTag, cleanOpening),
                                session.accessToken,
                            )
                            RaftArtifactOpenTrace.mark("viewer_nav_started", "where=tap")
                        }
                    }
                }
            }
            val opened =
                currentOpenPageWithOpeningOverride?.invoke(target, host.openStoreScope, conversation, cleanOpening)
                    ?: currentOpenPageOverride?.invoke(target, host.openStoreScope, conversation)
                    ?: host.pager.openRaftArtifactViewerPage(target, host.openStoreScope, conversation, cleanOpening)
            if (!opened) {
                RaftArtifactOpenTrace.mark("browser_fallback", "reason=no_page_scope")
                currentFallback(target)
            }
        },
            openTargetInNewWindow = { target, header, source, serverIdOverride, conversationIdOverride ->
                if (!raftPlatformSupportsStandaloneArtifactWindow() || host == null) {
                    false
                } else {
                    val scope = host.scope()
                    val resolvedServerId = serverIdOverride?.trim()?.takeIf { it.isNotEmpty() } ?: scope?.serverId
                    if (scope == null || resolvedServerId == null) {
                        false
                    } else {
                        val targetScope = if (resolvedServerId == scope.serverId) scope else scope.copy(serverId = resolvedServerId)
                        header?.let { RaftArtifactViewerMemory.cache.remember(targetScope, it) }
                        val opened =
                            raftPlatformOpenArtifactInNewWindow(
                                RaftStandaloneArtifactWindowRequest(
                                    environmentId = targetScope.environmentId,
                                    accountId = targetScope.accountId,
                                    serverId = targetScope.serverId,
                                    artifactId = target.id,
                                    canonicalArtifactId = target.canonicalId,
                                    version = target.version,
                                    conversationId =
                                        conversationIdOverride?.let(::raftArtifactViewerHostConversationOrNull) ?: conversation,
                                    title = header?.title?.takeIf { it.isNotBlank() },
                                ),
                            )
                        if (opened) {
                            host.bridge.log("artifact_viewer_open_in_new_window from=$source")
                        }
                        opened
                    }
                }
            },
        )
    }
}

/**
 * Prewarm (an Artifact card or Activity row on screen): after the page settles, a WebView boots
 * the web app on the viewer's route with no Artifact, signed in, and is kept for the viewer.
 * Nothing is read or marked read. No-op without keep-alive or a known subject, or
 * while the hosting page is covered (`!pager.isAppeared`) or the app is in the background.
 * Booted for [conversationId] (`hostConversation`, latched by the page), the one the cards on screen
 * open from, and with the `hostHead` the viewer opened from them sends (the Artifact column's beside a
 * conversation on a tablet, by the input in use; none for a page of its own): what that viewer reuses. A
 * kept document of another conversation or head height is not reused for them.
 */
@Composable
internal fun RaftArtifactViewerPrewarm(
    enabled: Boolean,
    conversationId: String? = LocalRaftArtifactOpenConversation.current,
    storeScope: RaftShellStoreScope? = LocalRaftArtifactOpenStoreScope.current,
    openInColumn: Boolean = LocalRaftArtifactOpenInColumn.current,
) {
    if (!enabled) return
    val host = rememberRaftArtifactViewerHost(storeScope) ?: return
    val authStore = remember(host) { host.sharedStores.authStore(host.storeScope) }
    RaftArtifactViewerPrewarmRuntime(
        enabled = true,
        pager = host.pager,
        authStore = authStore,
        processAuthEvents = host.sharedStores.authStore,
        webBaseUrl = host.webBaseUrl,
        scope = host.scope(),
        conversationId = conversationId,
        hostHead = raftArtifactViewerHostHead(openInColumn, RaftTheme.controls.headHeight),
    )
}

@Composable
internal fun RaftArtifactViewerPrewarmRuntime(
    enabled: Boolean,
    pager: Pager?,
    authStore: build.raft.app.data.RaftAuthSessionStore,
    processAuthEvents: build.raft.app.data.RaftAuthSessionEventSource,
    webBaseUrl: String,
    scope: RaftArtifactViewerScope?,
    conversationId: String? = null,
    /** `hostHead` of the viewer this warm document is for ([raftArtifactViewerOpenHostHead]); null: a page of its own. */
    hostHead: Int? = null,
    desktopModeOverride: Boolean? = null,
    keptDocumentPresent: (String) -> Boolean = { key -> raftWebViewKeptDocument(key) != null },
    evictEldestParkedArtifact: (String) -> String? = ::raftWebViewKeepAliveEvictEldestWithPrefixIfFull,
    prewarmEffect: @Composable (RaftWebViewConfig?) -> Unit = { config -> RaftWebViewPrewarmEffect(config) },
) {
    if (!enabled) return
    val lifecycleOwner = LocalLifecycleOwner.current
    val pagerAppeared = rememberRaftPagerAppeared(pager)
    var foreground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        foreground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val observer =
            LifecycleEventObserver { _, _ ->
                foreground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    if (!pagerAppeared || !foreground) return
    val desktopModeOffered = raftArtifactViewerOffersDesktopModeHere()
    // The viewer this warm document is for floats only as a page of its own (no `hostHead`: not the Artifact column).
    val floatWindowOffered = raftArtifactViewerOffersFloatWindow(inColumn = hostHead != null, raftPlatformSupportsInAppBrowser())
    // Prewarm always serves main-shell viewers (never standalone Artifact windows).
    val openInNewWindowOffered = raftArtifactViewerOffersOpenInNewWindow(standaloneWindow = false)
    val desktopMode =
        desktopModeOverride
            ?: (desktopModeOffered && remember { raftArtifactViewerDesktopModePreference()?.read() == true })
    val snapshot = rememberSettingsWebViewAuthSnapshot(authStore, processAuthEvents)
    val controller = rememberRaftWebViewController()
    val binding = rememberSettingsWebViewHostAuthBinding(snapshot, controller)
    val viewerClosedGeneration by RaftArtifactViewerPrewarmSignal.viewerClosedGeneration.collectAsState()
    // Settles again each time a viewer closes, so a warm slot used by that open is booted anew
    // after the page settles, never while a viewer is opening.
    var settled by remember(viewerClosedGeneration) { mutableStateOf(false) }
    LaunchedEffect(viewerClosedGeneration) {
        kotlinx.coroutines.delay(RAFT_ARTIFACT_VIEWER_PREWARM_DELAY_MS)
        settled = true
    }
    val conversation = raftArtifactViewerHostConversationOrNull(conversationId)
    val head = raftArtifactViewerHostHeadOrNull(hostHead)
    val langTag = raftEmbeddedWebLangTag()
    val canvasBackgroundArgb = RaftColor.Canvas.toArgb()
    val insetMode = rememberRaftArtifactWebViewInsetMode()
    val config =
        remember(settled, scope, snapshot.session?.accessToken, binding?.webViewGeneration, desktopMode, desktopModeOffered, floatWindowOffered, openInNewWindowOffered, conversation, head, langTag, canvasBackgroundArgb, insetMode) {
            val session = snapshot.session
            if (!settled || scope == null || session == null || session.user.id.trim() != scope.accountId) {
                null
            } else if (
                !raftArtifactViewerPrepareWarmSlot(
                    scope = scope,
                    keptDocumentPresent = keptDocumentPresent,
                    evictEldestParkedArtifact = evictEldestParkedArtifact,
                    onParkedArtifactEvicted = { slotKey -> RaftArtifactViewerMemory.cache.forgetSlotMetadataOnly(scope, slotKey) },
                )
            ) {
                null
            } else {
                RaftArtifactViewerMemory.cache.markKeptWarm(scope, session.accessToken, conversation, head, langTag, slotKey = scope.keepAliveKey)
                raftArtifactViewerWebViewConfig(
                    url = raftArtifactViewerWarmUrl(webBaseUrl, conversation, head, langTag, desktopModeOffered, floatWindowOffered, openInNewWindowOffered),
                    scope = scope,
                    injectedJavaScript =
                        raftArtifactViewerInjectedScript(scope.webOrigin, raftArtifactViewerSessionScript(scope, session, binding), desktopMode),
                    desktopMode = desktopMode,
                    backgroundArgb = canvasBackgroundArgb,
                    persistBackgroundAfterPaint = true,
                    androidInsetMode = insetMode,
                    // The same bridge as the page that takes this warm WebView over (no rebuild).
                    hostCapabilities = raftArtifactViewerHostCapabilities(raftPlatformIsPhone()),
                )
            }
        }
    prewarmEffect(config)
}

/**
 * Whether a warm viewer WebView (`raft-app-warm`) should be booted for [scope] now, making room
 * for it first. Parked Artifacts no longer block it (#proj-mobile:#441: once one was parked, every
 * new Artifact opened cold, ~600-850 ms instead of ~370 ms):
 * - Never a second warm slot: false while one is kept under [RaftArtifactViewerScope.keepAliveKey].
 * - The warm slot counts inside the keep-alive cap: when the pool is full, the least-recently
 *   parked Artifact of this scope is evicted ([evictEldestParkedArtifact]) and its slot memory
 *   forgotten ([onParkedArtifactEvicted]). The Artifact on screen is never a candidate: its
 *   WebView is out of the pool while shown.
 */
internal fun raftArtifactViewerPrepareWarmSlot(
    scope: RaftArtifactViewerScope,
    keptDocumentPresent: (String) -> Boolean,
    evictEldestParkedArtifact: (prefix: String) -> String?,
    onParkedArtifactEvicted: (slotKey: String) -> Unit,
): Boolean {
    if (keptDocumentPresent(scope.keepAliveKey)) return false
    evictEldestParkedArtifact(scope.artifactKeepAlivePrefix)?.let(onParkedArtifactEvicted)
    return true
}

/**
 * Counts Artifact viewer closes in this process. A prewarm on the page under the viewer settles
 * again on each one ([RAFT_ARTIFACT_VIEWER_PREWARM_DELAY_MS] later), so the warm slot an open
 * promoted to its Artifact is replaced for the next new Artifact.
 */
internal object RaftArtifactViewerPrewarmSignal {
    private val closes = MutableStateFlow(0)
    val viewerClosedGeneration: StateFlow<Int> = closes

    fun noteViewerClosed() {
        closes.update { it + 1 }
    }
}

/**
 * Wait past the 3 s foreground-resume settle window before instantiating Chromium WebView for
 * `/artifacts/raft-app-warm` (#proj-mobile:#269, Hands f0c2fa63: 1.2 s fired mid-resume and added
 * an 83–101 ms main-thread stall on return from background).
 */
internal const val RAFT_ARTIFACT_VIEWER_PREWARM_DELAY_MS = 3_500L

/** How long Desktop Mode's offer must hold changed (a resize settled) before the shown document is reloaded for it. */
internal const val RAFT_ARTIFACT_VIEWER_DESKTOP_OFFER_SETTLE_MS = 600L

/** After this long without the document shown, the viewer logs where its load stands. */
internal const val RAFT_ARTIFACT_VIEWER_SLOW_LOAD_MS = 10_000L

/** The viewer's open line: the Artifact id (as the link wrote it), its pinned version, the web host only. */
internal fun raftArtifactViewerOpenLogLine(target: ArtifactLinkTarget, scopeKnown: Boolean, webBaseUrl: String): String {
    val id = target.id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(48)
    val host = raftWebOriginOf(webBaseUrl)?.substringAfter("://") ?: "<none>"
    return "artifact_viewer_open artifact=$id version=${target.version ?: "latest"} scope=${if (scopeKnown) "known" else "unknown"} webHost=$host"
}

internal fun raftArtifactViewerSummaryLogToken(answer: ArtifactSummaryAnswer?): String =
    when (answer) {
        is ArtifactSummaryAnswer.Ok -> "ok"
        ArtifactSummaryAnswer.Unavailable -> "unavailable"
        is ArtifactSummaryAnswer.Deleted -> "deleted"
        ArtifactSummaryAnswer.Failed -> "failed"
        null -> "none"
    }

/**
 * The device's Desktop Mode choice, the page's or ([inColumn]) the Artifact column's own (#189 step 6); null where no
 * app-scope store is installed (fixtures).
 */
private fun raftArtifactViewerDesktopModePreference(inColumn: Boolean = false): ArtifactViewerDesktopModePreferenceRepository? =
    runCatching {
        ArtifactViewerDesktopModePreferenceRepository(
            build.raft.app.data.raftSharedPreferenceStore(),
            if (inColumn) ArtifactViewerDesktopModePreferenceRepository.ColumnKey else ArtifactViewerDesktopModePreferenceRepository.Key,
        )
    }.getOrNull()

/**
 * [raftArtifactViewerOffersDesktopMode] here (touch, narrower than a desktop): by the Artifact column's width in a
 * column ([LocalRaftArtifactViewerColumnWidthDp], artin #189 step 6), else by the window's.
 */
@Composable
private fun raftArtifactViewerOffersDesktopModeHere(): Boolean {
    val windowWidthDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value }
    val widthDp = LocalRaftArtifactViewerColumnWidthDp.current ?: windowWidthDp
    return raftArtifactViewerOffersDesktopMode(raftPlatformHasFinePointer(), widthDp)
}

private sealed interface RaftArtifactViewerBodyState {
    data object Viewing : RaftArtifactViewerBodyState
    data object Unavailable : RaftArtifactViewerBodyState

    /**
     * The page navigated off this Artifact ([RaftArtifactViewerNavigation]) to [to]
     * ([raftArtifactViewerLogDestination]): the viewer closes.
     */
    data class Left(val navigation: RaftArtifactViewerNavigation, val to: String) : RaftArtifactViewerBodyState

    /**
     * A reused kept document wandered off on its own ([RaftArtifactViewerLeaveAction.ReloadFresh]):
     * once its WebView left the screen, it is dropped and the Artifact loads in a new one.
     */
    data class ReloadingFresh(val to: String, val reason: String = "self_navigation") : RaftArtifactViewerBodyState

    /**
     * The page signed itself out ([RaftArtifactViewerLeaveAction.RecoverSession], #300): the App's
     * token is refreshed, the signed-out document dropped, and the Artifact's page opened again in
     * a new WebView (the normal open path, so the page gets a new entry ticket for its content).
     */
    data class RecoveringSession(val to: String, val pageToken: String) : RaftArtifactViewerBodyState
}

private fun RaftArtifactViewerNavigation.logToken(): String =
    when (this) {
        is RaftArtifactViewerNavigation.OpenMessage -> "open_message"
        is RaftArtifactViewerNavigation.OpenArtifact -> "open_artifact"
        else -> "close"
    }

@Composable
private fun RaftArtifactViewerScreen() {
    RememberKmmResourceLocaleSeedFromLocalActivity()
    val host = rememberRaftArtifactViewerHost() ?: return
    val pager = host.pager
    val params = pager.pageData.params
    val target = remember(params.toString()) { params.raftArtifactViewerTargetOrNull() }
    LaunchedEffect(Unit) { RaftArtifactOpenTrace.mark("page_shown") }
    fun closePage() = pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
    // In the wide layout's Artifact column the column's Back closes it (only while it is on screen): this one is off.
    val inColumn = LocalRaftArtifactViewerInColumn.current
    val standaloneWindow = remember(params.toString()) { params.raftArtifactViewerIsStandaloneWindow() }
    val initialStandaloneTitle = remember(params.toString()) { params.raftArtifactViewerInitialTitleOrNull() }
    // System Back (#proj-workspace:#512): back in the page's own history first (its full-screen table,
    // in-page switches), then close ([RaftArtifactViewerSystemBack]).
    val systemBack = remember { RaftArtifactViewerSystemBack() }
    // An overlay open in the page (its full-screen table, image viewer; `navigation:back-intercept`,
    // phones only) or an in-page history entry (e.g. another Artifact opened from a Feed): Back
    // handles that before closing the viewer, and the iOS edge back swipe becomes one such Back
    // rather than popping the whole page (#wg-mobile-sync:#586).
    val backTimerScope = rememberCoroutineScope()
    val backIntercept =
        remember {
            RaftArtifactViewerBackIntercept(
                supported = RAFT_HOST_CAPABILITY_BACK_INTERCEPT in raftArtifactViewerHostCapabilities(raftPlatformIsPhone()),
                timer = { millis, onTimeout ->
                    val job = backTimerScope.launch {
                        delay(millis)
                        onTimeout()
                    }
                    ({ job.cancel() })
                },
                newId = raftArtifactViewerBackIdSource(),
                log = { host.bridge.log(it) },
            )
        }
    fun systemBackDefault() {
        if (!systemBack.goBackInPage()) closePage()
    }
    RaftBackHandler(enabled = !inColumn, label = "artifact_viewer", blocksBackSwipe = false) {
        backIntercept.onBack(::systemBackDefault)
    }
    RaftTakeBackSwipe(
        enabled = raftArtifactViewerTakesBackSwipe(inColumn, backIntercept.takesBack, systemBack.canGoBackInPage),
    ) {
        backIntercept.onBack(::systemBackDefault)
    }
    // Desktop Mode: this device's choice, offered on a touch screen narrower than a desktop. In the Artifact column
    // (#189 step 6) the column's own choice, off until picked in its ⋯: the page lays out at the column's width.
    val desktopModePreference = remember(inColumn) { raftArtifactViewerDesktopModePreference(inColumn) }
    var desktopModeChosen by remember(inColumn) { mutableStateOf(desktopModePreference?.read() == true) }
    val desktopModeOffered = desktopModePreference != null && raftArtifactViewerOffersDesktopModeHere()
    val desktopMode = desktopModeOffered && desktopModeChosen
    // The float window: not in the Artifact column, not in a standalone Artifact window, and only with the in-app
    // browser it floats in. Known at boot, as the `hostMenu` that names it ([raftArtifactViewerHostMenu]) must be.
    val floatWindowOffered =
        raftArtifactViewerOffersFloatWindow(
            inColumn = inColumn,
            supportsInAppBrowser = raftPlatformSupportsInAppBrowser(),
            standaloneWindow = standaloneWindow,
        )
    // "Open in new window" (#proj-mobile:#742): offered only on multi-scene iPad/Mac main-shell viewers,
    // never inside a standalone Artifact window itself.
    val openInNewWindowOffered = raftArtifactViewerOffersOpenInNewWindow(standaloneWindow = standaloneWindow)
    if (target == null) {
        RaftArtifactViewerFrame(title = stringResource(Res.string.artifacts_app_name), onBack = ::closePage) {
            RaftArtifactViewerUnavailable(onClose = ::closePage)
        }
        return
    }
    val initialScope = remember(params.toString()) { host.scope() }
    var scope by remember(params.toString()) { mutableStateOf(initialScope) }
    var standaloneHydrating by remember(params.toString()) { mutableStateOf(standaloneWindow && initialScope == null) }
    val webBaseUrl = remember(params.toString()) { host.webBaseUrl }
    // The conversation it was opened from (`hostConversation`): the page's title then lists the Artifacts
    // recently opened there, and picking one (or tapping a Feed Artifact row in full-screen viewers)
    // moves the page in place ([raftArtifactViewerSwitchesInPlace]).
    val conversationId = remember(params.toString()) { params.raftArtifactViewerConversationOrNull() }
    val opening = remember(params.toString()) { params.raftArtifactViewerOpeningOrNull() }
    // The Artifact shown: the one opened, then the one the page moved to in place (its title, Open in
    // Browser, Copy link, the summary read). The WebView's document is not reloaded for it ([bodyTarget]).
    var shown by remember(params.toString()) { mutableStateOf<ArtifactLinkTarget>(target) }
    // Leaving it, it is seen: a channel shown whose announcement it is reads at once (#16289 row 7).
    ChannelAnnouncementViewedEffect(host.sharedStores, host.storeScope, scope?.serverId, shown.canonicalId)
    LaunchedEffect(Unit) {
        raftLogInfo(
            RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
            raftArtifactViewerOpenLogLine(target, scopeKnown = scope != null, webBaseUrl = webBaseUrl),
        )
    }
    // Open in browser / fallback URL when scope == null: the page as the web shows it.
    val pageUrl = remember(webBaseUrl, shown) { raftArtifactViewerPageUrl(webBaseUrl, shown) }
    // Desktop Mode's state for the page's own ⋯ (`hostDesktop`; null: not offered here).
    val hostDesktop: Boolean? = desktopMode.takeIf { desktopModeOffered }
    // The row's Expand in the Artifact column (`hostExpanded`; null: not offered here or now).
    val columnExpand = LocalRaftArtifactColumnExpand.current?.takeIf { inColumn }
    val hostExpanded: Boolean? = raftArtifactViewerHostExpanded(columnExpand)
    // In the Artifact column, the head the page's toolbar lines up with (`hostHead`: the conversation's head height,
    // by the input in use); null as a page of its own, where the page keeps its phone toolbar.
    val hostHead: Int? = raftArtifactViewerHostHeadHere()
    // Paint the header at once: the opener's card (put in the cache on tap), else the last one seen,
    // in this scope only.
    var header by remember(params.toString()) { mutableStateOf(RaftArtifactViewerMemory.cache.header(scope, target.canonicalId)) }
    LaunchedEffect(Unit) { if (header != null) RaftArtifactOpenTrace.mark("header_painted", "from=card_or_cache") }
    var bodyState by remember(params.toString()) { mutableStateOf<RaftArtifactViewerBodyState>(RaftArtifactViewerBodyState.Viewing) }
    // The version the page shows, from its address (a version picked in the page's ⋯, Back to
    // Latest): Open in Browser opens that one.
    var addressed by remember(params.toString()) { mutableStateOf<RaftArtifactViewerNavigation.Stay?>(null) }
    // Moves when the page goes from a pinned version to the latest (View latest, Back to Latest):
    // the latest may be newer than the one read on open, so it is read again.
    var latestReads by remember(params.toString()) { mutableStateOf(0) }
    // A new WebView (nothing kept), a new timer: Retry after a stalled / crashed load, or the one
    // fresh load after a reused kept document wandered off ([RaftArtifactViewerBodyState.ReloadingFresh]).
    var webRetry by remember(params.toString()) { mutableStateOf(0) }
    // What a WebView body is opened on: [shown] when it is made (the open, or a new one after Retry or a
    // fresh reload); a move in place changes [shown] only, never the document.
    val bodyTarget = remember(params.toString(), webRetry) { shown }
    val useMultiSlot = rememberRaftWebContainerV1Enabled()
    val langTag = remember(params.toString()) { raftEmbeddedWebLangTag() }
    val initialSession = remember(params.toString(), host, scope) { scope?.let(host::inMemorySessionForScope) }
    val activeOpening = opening.takeIf { bodyTarget.key == target.key }
    // Whether Desktop Mode was offered when this WebView body's document was made: its `hostMenu` names Desktop Mode
    // only then, and the web latches that list for the document ([raftArtifactViewerHostMenu]). A change of the offer
    // while it is shown (the column or window resized across the desktop width) reloads it below.
    val documentDesktopModeOffered = remember(params.toString(), webRetry) { desktopModeOffered }
    // The same for the float window ([floatWindowOffered]) and Open in new window ([openInNewWindowOffered]):
    // the document's `hostMenu` names each only where it is offered.
    val documentFloatWindowOffered = remember(params.toString(), webRetry) { floatWindowOffered }
    val documentOpenInNewWindowOffered = remember(params.toString(), webRetry) { openInNewWindowOffered }
    // With Desktop Mode's state, the row's Expand state and the head height at open; the App keeps them current in the
    // address afterwards (none of them reloads the document).
    val embeddedPageUrl =
        remember(webBaseUrl, bodyTarget, conversationId, langTag, activeOpening, documentDesktopModeOffered, documentFloatWindowOffered, documentOpenInNewWindowOffered) {
            raftArtifactViewerWithHostExpanded(
                raftArtifactViewerWithHostDesktop(
                    raftArtifactViewerEmbeddedPageUrl(
                        webBaseUrl,
                        bodyTarget,
                        conversationId,
                        hostHead,
                        langTag,
                        activeOpening,
                        desktopModeOffered = documentDesktopModeOffered,
                        floatWindowOffered = documentFloatWindowOffered,
                        openInNewWindowOffered = documentOpenInNewWindowOffered,
                    ),
                    hostDesktop,
                ),
                hostExpanded,
            )
        }
    var freshReloadUsed by remember(params.toString()) { mutableStateOf(false) }
    // #300: one session recovery reload a minute at most ([RaftArtifactViewerSessionRecoveryGuard]).
    val sessionRecovery = remember(params.toString()) { RaftArtifactViewerSessionRecoveryGuard() }
    val sessionRecoveryClock = remember(params.toString()) { kotlin.time.TimeSource.Monotonic.markNow() }
    val authStore = remember(host) { host.sharedStores.authStore(host.storeScope) }
    // Cold-restore async scope hydration for standalone iPad Artifact windows (#proj-mobile:#742):
    // when iPadOS restores an Artifact scene before AppShell boots, `replyCacheAuthContext` starts
    // null. Hydrate auth binding + read session, verify (environmentId, accountId) match (destroying
    // the scene on mismatch/signed-out), and strictly verify pinned server membership (showing
    // Unavailable + Close Window if removed; never falling back to `session.selectedServerId`).
    LaunchedEffect(params.toString(), standaloneWindow) {
        if (!standaloneWindow || scope != null) return@LaunchedEffect
        val expectedOwner = params.authenticatedRouteOwnerOrNull()
        runCatchingPreservingCancellation { host.sharedStores.ensureCurrentAuthBinding() }
        val restoredSession = runCatchingPreservingCancellation { authStore.readSession() }.getOrNull()
        val activeEnv = host.sharedStores.apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        when (
            val result =
                resolveStandaloneArtifactColdRestore(
                    expectedOwner = expectedOwner,
                    activeEnvironmentId = activeEnv,
                    webBaseUrl = webBaseUrl,
                    session = restoredSession,
                )
        ) {
            is RaftStandaloneArtifactColdRestoreResult.Ready -> {
                scope = result.scope
                if (header == null) {
                    header = RaftArtifactViewerMemory.cache.header(result.scope, shown.canonicalId)
                }
                standaloneHydrating = false
            }
            is RaftStandaloneArtifactColdRestoreResult.ServerRemoved -> {
                standaloneHydrating = false
                raftLogWarn(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_standalone_restore reason=server_removed")
                bodyState = RaftArtifactViewerBodyState.Unavailable
            }
            is RaftStandaloneArtifactColdRestoreResult.CloseWindow -> {
                standaloneHydrating = false
                raftLogWarn(
                    RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
                    "artifact_viewer_standalone_restore reason=${result.reason} action=close_window",
                )
                closePage()
            }
        }
    }
    // The page holds only the access token: refreshed ahead of its expiry while shown, and on a sign-out.
    val accessTokenRefresher =
        remember(host, authStore) {
            SettingsWebViewAccessTokenRefresher(authStore, host.sharedStores.createAuthDataSourceForCurrentEnvironment(host.storeScope))
        }
    // #301: the opening's loading splash (the web's, ported) counts from here: its 1-second wait and
    // its cycle. Moved to when the page starts loading while nothing shows yet, so it runs on the same
    // clock as the page's own splash, which counts from its navigation.
    var splashOpenedAt by remember(params.toString()) { mutableStateOf(kotlin.time.TimeSource.Monotonic.markNow()) }
    fun splashStartsNowIfWaiting() {
        if (splashOpenedAt.elapsedNow().inWholeMilliseconds < RAFT_ARTIFACT_SPLASH_APPEAR_AFTER_MS) {
            splashOpenedAt = kotlin.time.TimeSource.Monotonic.markNow()
        }
    }
    // Its kind: the card's (null: a document until it is known); a kind learned while the icon
    // cycles takes over at the next cycle, never mid-cycle (Kirby, #301).
    val splashKinds = remember(params.toString()) { RaftArtifactSplashKindState(header?.kind) }
    LaunchedEffect(splashKinds, header?.kind) { splashKinds.update(header?.kind, splashOpenedAt) }
    // When returning to an already-loaded parked Artifact slot that drew its own bar (`hostToolbar=1`),
    // start with `pageDrawsBar = true` on Frame 1 so neither the native header nor a loading cover flashes.
    val initialWarmBarReady =
        remember(params.toString(), scope, target, initialSession?.accessToken, conversationId, hostHead, langTag, useMultiSlot, activeOpening, standaloneWindow, openInNewWindowOffered) {
            raftArtifactViewerInitialWarmBarReady(
                desktopModeOffered = desktopModeOffered,
                floatWindowOffered = floatWindowOffered,
                openInNewWindowOffered = openInNewWindowOffered,
                scope = scope,
                target = target,
                accessToken = initialSession?.accessToken,
                conversationId = conversationId,
                hostHead = hostHead,
                langTag = langTag,
                useMultiSlot = useMultiSlot,
                reloadIfShowsTarget = activeOpening?.normalizedOrNull()?.commentId != null,
                standaloneWindow = standaloneWindow,
            )
        }
    // The page draws the only bar (`hostToolbar=1`, shown, no load error): this one is left out.
    var pageDrawsBar by remember(params.toString()) { mutableStateOf(initialWarmBarReady) }
    // Keeps the WebView at its final full height under the native bar from frame 0 while loading so
    // the handoff to `hostToolbar=1` never resizes the WebView or flashes white.
    var webOverlayHeader by remember(params.toString()) { mutableStateOf(true) }
    val bootHostHead = remember(embeddedPageUrl) { raftArtifactViewerHostHeadIn(embeddedPageUrl) }
    val activeSlotKey =
        scope?.let {
            raftArtifactViewerSlotKey(
                scope = it,
                target = shown,
                conversationId = conversationId,
                hostHead = bootHostHead,
                langTag = langTag,
                useMultiSlot = useMultiSlot,
                standaloneWindow = standaloneWindow,
            )
        }

    // Revalidate (never trusting the cached header for access): a fresh summary; unavailable (403/404)
    // replaces the screen and drops the cached copy.
    LaunchedEffect(scope, shown, latestReads) {
        val serverId = scope?.serverId ?: return@LaunchedEffect
        val store = host.sharedStores.artifactSummaryStore
        val reading = shown
        store.refresh(serverId, reading)
        val answer = store.state.first { store.isFresh(serverId, reading) }.answersFor(serverId, listOf(reading))[reading.key]
        when (answer) {
            is ArtifactSummaryAnswer.Ok -> {
                val fresh = RaftArtifactViewerHeader.of(answer.summary, reading)
                header = fresh
                RaftArtifactViewerMemory.cache.remember(scope, fresh)
            }
            // A deleted Artifact opens nothing (web: its card has no viewer): the one "can't open" state.
            ArtifactSummaryAnswer.Unavailable, is ArtifactSummaryAnswer.Deleted -> bodyState = RaftArtifactViewerBodyState.Unavailable
            ArtifactSummaryAnswer.Failed, null -> Unit
        }
        raftLogInfo(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_summary result=${raftArtifactViewerSummaryLogToken(answer)}")
    }
    // Desktop Mode's offer changed while the document is shown (the Artifact column or the window resized across the
    // desktop width): the page's ⋯ still has the `hostMenu` it latched, with a Desktop Mode item that would now do
    // nothing (or none where it now works). Once the size settles, the document is loaded anew with the list that holds
    // here (its slot dropped, as a fresh reload's), so an item the page shows always works.
    LaunchedEffect(desktopModeOffered, documentDesktopModeOffered, floatWindowOffered, documentFloatWindowOffered, openInNewWindowOffered, documentOpenInNewWindowOffered, bodyState, scope) {
        if (scope == null || bodyState != RaftArtifactViewerBodyState.Viewing) return@LaunchedEffect
        if (desktopModeOffered == documentDesktopModeOffered && floatWindowOffered == documentFloatWindowOffered && openInNewWindowOffered == documentOpenInNewWindowOffered) return@LaunchedEffect
        kotlinx.coroutines.delay(RAFT_ARTIFACT_VIEWER_DESKTOP_OFFER_SETTLE_MS)
        raftLogInfo(
            RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
            "artifact_viewer_desktop_offer_changed offered=$desktopModeOffered float=$floatWindowOffered openInNewWindow=$openInNewWindowOffered action=reload",
        )
        bodyState = RaftArtifactViewerBodyState.ReloadingFresh(to = "same", reason = "desktop_mode_offer_changed")
    }
    LaunchedEffect(bodyState) {
        // After the WebView left the screen (and was parked), so surgical eviction destroys only this slot.
        if (bodyState == RaftArtifactViewerBodyState.Unavailable) {
            RaftFloatingWindowCoordinator.process.closeArtifact(shown.key)
            RaftArtifactViewerMemory.cache.evict(scope, shown.canonicalId)
            activeSlotKey?.let(::raftWebViewKeepAliveDrop)
            host.bridge.log("artifact_viewer_unavailable action=replace_and_evict")
        }
        // The page went somewhere that is not this Artifact: the viewer closes (after the WebView
        // left the screen, so the document, which no longer shows an Artifact, is not kept), and its
        // original message opens natively, as a message link from outside the app does.
        (bodyState as? RaftArtifactViewerBodyState.ReloadingFresh)?.let { reloading ->
            // Drop only this Artifact's broken slot so other healthy parked Artifacts stay warm.
            if (activeSlotKey != null) {
                RaftArtifactViewerMemory.cache.forgetKeptDocument(scope, activeSlotKey)
                raftWebViewKeepAliveDrop(activeSlotKey)
            } else {
                RaftArtifactViewerMemory.cache.forgetKeptDocument(scope)
                raftWebViewKeepAliveClear()
            }
            host.bridge.log("artifact_viewer_kept_reload reason=${reloading.reason} to=${reloading.to}")
            // A new load: a new opening for the splash, as the page's own starts again.
            splashOpenedAt = kotlin.time.TimeSource.Monotonic.markNow()
            webOverlayHeader = true
            webRetry += 1
            bodyState = RaftArtifactViewerBodyState.Viewing
            return@LaunchedEffect
        }
        (bodyState as? RaftArtifactViewerBodyState.RecoveringSession)?.let { recovering ->
            // A new load after the refresh: a new opening for the splash, drawn while the token is refreshed.
            splashOpenedAt = kotlin.time.TimeSource.Monotonic.markNow()
            // A new token first, so the new WebView boots signed in with one that is not about to expire.
            // The token the page held: when the App already has a newer one (the refresh-ahead timer),
            // nothing is sent and the new WebView boots with that one.
            val refreshed = accessTokenRefresher.refresh("artifact_viewer_session_lost", expiringAccessToken = recovering.pageToken)
            // The signed-out session invalidates every parked document of this session.
            RaftArtifactViewerMemory.clear()
            raftWebViewKeepAliveClear()
            raftLogWarn(
                RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
                "artifact_viewer_session_recover outcome=reloaded refresh=${if (refreshed) "ok" else "failed"} to=${recovering.to}",
            )
            webOverlayHeader = true
            webRetry += 1
            bodyState = RaftArtifactViewerBodyState.Viewing
            return@LaunchedEffect
        }
        val leaving = bodyState as? RaftArtifactViewerBodyState.Left ?: return@LaunchedEffect
        if (standaloneWindow && leaving.navigation is RaftArtifactViewerNavigation.OpenMessage) {
            // In a standalone iPad Artifact window, opening a message/conversation link foregrounds
            // the main shell window without closing the Artifact window (#proj-mobile:#742).
            host.bridge.log("artifact_viewer_left action=open_message_foreground_shell to=${leaving.to}")
            RaftMessageLinkIngress.accept(leaving.navigation.url, "artifact_viewer", webBaseUrl)
            raftPlatformForegroundMainShellForServer(scope?.serverId)
            bodyState = RaftArtifactViewerBodyState.Viewing
            return@LaunchedEffect
        }
        if (activeSlotKey != null) {
            RaftArtifactViewerMemory.cache.forgetKeptDocument(scope, activeSlotKey)
            raftWebViewKeepAliveDrop(activeSlotKey)
        } else {
            RaftArtifactViewerMemory.cache.forgetKeptDocument(scope)
        }
        host.bridge.log("artifact_viewer_left action=${leaving.navigation.logToken()} to=${leaving.to}")
        closePage()
        when (val navigation = leaving.navigation) {
            is RaftArtifactViewerNavigation.OpenMessage -> RaftMessageLinkIngress.accept(navigation.url, "artifact_viewer", webBaseUrl)
            // Another Artifact (a link in the page): in the column, in its place (web: one Artifact at a time); else the
            // app shell opens it in the viewer.
            is RaftArtifactViewerNavigation.OpenArtifact ->
                if (!inColumn || !pager.openRaftArtifactViewerPage(navigation.target, host.openStoreScope)) {
                    RaftArtifactLinkInbox.Process.submit(navigation.target, "artifact_viewer")
                }
            else -> Unit
        }
    }

    val controller = rememberRaftWebViewController()

    val untitled = stringResource(Res.string.artifacts_activity_untitled)
    val downloadSaved = stringResource(Res.string.file_preview_private_download_saved)
    val downloadSavedToDownloads = stringResource(Res.string.file_preview_download_saved)
    val downloadAlreadySaved = stringResource(Res.string.file_preview_download_already_saved)
    val downloadSavedToFiles = stringResource(Res.string.file_preview_export_saved)
    val downloadFailed = stringResource(Res.string.file_preview_error_download_attachment)
    val downloadOpenAction = stringResource(Res.string.file_preview_action_open)
    val downloadOpenResultTerms =
        RaftAttachmentOpenResultTerms(
            downloadStopped = stringResource(Res.string.file_preview_download_stopped),
            unableToDownloadAttachment = downloadFailed,
            noAppCanOpenFile = stringResource(Res.string.file_preview_error_no_app),
            storageUnavailable = stringResource(Res.string.file_preview_error_storage_unavailable),
            downloadFailed = stringResource(Res.string.file_preview_download_failed),
            unableToOpenAttachment = stringResource(Res.string.file_preview_error_open_attachment),
        )
    val downloadScope = rememberCoroutineScope()
    fun toggleDesktopMode(from: String) {
        desktopModeChosen = !desktopModeChosen
        desktopModePreference?.write(desktopModeChosen)
        host.bridge.log("artifact_viewer_desktop_mode on=$desktopModeChosen from=$from")
    }
    val copiedMessage = stringResource(Res.string.common_copied)
    fun copyLink(url: String) {
        host.bridge.log("artifact_viewer_copy_link from=page")
        host.bridge.copyToPasteboard(url)
        host.bridge.toast(copiedMessage)
    }
    fun shareLink(url: String) {
        host.bridge.log("artifact_viewer_share_link from=page")
        downloadScope.launch {
            raftArtifactViewerShareLink(host.bridge, url, copiedMessage)
        }
    }
    val viewing = bodyState == RaftArtifactViewerBodyState.Viewing
    val displayTitle =
        header?.title?.ifBlank { null }
            ?: initialStandaloneTitle?.takeIf { shown.key == target.key }
            ?: untitled
    // Keep standalone iPad window title (Stage Manager / App Switcher) and restoration activity in sync.
    LaunchedEffect(standaloneWindow, host.storeScope.shellInstanceId, shown.id, addressed?.version, shown.version, displayTitle) {
        if (!standaloneWindow) return@LaunchedEffect
        raftPlatformUpdateStandaloneArtifactWindow(
            shellInstanceId = host.storeScope.shellInstanceId,
            artifactId = shown.id,
            version = addressed?.version ?: shown.version,
            title = displayTitle.takeIf { it != untitled },
        )
    }
    var floatingToMiniWindow by remember(params.toString()) { mutableStateOf(false) }
    DisposableEffect(inColumn, standaloneWindow, shown.key) {
        val windowKey = shown.key
        if (!inColumn && !standaloneWindow) {
            RaftFloatingWindowCoordinator.process.onArtifactEnteredFullScreen(windowKey)
        }
        onDispose {
            if (!inColumn && !standaloneWindow) {
                RaftFloatingWindowCoordinator.process.onArtifactFullScreenClosed(
                    windowKey = windowKey,
                    keepFloating = floatingToMiniWindow,
                )
            }
        }
    }
    // Only where its document's `hostMenu` named it ([documentFloatWindowOffered]): the page's ⋯ shows it only then.
    val canFloatWindow =
        floatWindowOffered &&
            documentFloatWindowOffered &&
            viewing &&
            scope != null &&
            activeSlotKey != null
    val canOpenInNewWindow =
        openInNewWindowOffered &&
            documentOpenInNewWindowOffered &&
            viewing &&
            scope != null
    fun openInNewWindow(from: String, versionOverride: Int? = null) {
        val currentScope = scope ?: return
        if (!openInNewWindowOffered || !viewing) return
        val opened =
            raftPlatformOpenArtifactInNewWindow(
                RaftStandaloneArtifactWindowRequest(
                    environmentId = currentScope.environmentId,
                    accountId = currentScope.accountId,
                    serverId = currentScope.serverId,
                    artifactId = shown.id,
                    canonicalArtifactId = shown.canonicalId,
                    version = versionOverride ?: addressed?.version ?: shown.version,
                    conversationId = conversationId,
                    title = displayTitle.takeIf { it != untitled },
                ),
            )
        if (opened) {
            host.bridge.log("artifact_viewer_open_in_new_window from=$from")
            closePage()
        }
    }
    fun minimizeToMiniWindow(from: String) {
        val currentScope = scope ?: return
        val slotKey = activeSlotKey ?: return
        if (inColumn || !viewing) return
        floatingToMiniWindow = true
        val entryTitle = header?.title?.ifBlank { untitled } ?: untitled
        val entryKind = header?.kind ?: build.raft.app.data.ArtifactKind.Other
        val env = host.sharedStores.apiEnvironmentStore.current()
        val addressedTarget = ArtifactLinkTarget(shown.id, addressed?.version ?: shown.version)
        val entryEmbeddedUrl =
            raftArtifactViewerWithHostDesktop(
                raftArtifactViewerEmbeddedPageUrl(
                    webBaseUrl,
                    addressedTarget,
                    conversationId,
                    bootHostHead,
                    langTag,
                    desktopModeOffered = documentDesktopModeOffered,
                    floatWindowOffered = documentFloatWindowOffered,
                    openInNewWindowOffered = documentOpenInNewWindowOffered,
                ),
                hostDesktop,
            )
        RaftFloatingWindowCoordinator.process.floatArtifactInMiniWindow(
            RaftFloatingArtifactWindow(
                artifactId = shown.id,
                canonicalId = shown.canonicalId,
                version = shown.version,
                title = entryTitle,
                kind = entryKind,
                scope = currentScope,
                conversationId = conversationId,
                hostHead = bootHostHead,
                langTag = langTag,
                keepAliveKey = slotKey,
                embeddedPageUrl = entryEmbeddedUrl,
                desktopMode = desktopMode,
                storeScope = host.openStoreScope ?: host.storeScope,
                environmentKey = "${env.webUrl}|${env.apiBaseUrl}",
            ),
        )
        host.bridge.log("artifact_viewer_float_window from=$from")
        closePage()
    }
    // One bar where the page draws it (`hostToolbar=1`, artin "双栏"): its toolbar has Back, the
    // title and this bar's items in its own ⋯. Otherwise (a web that does not, while loading, a
    // load error, unavailable) this bar has Back, the title, and a ⋮ with Desktop Mode / Float
    // window when offered; nothing shows twice.
    RaftArtifactViewerScreenFrame(
        title = displayTitle,
        // The bar's Back closes, unless the page's overlay is open: then it closes that first.
        onBack = { backIntercept.onBack(::closePage) },
        desktopMode = desktopMode.takeIf { desktopModeOffered && viewing },
        pageSaysItDrawsBar = pageDrawsBar,
        viewing = viewing,
        scopeKnown = scope != null,
        overlayHeaderOverContent = webOverlayHeader,
        actions =
            RaftArtifactViewerBarActions(
                onOpenInNewWindow = if (canOpenInNewWindow) ({ openInNewWindow("bar") }) else null,
                onToggleDesktopMode = { toggleDesktopMode("bar") },
                onMinimizeToFloat = if (canFloatWindow) ({ minimizeToMiniWindow("bar") }) else null,
            ),
    ) {
        val resolvedScope = scope
        when (bodyState) {
            RaftArtifactViewerBodyState.Unavailable -> RaftArtifactViewerUnavailable(onClose = ::closePage)
            is RaftArtifactViewerBodyState.Left -> Unit
            is RaftArtifactViewerBodyState.ReloadingFresh,
            is RaftArtifactViewerBodyState.RecoveringSession ->
                RaftArtifactViewerSplashCover(splashKinds, splashOpenedAt, desktopMode)
            RaftArtifactViewerBodyState.Viewing ->
                if (standaloneHydrating) {
                    RaftArtifactViewerSplashCover(splashKinds, splashOpenedAt, desktopMode, headerOverlaid = true)
                } else if (resolvedScope == null) {
                    if (!standaloneWindow) {
                        // An unknown viewer scope reuses nothing and keeps nothing: replace in place when
                        // standalone (or push over the shell and dismiss the column when inColumn) if a
                        // session and shell scope exist, else fall back to the browser and close this page.
                        LaunchedEffect(Unit) {
                            raftLogWarn(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_browser_fallback reason=no_scope")
                            val hasSession = runCatchingPreservingCancellation { authStore.readSession() }.getOrNull() != null
                            val configuredWebBaseUrl = standaloneSettingsWebBaseUrl(host.sharedStores.apiEnvironmentStore)
                            val openedInApp =
                                hasSession &&
                                    pager.openRaftOwnWebPage(
                                        rawUrl = pageUrl,
                                        storeScopeOverride = host.openStoreScope,
                                        activeWebBaseUrl = configuredWebBaseUrl,
                                        replaceCurrentPage = !inColumn,
                                    )
                            if (!openedInApp) {
                                host.bridge.openUrl(pageUrl, inBrowser = true)
                            }
                            if (!openedInApp || inColumn) {
                                closePage()
                            }
                        }
                    }
                } else {
                    key(params.toString(), webRetry) {
                        RaftArtifactViewerWebBody(
                            systemBack = systemBack,
                            backIntercept = backIntercept,
                            host = host,
                            scope = resolvedScope,
                            target = bodyTarget,
                            conversationId = conversationId,
                            opening = activeOpening,
                            hostHead = hostHead,
                            langTag = langTag,
                            useMultiSlot = useMultiSlot,
                            standaloneWindow = standaloneWindow,
                            initialSession = raftArtifactViewerInitialSessionForRetry(initialSession, webRetry),
                            pageUrl = embeddedPageUrl,
                            controller = controller,
                            desktopMode = desktopMode,
                            hostDesktop = hostDesktop,
                            hostExpanded = hostExpanded,
                            desktopModeOffered = documentDesktopModeOffered,
                            floatWindowOffered = documentFloatWindowOffered,
                            openInNewWindowOffered = documentOpenInNewWindowOffered,
                            retry = webRetry,
                            onRetry = {
                                webOverlayHeader = true
                                webRetry += 1
                            },
                            onStay = { next ->
                                if (raftArtifactViewerRereadsLatest(addressed, next)) latestReads += 1
                                addressed = next
                            },
                            onSwitch = { next ->
                                // In-page switch (title menu, botiverse/slock #15103, or Feed Artifact row,
                                // botiverse/slock #19730): the same viewer shows it now, its header from the
                                // cache until its summary is read (keyed by [shown]).
                                shown = next
                                addressed = null
                                header = RaftArtifactViewerMemory.cache.header(resolvedScope, next.canonicalId)
                            },
                            onDownload = { download ->
                                // A file the page saves, kept in the app as a browser keeps it
                                // (#proj-mobile:#202): never the page in the browser, where nobody is signed in.
                                downloadScope.launch {
                                    raftArtifactViewerSaveDownload(
                                        host = host,
                                        scope = resolvedScope,
                                        download = download,
                                        savedMessage = downloadSaved,
                                        savedToDownloadsMessage = downloadSavedToDownloads,
                                        alreadySavedMessage = downloadAlreadySaved,
                                        savedToFilesMessage = downloadSavedToFiles,
                                        failedMessage = downloadFailed,
                                        openActionLabel = downloadOpenAction,
                                        openResultTerms = downloadOpenResultTerms,
                                    )
                                }
                            },
                            onHostAction = { action, version ->
                                when (action) {
                                    RaftArtifactViewerHostAction.DesktopMode -> if (desktopModeOffered) toggleDesktopMode("page")
                                    // Copied by the App: the link built from this Artifact's id and the address's
                                    // version on the viewer's own web base (never anything the page sends).
                                    RaftArtifactViewerHostAction.CopyLink ->
                                        copyLink(raftArtifactViewerPageUrl(webBaseUrl, ArtifactLinkTarget(shown.id, version)))
                                    // Shared by the App (#16442, hostMenu=share-link): opens the native share sheet
                                    // for the Artifact's canonical link, falling back to clipboard copy on desktop.
                                    RaftArtifactViewerHostAction.ShareLink ->
                                        shareLink(raftArtifactViewerPageUrl(webBaseUrl, ArtifactLinkTarget(shown.id, version)))
                                    // Float window (dm:@artin:#175): hands off warm keep-alive slot to Mini-Window overlay.
                                    RaftArtifactViewerHostAction.FloatWindow ->
                                        if (canFloatWindow) minimizeToMiniWindow("page")
                                    // The column's Expand (#proj-mobile:#636): fills the row, or restores it. Its new
                                    // state reaches the page as `hostExpanded`, in place.
                                    RaftArtifactViewerHostAction.RowExpand -> columnExpand?.takeIf { it.shown }?.toggle()
                                    // Pop out into a dedicated iPadOS UIWindowScene (#proj-mobile:#742) and close this source viewer/pane.
                                    RaftArtifactViewerHostAction.OpenInNewWindow ->
                                        if (canOpenInNewWindow) openInNewWindow("page", versionOverride = version)
                                }
                            },
                            onPageDrawsBar = { pageDrawsBar = it },
                            onOverlayHeaderOverContent = { webOverlayHeader = it },
                            freshReloadAvailable = !freshReloadUsed,
                            splashKinds = splashKinds,
                            splashOpenedAt = splashOpenedAt,
                            onPageLoadStarted = ::splashStartsNowIfWaiting,
                            onHostClose = {
                                host.bridge.log(
                                    "artifact_viewer_left action=${RaftArtifactViewerNavigation.Close.logToken()} to=$RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT",
                                )
                                closePage()
                            },
                            onLeave = { navigation, to -> bodyState = RaftArtifactViewerBodyState.Left(navigation, to) },
                            onReloadFresh = { to ->
                                freshReloadUsed = true
                                bodyState = RaftArtifactViewerBodyState.ReloadingFresh(to)
                            },
                            accessTokenRefresher = accessTokenRefresher,
                            sessionRecoveryAvailable = { sessionRecovery.available(sessionRecoveryClock.elapsedNow().inWholeMilliseconds) },
                            onSessionLost = { to, recover, pageToken ->
                                if (recover && sessionRecovery.admit(sessionRecoveryClock.elapsedNow().inWholeMilliseconds)) {
                                    bodyState = RaftArtifactViewerBodyState.RecoveringSession(to, pageToken)
                                } else {
                                    // Signed out again within a minute of a recovery: say it, with Close.
                                    raftLogWarn(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_session_recover outcome=gave_up to=$to")
                                    bodyState = RaftArtifactViewerBodyState.Unavailable
                                }
                            },
                        )
                    }
                }
        }
    }
}

@Composable
private fun RaftArtifactViewerWebBody(
    /** Kept current with this body's WebView for the page's system Back. */
    systemBack: RaftArtifactViewerSystemBack,
    /** Kept current with this body's WebView for Back while the page's overlay is open. */
    backIntercept: RaftArtifactViewerBackIntercept,
    host: RaftArtifactViewerHost,
    scope: RaftArtifactViewerScope,
    /** The Artifact the viewer was opened on (what a new or kept document is routed to). */
    target: ArtifactLinkTarget,
    /** The conversation it was opened from (`hostConversation` in [pageUrl]); null: none. */
    conversationId: String?,
    /** Optional initial panel/comment opening (`?panel=comments&comment=...` / `#panel=comments`). */
    opening: RaftArtifactViewerOpening? = null,
    /**
     * The head the page's toolbar lines up with, now (`hostHead`, [raftArtifactViewerHostHeadHere]: the Artifact
     * column's, by the input in use; null: a page of its own). The one at open is in [pageUrl]; the address keeps
     * the current one ([raftArtifactViewerHostHeadScript]).
     */
    hostHead: Int?,
    langTag: String?,
    useMultiSlot: Boolean,
    standaloneWindow: Boolean = false,
    initialSession: StoredAuthSession?,
    pageUrl: String,
    controller: RaftWebViewController,
    desktopMode: Boolean,
    /** `hostDesktop` the address keeps ([raftArtifactViewerHostDesktopScript]); null: not offered. */
    hostDesktop: Boolean?,
    /** `hostExpanded` the address keeps ([raftArtifactViewerHostExpandedScript]); null: the row offers no Expand. */
    hostExpanded: Boolean? = null,
    /** Whether Desktop Mode was offered when this body was made: its document's `hostMenu` ([raftArtifactViewerHostMenu]). */
    desktopModeOffered: Boolean,
    /** Whether the float window was offered when this body was made: its document's `hostMenu` too. */
    floatWindowOffered: Boolean,
    /** Whether "Open in new window" was offered when this body was made: its document's `hostMenu` too. */
    openInNewWindowOffered: Boolean = false,
    retry: Int,
    onRetry: () -> Unit,
    onStay: (RaftArtifactViewerNavigation.Stay) -> Unit,
    /** The page moved to another Artifact in place ([raftArtifactViewerSwitchesInPlace]): the viewer shows that one. */
    onSwitch: (ArtifactLinkTarget) -> Unit,
    /** A file the page saves ([RaftWebViewDownload]). */
    onDownload: (RaftWebViewDownload) -> Unit,
    /** An App item in the page's own ⋯ (`#host=<name>`), with the version its address shows (null: the latest). */
    onHostAction: (action: RaftArtifactViewerHostAction, version: Int?) -> Unit,
    /** Whether the page now draws the only bar (`hostToolbar=1`, shown, no load error). */
    onPageDrawsBar: (Boolean) -> Unit,
    /** Whether the native header should overlay the WebView while [onPageDrawsBar] is still false. */
    onOverlayHeaderOverContent: (Boolean) -> Unit = {},
    /** One fresh load per open may replace a close ([raftArtifactViewerLeaveAction]). */
    freshReloadAvailable: Boolean,
    /** The loading splash's Artifact kind ([RaftArtifactSplashKindState]) and its opening ([RaftArtifactViewerSplashCover]). */
    splashKinds: RaftArtifactSplashKindState,
    splashOpenedAt: kotlin.time.TimeMark,
    /** A new document starts loading (the splash then counts from it, as the page's own does). */
    onPageLoadStarted: () -> Unit,
    /** Page's own Back (`#host=close`): closes the viewer while preserving the parked keep-alive slot. */
    onHostClose: () -> Unit,
    onLeave: (navigation: RaftArtifactViewerNavigation, to: String) -> Unit,
    onReloadFresh: (to: String) -> Unit,
    accessTokenRefresher: SettingsWebViewAccessTokenRefresher,
    /** Whether a sign-out of the page may still be recovered ([RaftArtifactViewerSessionRecoveryGuard]). */
    sessionRecoveryAvailable: () -> Boolean,
    /** The page signed itself out: [recover] it (reload once), or give up (Unavailable). */
    onSessionLost: (to: String, recover: Boolean, pageToken: String) -> Unit,
) {
    val authStore = remember(host) { host.sharedStores.authStore(host.storeScope) }
    val snapshot = rememberSettingsWebViewAuthSnapshot(authStore, host.sharedStores.authStore, initialSession = initialSession)
    val binding = rememberSettingsWebViewHostAuthBinding(snapshot, controller)
    val session = snapshot.session?.takeIf { it.user.id.trim() == scope.accountId }
    // Nothing is attached until the session is read: a new document needs it before it loads, and a
    // kept one is reused only with the session it was parked with.
    if (session == null) {
        // Nothing loads until the session is read: say so when it takes long (or never comes, e.g.
        // a session of another account than the viewer's scope).
        val readSession by rememberUpdatedState(snapshot.session)
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(RAFT_ARTIFACT_VIEWER_SLOW_LOAD_MS)
            // sessionRead=true here means a session of another account than the viewer's scope.
            raftLogWarn(
                RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
                "artifact_viewer_waiting_session elapsedMs=$RAFT_ARTIFACT_VIEWER_SLOW_LOAD_MS sessionRead=${readSession != null}",
            )
        }
        RaftArtifactViewerSplashCover(splashKinds, splashOpenedAt, desktopMode, headerOverlaid = true)
        return
    }
    // Resolve this Artifact's keep-alive slot (or promote a compatible shared prewarm slot in
    // multi-slot mode). A stale/unusable slot is dropped surgically without disturbing other parked
    // Artifacts in the LRU pool.
    val normalizedOpening = opening.normalizedOrNull()
    val keptResolution =
        remember(scope, target, useMultiSlot, normalizedOpening, standaloneWindow) {
            resolveRaftArtifactViewerKeptSlot(
                scope = scope,
                target = target,
                accessToken = session.accessToken,
                conversationId = conversationId,
                hostHead = hostHead,
                langTag = langTag,
                useMultiSlot = useMultiSlot,
                reloadIfShowsTarget = normalizedOpening?.commentId != null,
                desktopModeOffered = desktopModeOffered,
                floatWindowOffered = floatWindowOffered,
                openInNewWindowOffered = openInNewWindowOffered,
                standaloneWindow = standaloneWindow,
                onDroppedReason = { reason ->
                    if (reason.contains("embed_contract_missing")) {
                        raftLogWarn(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_kept_dropped reason=$reason")
                    } else {
                        raftLogInfo(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_kept_dropped reason=$reason")
                    }
                },
            )
        }
    val kept = keptResolution.document
    val showsTarget = keptResolution.showsTarget
    val promotedPrewarm = keptResolution.promotedPrewarm
    val src = kept?.src ?: pageUrl
    // The head height the document read as it booted (the web reads `hostHead` once per document): a kept one's is the
    // one asked for now (keptDocumentUsable), a new one's is in its first address.
    val documentHostHead = remember { if (kept != null) hostHead else raftArtifactViewerHostHeadIn(pageUrl) }
    // The Artifact the page shows: [target], then one it moved to in place (its title's menu).
    var shownTarget by remember { mutableStateOf<ArtifactLinkTarget>(target) }
    // Exact target + version currently shown in the page's address (tracks version picker & View latest).
    var latestAddressedTarget by remember { mutableStateOf<ArtifactLinkTarget>(target) }
    val activeSlotKey =
        raftArtifactViewerSlotKey(
            scope = scope,
            target = shownTarget,
            conversationId = conversationId,
            hostHead = documentHostHead,
            langTag = langTag,
            useMultiSlot = useMultiSlot,
            standaloneWindow = standaloneWindow,
        )
    // A rotation synced into the shown document: it is parked with this session.
    LaunchedEffect(session.accessToken, activeSlotKey) {
        RaftArtifactViewerMemory.cache.noteKeptSession(scope, session.accessToken, activeSlotKey)
    }
    // The input changed while it was shown (a mouse used, then a finger): the address follows it, but what the page
    // read (at boot, or again if it reloaded where it is: Desktop Mode on Android) is no longer known, so the
    // document is not kept for the next open, which loads one with its own head height.
    var hostHeadMoved by remember { mutableStateOf(false) }
    LaunchedEffect(hostHead) { if (!hostHeadMoved && hostHead != documentHostHead) hostHeadMoved = true }
    val loadWatchdog = remember { RaftWebViewLoadWatchdog(page = "artifact_viewer", url = src, retry = retry) }
    var platformLoadError by remember { mutableStateOf<String?>(null) }
    val loadError = raftArtifactViewerHasLoadError(platformLoadError = platformLoadError, watchdogShowsError = loadWatchdog.showsError)
    LaunchedEffect(loadError) {
        if (!loadError) return@LaunchedEffect
        // Drop only this Artifact's stalled/crashed slot so other healthy parked Artifacts survive.
        RaftArtifactViewerMemory.cache.forgetKeptDocument(scope, activeSlotKey)
        raftWebViewKeepAliveDrop(activeSlotKey)
    }
    var visible by remember { mutableStateOf(showsTarget) }
    var documentReady by remember { mutableStateOf(kept?.loaded == true) }
    var navigated by remember { mutableStateOf(kept == null || keptResolution.alreadyNavigated) }
    // Every top-level address (a load, or the web app's own history change). Only once the page has
    // shown this Artifact: before that a kept document is still on the warm route or the last one.
    var armed by remember { mutableStateOf(false) }
    var left by remember { mutableStateOf(false) }
    var closingForHostBack by remember { mutableStateOf(false) }
    var staleHostCloseUrl by remember { mutableStateOf(kept?.currentUrl?.takeIf(::raftArtifactViewerAsksHostClose)) }
    val currentOnStay by rememberUpdatedState(onStay)
    val currentOnSwitch by rememberUpdatedState(onSwitch)
    val currentOnDownload by rememberUpdatedState(onDownload)
    val currentOnHostClose by rememberUpdatedState(onHostClose)
    val currentOnLeave by rememberUpdatedState(onLeave)
    val currentOnReloadFresh by rememberUpdatedState(onReloadFresh)
    val currentOnSessionLost by rememberUpdatedState(onSessionLost)
    val currentSessionRecoveryAvailable by rememberUpdatedState(sessionRecoveryAvailable)
    // The token the page holds (the one it loaded with, then each push) and the App's: the evidence
    // a move to `/` is a sign-out, not a link.
    val pageTokens =
        remember {
            RaftArtifactViewerPageTokenTracker(session.accessToken, ProcessSettingsWebViewTokenClock, build.raft.app.data.defaultNowMillis())
        }
    val currentAppToken by rememberUpdatedState(session.accessToken)
    val currentOnHostAction by rememberUpdatedState(onHostAction)
    // A kept document that drew its own bar before (`hostToolbar=1` kept in its address): it showed an
    // Artifact already, says no `hostLoaded` now, and its bar is the only one from the first frame.
    // One only booted (the warm route) has drawn nothing yet: covered as a fresh load (#301, one bar).
    val keptDrewBar = remember(kept) { raftArtifactViewerKeptPageDrewBar(kept?.currentUrl) }
    // An already-rendered parked slot returning to its exact Artifact never flashes the loading cover,
    // even on older web builds that do not emit `hostToolbar=1`.
    val reusesLoadedTarget = kept != null && showsTarget && kept.loaded && keptResolution.renderedArtifact
    // The page said once (this document) that its toolbar is the only bar: a web build does not
    // change under a document, and the address may lose the marker for a moment while it routes.
    // Read from the kept address at once, not a frame later (no App bar flashed over the page's).
    var pageAcked by remember { mutableStateOf(keptDrewBar) }
    // The page said its content loaded (`hostLoaded=1`, #302): the App's splash plays its ending
    // from then, and is gone after it ([splashEnded]).
    var pageLoadedAt by remember { mutableStateOf<kotlin.time.TimeMark?>(null) }
    var splashEnded by remember { mutableStateOf(false) }
    // The last address seen (keeps `hostDesktop` current, takes a handled `#host=<name>` off).
    var address by remember { mutableStateOf(kept?.currentUrl?.let(::raftArtifactViewerStripCloseFragment).orEmpty()) }
    // A `#host=<name>` address being handled: its fragment is taken off first, then the App acts
    // (Desktop Mode reloads the document on Android: at the address without it, never asking again).
    var pendingHostAction by remember { mutableStateOf<Pair<RaftArtifactViewerHostAction, String>?>(null) }
    // The last one handled: the same address again (a platform's second callback, or before it
    // was taken off) is the same tap.
    var handledHostActionUrl by remember { mutableStateOf<String?>(null) }
    var handledHostActionAt by remember { mutableStateOf(kotlin.time.TimeSource.Monotonic.markNow()) }
    var handledHostActionCleared by remember { mutableStateOf(true) }
    val currentFreshReloadAvailable by rememberUpdatedState(freshReloadAvailable)
    val attachedAt = remember { kotlin.time.TimeSource.Monotonic.markNow() }
    val inColumn = LocalRaftArtifactViewerInColumn.current
    // A message or person profile the page asks the App to open (`#host=open&to=…`,
    // `hostOpen=message,person`; the page stays on the Artifact), being handled: the whitelisted
    // target (null: not one the App takes) and the fragment the address had before.
    var pendingHostOpen by remember { mutableStateOf<Pair<RaftArtifactViewerHostOpenTarget?, String>?>(null) }
    var hashBeforeHostRequest by remember { mutableStateOf("") }
    // #proj-workspace:#512: the page's landscape request (phones only; RaftHost `viewport:orientation`).
    val hostCapabilities = remember { raftArtifactViewerHostCapabilities(raftPlatformIsPhone()) }
    val landscapeApplier = rememberRaftLandscapeLockApplier()
    val orientation =
        remember(landscapeApplier) {
            val owner = Any()
            RaftArtifactViewerOrientationState(
                supported = RAFT_HOST_CAPABILITY_VIEWPORT_ORIENTATION in hostCapabilities,
                lock = { landscape ->
                    host.bridge.log("artifact_viewer_orientation landscape=$landscape")
                    RaftLandscapeLock.set(owner, landscape, landscapeApplier)
                },
            )
        }
    // Restored whenever the viewer leaves composition (popped, closed, re-keyed): never stuck in landscape.
    DisposableEffect(orientation) { onDispose { orientation.dispose() } }
    // Back while the page's overlay is open: this body's own session (owner token), as System Back's.
    val backInterceptOwner = remember { Any() }
    DisposableEffect(backIntercept, backInterceptOwner) {
        backIntercept.attach(backInterceptOwner)
        onDispose { backIntercept.detach(backInterceptOwner) }
    }
    // The page's document state the App mirrors (landscape asked, overlay open) starts again.
    fun onPageDocumentReset() {
        orientation.onDocumentReset()
        backIntercept.onDocumentReset(backInterceptOwner)
    }
    fun onAddress(url: String, fromPlatform: Boolean = true) {
        if (left || closingForHostBack) return
        if (staleHostCloseUrl != null) {
            if (url == staleHostCloseUrl) {
                onAddress(raftArtifactViewerStripCloseFragment(url), fromPlatform = false)
                return
            } else if (fromPlatform && !raftArtifactViewerAsksHostClose(url)) {
                staleHostCloseUrl = null
            }
        }
        address = url
        if (!pageAcked && raftArtifactViewerPageDrawsHostBar(url)) {
            pageAcked = true
            raftLogInfo(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_page_bar on=true")
        }
        val hostAction = raftArtifactViewerHostAction(url)
        val asksOpen = raftArtifactViewerAsksHostOpen(url)
        val asksClose = raftArtifactViewerAsksHostClose(url)
        if (hostAction == null && !asksOpen && !asksClose) {
            handledHostActionCleared = true
            hashBeforeHostRequest = url.substringAfter('#', "")
        } else if (
            !asksClose &&
            pendingHostAction == null && pendingHostOpen == null &&
            raftArtifactViewerHostActionIsNew(
                url = url,
                handledUrl = handledHostActionUrl,
                handledCleared = handledHostActionCleared,
                sinceHandledMs = handledHostActionAt.elapsedNow().inWholeMilliseconds,
            )
        ) {
            handledHostActionUrl = url
            handledHostActionAt = kotlin.time.TimeSource.Monotonic.markNow()
            handledHostActionCleared = false
            if (hostAction != null) {
                pendingHostAction = hostAction to url
            } else {
                pendingHostOpen = raftArtifactViewerHostOpenTarget(url, scope.webOrigin) to hashBeforeHostRequest
            }
        }
        val addressNavigation = raftArtifactViewerNavigation(url, scope.webOrigin, shownTarget.id)
        val switched = if (armed) raftArtifactViewerSwitchesInPlace(addressNavigation, conversationId, inColumn = inColumn) else null
        if (switched != null) {
            // In-page move to another Artifact (title menu or Feed Artifact row): the same document,
            // now on [switched]. Nothing is waited for (the page writes no `hostLoaded=1` after this
            // move) and the splash state stays as it is.
            raftLogInfo(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_switched where=in_place version=${switched.version ?: "latest"}")
            val previousSlotKey =
                raftArtifactViewerSlotKey(scope, shownTarget, conversationId, documentHostHead, langTag, useMultiSlot, standaloneWindow)
            val nextSlotKey =
                raftArtifactViewerSlotKey(scope, switched, conversationId, documentHostHead, langTag, useMultiSlot, standaloneWindow)
            shownTarget = switched
            latestAddressedTarget = switched
            // Another Artifact in the same document: it asks for its own orientation (B never keeps A's landscape).
            onPageDocumentReset()
            if (previousSlotKey != nextSlotKey) {
                RaftArtifactViewerMemory.cache.forgetSlotMetadataOnly(scope, previousSlotKey)
            }
            RaftArtifactViewerMemory.cache.rememberKeptDocument(
                scope,
                switched,
                raftArtifactViewerEmbeddedPageUrl(host.webBaseUrl, switched, conversationId, documentHostHead, langTag, desktopModeOffered = desktopModeOffered, floatWindowOffered = floatWindowOffered, openInNewWindowOffered = openInNewWindowOffered),
                currentAppToken,
                slotKey = nextSlotKey,
                renderedArtifact = true,
            )
            RaftArtifactViewerMemory.cache.noteKeptBoot(scope, conversationId, documentHostHead, langTag, slotKey = nextSlotKey)
            currentOnSwitch(switched)
        }
        when (val navigation = if (switched != null) raftArtifactViewerNavigation(url, scope.webOrigin, switched.id) else addressNavigation) {
            is RaftArtifactViewerNavigation.Stay -> {
                // Only for this Artifact, once the page is on it (a kept page's address may still be the last one's).
                if (pageLoadedAt == null && navigated && raftArtifactViewerPageSaysLoaded(url)) {
                    pageLoadedAt = kotlin.time.TimeSource.Monotonic.markNow()
                    raftLogInfo(
                        RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
                        "artifact_viewer_page_loaded sinceSplashOpenedMs=${splashOpenedAt.elapsedNow().inWholeMilliseconds}",
                    )
                }
                armed = true
                latestAddressedTarget = ArtifactLinkTarget(shownTarget.id, navigation.version)
                currentOnStay(navigation)
            }
            // Off the web origin never loads here: the origin lock blocks it (onNavigationBlocked).
            RaftArtifactViewerNavigation.Ignore, is RaftArtifactViewerNavigation.SystemBrowser -> Unit
            else -> {
                val sessionLossEvident =
                    pageTokens.sessionLossEvident(currentToken = currentAppToken, nowMs = build.raft.app.data.defaultNowMillis())
                if (raftArtifactViewerShouldHandleLeaveAddress(armed, navigation, url, sessionLossEvident)) {
                    if (
                        armed &&
                        navigation == RaftArtifactViewerNavigation.Close &&
                        raftArtifactViewerIsHostCloseOnArtifact(url, scope.webOrigin, shownTarget.id)
                    ) {
                        // Normal top-left Back from the page's toolbar (`#host=close`) while still
                        // on this Artifact: clear the fragment before closing so the parked WebView
                        // stays warm in multi-slot keep-alive (matching native Back / KEYCODE_BACK)
                        // instead of dropping it.
                        closingForHostBack = true
                        controller.evaluateJavaScript(
                            raftArtifactViewerHostCloseTakenScript(scope.webOrigin, hashBeforeHostRequest),
                        )
                        currentOnHostClose()
                    } else {
                        left = true
                        val to = raftArtifactViewerLogDestination(url)
                        val action =
                            raftArtifactViewerLeaveAction(
                                navigation = navigation,
                                url = url,
                                reusedKept = kept != null,
                                sinceShownMs = attachedAt.elapsedNow().inWholeMilliseconds,
                                reloadAvailable = currentFreshReloadAvailable,
                                sessionLossEvident = sessionLossEvident,
                                sessionRecoveryAvailable = currentSessionRecoveryAvailable(),
                            )
                        when (action) {
                            RaftArtifactViewerLeaveAction.ReloadFresh -> currentOnReloadFresh(to)
                            RaftArtifactViewerLeaveAction.Leave -> currentOnLeave(navigation, to)
                            RaftArtifactViewerLeaveAction.RecoverSession -> currentOnSessionLost(to, true, pageTokens.pageToken)
                            RaftArtifactViewerLeaveAction.SessionLost -> currentOnSessionLost(to, false, pageTokens.pageToken)
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { kept?.currentUrl?.let { onAddress(raftArtifactViewerStripCloseFragment(it), fromPlatform = false) } }
    LaunchedEffect(documentReady, staleHostCloseUrl) {
        if (documentReady && staleHostCloseUrl != null) {
            controller.evaluateJavaScript(raftArtifactViewerHostCloseTakenScript(scope.webOrigin, ""))
            kotlinx.coroutines.delay(RAFT_ARTIFACT_VIEWER_HOST_ACTION_REPEAT_MS)
            staleHostCloseUrl = null
        }
    }
    val currentOnPageLoadStarted by rememberUpdatedState(onPageLoadStarted)
    LaunchedEffect(Unit) {
        RaftArtifactOpenTrace.mark(
            "webview_attach",
            "kept=${kept != null} showsTarget=$showsTarget promotedPrewarm=$promotedPrewarm " +
                "reloaded=${kept == null || !showsTarget} multislot=$useMultiSlot",
        )
        if (kept == null) {
            RaftArtifactViewerMemory.cache.rememberKeptDocument(
                scope,
                target,
                pageUrl,
                session.accessToken,
                slotKey = activeSlotKey,
                renderedArtifact = false,
            )
            // What this new document latches (`hostConversation`, `hostHead`, and `lang` in its first address).
            RaftArtifactViewerMemory.cache.noteKeptBoot(scope, conversationId, documentHostHead, langTag, slotKey = activeSlotKey)
            // A new document: the page's splash counts from its navigation, so the App's does too.
            currentOnPageLoadStarted()
        }
    }
    val injected =
        remember(scope, session.accessToken, binding?.webViewGeneration, desktopMode, standaloneWindow) {
            raftArtifactViewerInjectedScript(
                scope.webOrigin,
                raftArtifactViewerSessionScript(scope, session, binding, includeLastServerSlug = !standaloneWindow),
                desktopMode,
            )
        }
    LaunchedEffect(documentReady, navigated) {
        if (!documentReady || navigated) return@LaunchedEffect
        val script =
            raftArtifactViewerNavigateScript(
                scope.webOrigin,
                settingsWebViewAuthStorageJavaScript(session, binding, includeLastServerSlug = !standaloneWindow),
                target,
                conversationId,
                hostHead,
                langTag,
                opening,
                desktopModeOffered = desktopModeOffered,
                floatWindowOffered = floatWindowOffered,
                openInNewWindowOffered = openInNewWindowOffered,
            )
        if (controller.evaluateJavaScript(script)) {
            // The kept page routes to this Artifact now: its splash counts from here, so the App's does too.
            currentOnPageLoadStarted()
            // The routed page now holds this session's token.
            pageTokens.onDocumentLoaded(session.accessToken, build.raft.app.data.defaultNowMillis())
            navigated = true
            RaftArtifactViewerMemory.cache.rememberKeptDocument(
                scope,
                target,
                pageUrl,
                session.accessToken,
                slotKey = activeSlotKey,
                renderedArtifact = false,
            )
            RaftArtifactOpenTrace.mark("viewer_nav_started", "where=page")
        }
    }
    var appliedKeptOpening by remember { mutableStateOf(false) }
    LaunchedEffect(documentReady, navigated, kept, showsTarget, normalizedOpening) {
        val panel = normalizedOpening?.takeIf { it.commentId == null }?.panel ?: return@LaunchedEffect
        if (appliedKeptOpening || kept == null || !showsTarget || !documentReady || !navigated) return@LaunchedEffect
        val script = raftArtifactViewerOpenPanelScript(scope.webOrigin, panel)
        if (script.isNotEmpty() && controller.evaluateJavaScript(script)) {
            appliedKeptOpening = true
        }
    }
    LaunchedEffect(navigated) { if (navigated && kept != null) visible = true }
    // `hostDesktop` in the page's address follows Desktop Mode (and comes back if a route dropped
    // it); a handled `#host=<name>` is taken off.
    LaunchedEffect(pendingHostAction) {
        val (action, url) = pendingHostAction ?: return@LaunchedEffect
        val nextHostDesktop = raftArtifactViewerHostDesktopAfterAction(action, hostDesktop)
        if (controller.evaluateJavaScript(raftArtifactViewerHostDesktopScript(scope.webOrigin, nextHostDesktop, clearHostAction = true))) {
            handledHostActionCleared = true
        }
        host.bridge.log("artifact_viewer_host_action action=${action.wireName}")
        val shown = raftArtifactViewerNavigation(url, scope.webOrigin, shownTarget.id) as? RaftArtifactViewerNavigation.Stay
        currentOnHostAction(action, shown?.version)
        pendingHostAction = null
    }
    LaunchedEffect(pendingHostOpen) {
        val (openTarget, hashBefore) = pendingHostOpen ?: return@LaunchedEffect
        // The request comes off the address (the fragment it had goes back): the page never left the Artifact.
        if (controller.evaluateJavaScript(raftArtifactViewerHostOpenTakenScript(scope.webOrigin, hashBefore))) {
            handledHostActionCleared = true
        }
        when (openTarget) {
            null -> host.bridge.log("artifact_viewer_host_open result=dropped reason=untrusted_target")
            is RaftArtifactViewerHostOpenTarget.Message ->
                if (inColumn) {
                    // The wide layout's Artifact column closes for it, as when the page routed to the message itself.
                    host.bridge.log("artifact_viewer_host_open result=column_closes")
                    left = true
                    currentOnLeave(RaftArtifactViewerNavigation.OpenMessage(openTarget.url), raftArtifactViewerLogDestination(openTarget.url))
                } else if (standaloneWindow) {
                    // Standalone iPad Artifact window: deliver the message link and foreground an existing main shell
                    // without closing the Artifact window (#proj-mobile:#742).
                    host.bridge.log("artifact_viewer_host_open result=foreground_main_shell to=${raftArtifactViewerLogDestination(openTarget.url)}")
                    RaftMessageLinkIngress.accept(openTarget.url, "artifact_viewer", scope.webOrigin)
                    raftPlatformForegroundMainShellForServer(scope.serverId)
                } else {
                    // Over the viewer, which stays as it is: Back from the conversation returns to this Artifact.
                    host.bridge.log("artifact_viewer_host_open result=opened_over to=${raftArtifactViewerLogDestination(openTarget.url)}")
                    RaftMessageLinkIngress.accept(openTarget.url, "artifact_viewer", scope.webOrigin)
                }
            is RaftArtifactViewerHostOpenTarget.Person -> {
                val person = openTarget.person
                val resolvedServerId = raftArtifactViewerResolveHostOpenPersonServerId(person, scope, session)
                if (resolvedServerId == null) {
                    host.bridge.log("artifact_viewer_host_open_person result=dropped reason=server_not_joined")
                } else {
                    val opened =
                        host.pager.openRaftArtifactActorProfilePage(
                            actorId = person.actorId,
                            kind = person.kind,
                            serverId = resolvedServerId,
                            sharedStores = host.sharedStores,
                            storeScope = host.openStoreScope ?: host.storeScope,
                            instancePrefix = "artifact-viewer",
                        )
                    host.bridge.log(
                        "artifact_viewer_host_open_person result=${if (opened) "opened_over" else "skipped"} kind=${person.kind.name.lowercase()}",
                    )
                }
            }
        }
        pendingHostOpen = null
    }
    LaunchedEffect(visible, address, hostDesktop) {
        if (!visible || address.isBlank() || pendingHostAction != null) return@LaunchedEffect
        if (raftArtifactViewerNavigation(address, scope.webOrigin, shownTarget.id) !is RaftArtifactViewerNavigation.Stay) return@LaunchedEffect
        if (raftArtifactViewerAddressSaysDesktop(address, hostDesktop)) return@LaunchedEffect
        controller.evaluateJavaScript(raftArtifactViewerHostDesktopScript(scope.webOrigin, hostDesktop))
    }
    // `hostExpanded` follows the row's Expand (pressed, pressed again, Back, another Artifact opened) and comes back if
    // a route dropped it: replaced in place, never a reload.
    LaunchedEffect(visible, address, hostExpanded) {
        if (!visible || address.isBlank() || pendingHostAction != null) return@LaunchedEffect
        if (raftArtifactViewerNavigation(address, scope.webOrigin, shownTarget.id) !is RaftArtifactViewerNavigation.Stay) return@LaunchedEffect
        if (raftArtifactViewerAddressSaysExpanded(address, hostExpanded)) return@LaunchedEffect
        controller.evaluateJavaScript(raftArtifactViewerHostExpandedScript(scope.webOrigin, hostExpanded))
    }
    // `hostHead` too follows the input in use (a mouse used, then a finger) and comes back if a route dropped it.
    LaunchedEffect(visible, address, hostHead) {
        if (!visible || address.isBlank() || pendingHostAction != null) return@LaunchedEffect
        if (raftArtifactViewerNavigation(address, scope.webOrigin, shownTarget.id) !is RaftArtifactViewerNavigation.Stay) return@LaunchedEffect
        if (raftArtifactViewerAddressSaysHostHead(address, hostHead)) return@LaunchedEffect
        controller.evaluateJavaScript(raftArtifactViewerHostHeadScript(scope.webOrigin, hostHead))
    }
    val drawsBar = pageAcked && visible && !loadError
    // #301: one loader. The App's splash covers the page until the page says its content loaded
    // (`hostLoaded=1`) and plays its ending; an older web that never says so is shown at the fallback
    // (it drew its bar, `hostToolbar=1`, by then: its own splash, on the same clock, or its content).
    var documentReadyAt by remember { mutableStateOf<kotlin.time.TimeMark?>(null) }
    LaunchedEffect(documentReady) { documentReadyAt = if (documentReady) kotlin.time.TimeSource.Monotonic.markNow() else null }
    // A kept document is loaded already (no new load to finish): its fallback counts from when it shows.
    var keptShownAt by remember { mutableStateOf<kotlin.time.TimeMark?>(null) }
    LaunchedEffect(visible) { if (visible && kept != null && keptShownAt == null) keptShownAt = kotlin.time.TimeSource.Monotonic.markNow() }
    val coverFallbackFrom = documentReadyAt ?: keptShownAt
    var coverFallbackTick by remember { mutableStateOf(0) }
    LaunchedEffect(coverFallbackFrom) {
        if (coverFallbackFrom == null) return@LaunchedEffect
        kotlinx.coroutines.delay(RAFT_ARTIFACT_VIEWER_SPLASH_FALLBACK_MS)
        coverFallbackTick += 1
    }
    val loadingIndicator =
        raftArtifactViewerLoadingIndicator(
            RaftArtifactViewerOpenState(
                sessionRead = true,
                documentShown = visible,
                reusesKeptPage = kept != null && (keptDrewBar || reusesLoadedTarget),
                loadError = loadError,
                sinceDocumentReadyMs = coverFallbackFrom?.elapsedNow()?.inWholeMilliseconds.also { coverFallbackTick },
                pageLoaded = pageLoadedAt != null,
                splashEnded = splashEnded,
                pageDrawsBar = drawsBar,
            )
        )
    LaunchedEffect(loadingIndicator) {
        raftLogInfo(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_loading_indicator shown=${loadingIndicator.logToken}")
    }
    val overlayHeader =
        !loadError && (drawsBar || loadingIndicator == RaftArtifactViewerLoadingIndicator.AppSplash || !visible)
    val currentOnPageDrawsBar by rememberUpdatedState(onPageDrawsBar)
    val currentOnOverlayHeader by rememberUpdatedState(onOverlayHeaderOverContent)
    LaunchedEffect(drawsBar) { currentOnPageDrawsBar(drawsBar) }
    LaunchedEffect(overlayHeader) { currentOnOverlayHeader(overlayHeader) }
    DisposableEffect(Unit) {
        onDispose {
            currentOnPageDrawsBar(false)
        }
    }
    // Diagnostics: a load still covered after a while, and what the page reached when it closes.
    val latestState by rememberUpdatedState(
        "kept=${kept != null} showsTarget=$showsTarget visible=$visible documentReady=$documentReady " +
            "navigated=$navigated loadError=$loadError session=true multislot=$useMultiSlot"
    )
    val currentActiveSlotKey by rememberUpdatedState(activeSlotKey)
    val currentLatestAddressedTarget by rememberUpdatedState(latestAddressedTarget)
    val currentLeft by rememberUpdatedState(left)
    val currentLoadError by rememberUpdatedState(loadError)
    val currentVisible by rememberUpdatedState(visible)
    val currentDocumentReady by rememberUpdatedState(documentReady)
    val currentNavigated by rememberUpdatedState(navigated)
    val currentHostHeadMoved by rememberUpdatedState(hostHeadMoved)
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(RAFT_ARTIFACT_VIEWER_SLOW_LOAD_MS)
        if (!currentLoadError && (!currentVisible || !currentDocumentReady)) {
            raftLogWarn(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_load_slow elapsedMs=$RAFT_ARTIFACT_VIEWER_SLOW_LOAD_MS $latestState")
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            raftLogInfo(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_closed $latestState")
            RaftArtifactViewerPrewarmSignal.noteViewerClosed()
            // Refresh server-synced Artifact review draft summaries after closing the viewer so
            // any draft added, edited, submitted, or discarded in the WebView updates the Drafts
            // badge and inline Drafts list promptly (#proj-workspace:#508). Only act while the
            // same signed-in account is still active (guarding against sign-out / account switch).
            val liveScope = host.scope()
            if (liveScope != null && liveScope.accountId == scope.accountId) {
                host.sharedStores.artifactReviewDraftsStore.invalidateServer(scope.serverId)
                if (liveScope == scope && appShellArtifactsShown(host.sharedStores.serverFeatureFlags, scope.serverId)) {
                    host.sharedStores.artifactReviewDraftsStore.refresh(
                        accountId = scope.accountId,
                        serverId = scope.serverId,
                        force = true,
                    )
                }
            }
            // Keep-alive parks this page's WebView right as it leaves composition: align cache metadata with
            // the document actually parked under [currentActiveSlotKey], and never leave an un-embedded or
            // stale-scope document parked in keep-alive.
            val slotKey = currentActiveSlotKey
            if (standaloneWindow) {
                // Standalone iPad Artifact windows own their scene lifecycle: drop their slot on dispose
                // so closed windows never occupy the main window's LRU WebView pool (#proj-mobile:#742).
                RaftArtifactViewerMemory.cache.forgetKeptDocument(scope, slotKey)
                raftWebViewKeepAliveDrop(slotKey)
                return@onDispose
            }
            val parked = raftWebViewKeptDocument(slotKey) ?: return@onDispose
            if (liveScope != scope) {
                if (liveScope == null || liveScope.accountSubject != scope.accountSubject) {
                    RaftArtifactViewerMemory.clear()
                    raftWebViewKeepAliveClear()
                } else {
                    RaftArtifactViewerMemory.cache.forgetKeptDocument(scope, slotKey)
                    raftWebViewKeepAliveDrop(slotKey)
                }
                return@onDispose
            }
            if (!raftArtifactViewerKeptDocumentHasEmbedContract(parked)) {
                raftLogWarn(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_kept_dropped reason=dispose_embed_contract_missing")
                RaftArtifactViewerMemory.cache.forgetKeptDocument(scope, slotKey)
                raftWebViewKeepAliveDrop(slotKey)
            } else if (currentHostHeadMoved) {
                raftLogInfo(RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG, "artifact_viewer_kept_dropped reason=head_changed_while_shown")
                RaftArtifactViewerMemory.cache.forgetKeptDocument(scope, slotKey)
                raftWebViewKeepAliveDrop(slotKey)
            } else if (!currentLeft && !currentLoadError && currentVisible && currentNavigated) {
                val effectiveTarget = currentLatestAddressedTarget
                RaftArtifactViewerMemory.cache.rememberKeptDocument(
                    scope,
                    effectiveTarget,
                    raftArtifactViewerEmbeddedPageUrl(host.webBaseUrl, effectiveTarget, conversationId, documentHostHead, langTag, desktopModeOffered = desktopModeOffered, floatWindowOffered = floatWindowOffered, openInNewWindowOffered = openInNewWindowOffered),
                    currentAppToken,
                    slotKey = slotKey,
                    renderedArtifact = true,
                )
                RaftArtifactViewerMemory.cache.noteKeptBoot(scope, conversationId, documentHostHead, langTag, slotKey = slotKey)
            }
        }
    }
    val insetMode = rememberRaftArtifactWebViewInsetMode()
    val safeAreaPolicy = remember(raftWebViewNeedsHostBottomInsets) {
        raftArtifactViewerSafeAreaPolicy(hostPadsWebView = raftWebViewNeedsHostBottomInsets)
    }
    // Whenever the pager's page disappears: covered by another page, or its host lifecycle below
    // RESUMED (the App in the background, but also a pause while it stays on screen: a system
    // dialog, multi-window focus elsewhere on Android, the App inactive on iOS). Auto then; landscape
    // again once the page appears.
    val orientationPageShown = rememberRaftPagerAppeared(host.pager)
    LaunchedEffect(orientation, orientationPageShown) { orientation.onPageShownChanged(orientationPageShown) }
    // The error view replaces the WebView: its document is gone.
    LaunchedEffect(orientation, loadError) { if (loadError) onPageDocumentReset() }
    SideEffect {
        backIntercept.update(backInterceptOwner) { id ->
            controller.evaluateJavaScript(raftArtifactViewerHostBackScript(scope.webOrigin, id))
        }
    }
    // System Back: this body's own session (owner token), anchored at the WebView's history index
    // ([RaftArtifactViewerSystemBack]); nothing is written during composition, so an old body's
    // dispose after a re-key never clears the new body's values.
    val systemBackOwner = remember { Any() }
    DisposableEffect(systemBack, systemBackOwner) {
        systemBack.attach(systemBackOwner)
        onDispose { systemBack.detach(systemBackOwner) }
    }
    val systemBackPageReady = documentReady && armed && !loadError && !left
    SideEffect {
        systemBack.update(systemBackOwner, systemBackPageReady) {
            controller.evaluateJavaScript(raftArtifactViewerHistoryBackScript(scope.webOrigin))
        }
    }
    // The last navigation state, read again once the body arms (a kept document already on this
    // Artifact may send no new state after that).
    var lastNavigationState by remember { mutableStateOf<RaftWebViewNavigationState?>(null) }
    fun noteHistory(state: RaftWebViewNavigationState) {
        val sessionEntry = armed && raftArtifactViewerNavigation(state.url, scope.webOrigin, shownTarget.id) is RaftArtifactViewerNavigation.Stay
        systemBack.onHistory(systemBackOwner, state.historyIndex, sessionEntry)
    }
    LaunchedEffect(armed) { if (armed) lastNavigationState?.let(::noteHistory) }
    // The page, and over it the App's splash while it covers the page (one loader at a time).
    Box(Modifier.fillMaxSize()) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(RaftColor.Canvas),
    ) {
        if (!loadError) RaftSandboxWebView(
            url = src,
            modifier = Modifier.fillMaxSize().alpha(if (visible) 1f else 0f),
            allowScripts = true,
            allowNavigation = true,
            domStorageEnabled = true,
            // Desktop Mode: Android reloads the document at its current address with the desktop
            // viewport (the version shown stays); iOS re-zooms the page in place.
            useWideViewPort = desktopMode,
            cacheEnabled = true,
            ephemeral = raftPlatformUsesEphemeralAuthWebView(),
            injectedJavaScript = injected,
            // Rule 3 (see raftArtifactViewerWebViewConfig): phones only, the top-level web page only,
            // `viewport:orientation` and the back kinds only; every other kind the page posts is dropped.
            hostEventsEnabled = raftArtifactViewerHostEventsEnabled(hostCapabilities),
            hostCapabilities = hostCapabilities,
            hostAcceptedKinds = RAFT_ARTIFACT_VIEWER_ACCEPTED_HOST_KINDS,
            onHostMessage = { kind, payload ->
                orientation.onHostMessage(kind, payload) || backIntercept.onHostMessage(backInterceptOwner, kind, payload)
            },
            controller = controller,
            allowedNavigationSchemes = setOf("http", "https"),
            mainFrameOrigin = scope.webOrigin,
            // The content frame (desktop declares it; see RaftWebViewConfig.frameHosts).
            frameHosts = setOf(ARTIFACT_CONTENT_DOMAIN),
            keepAliveKey = activeSlotKey,
            diagnosticsSurface = RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE,
            // #proj-workspace:#360: pinch-to-zoom stays available outside Desktop Mode too.
            allowPinchZoom = true,
            // #wg-mobile-sync:#242: keep desktop's heavyweight SwingPanel tucked behind Compose's
            // AppSplash until the cover ends so the splash is visible instead of a blank panel.
            coverActive = loadingIndicator == RaftArtifactViewerLoadingIndicator.AppSplash,
            backgroundArgb = RaftColor.Canvas.toArgb(),
            persistBackgroundAfterPaint = true,
            androidInsetMode = insetMode,
            safeAreaPolicy = safeAreaPolicy,
            audioCaptureAllowedOrigin = scope.webOrigin,
            loadWatchdog = loadWatchdog,
            onLoadCommit = {
                // A new document: it holds the token its injected session wrote.
                onPageDocumentReset()
                // Its history is anchored afresh on its next armed session entry.
                lastNavigationState = null
                systemBack.onDocumentReset(systemBackOwner)
                platformLoadError = null
                pageTokens.onDocumentLoaded(currentAppToken, build.raft.app.data.defaultNowMillis())
                visible = true
                RaftArtifactOpenTrace.mark("webview_commit")
            },
            onLoadSuccess = {
                platformLoadError = null
                visible = true
                documentReady = true
                RaftArtifactOpenTrace.mark("webview_page_finished")
            },
            onLoadFailure = { reason ->
                val normalized = reason.trim().ifBlank { "webview_load_failed" }
                onPageDocumentReset()
                visible = false
                documentReady = false
                platformLoadError = normalized
                raftLogWarn(
                    RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
                    "artifact_viewer_load_failed reason=${normalized.take(64)}",
                )
            },
            onUrlChange = { onAddress(it) },
            onNavigationStateChange = { state ->
                if (state.isLoading && state.progress == 0) {
                    RaftArtifactOpenTrace.mark("webview_page_started")
                    // A new document starts (Android has no commit event here): it asks again.
                    onPageDocumentReset()
                }
                // iOS sees the web app's own history changes only here (its URL poll).
                if (state.url.isNotBlank()) onAddress(state.url)
                // After the address: the entry the state names is then known to be this session's or not.
                lastNavigationState = state
                noteHistory(state)
            },
            onNavigationBlocked = { blocked ->
                // Rule 2: off the web origin never loads here; a new window the page asked for is
                // routed as a link ([raftArtifactViewerBlockedNavigationTarget]).
                val configuredWebBaseUrl = standaloneSettingsWebBaseUrl(host.sharedStores.apiEnvironmentStore)
                fun openExternallyRespectingAppStore(targetUrl: String) {
                    if (
                        raftPlatformFollowsAppStoreBillingRules() &&
                        raftUrlIsAppStoreRestrictedPurchaseUrl(targetUrl, configuredWebBaseUrl)
                    ) {
                        host.bridge.logWarn("artifact_viewer_appstore_purchase_blocked url=${raftOwnWebUrlForLog(targetUrl)}")
                        if (raftUrlIsOwnBillingPath(targetUrl, configuredWebBaseUrl)) {
                            host.pager.openSettingsBillingPage(host.storeScope)
                        }
                        return
                    }
                    host.bridge.openUrl(targetUrl, inBrowser = true)
                }
                when (val routed = raftArtifactViewerBlockedNavigationTarget(blocked, scope.webOrigin, shownTarget.id)) {
                    is RaftArtifactViewerBlockedTarget.RaftWebPage ->
                        if (!host.pager.openRaftOwnWebPage(routed.url, host.openStoreScope, activeWebBaseUrl = configuredWebBaseUrl)) {
                            openExternallyRespectingAppStore(routed.url)
                        }
                    is RaftArtifactViewerBlockedTarget.SystemBrowser -> openExternallyRespectingAppStore(routed.url)
                    // A save the page asked for as a new window: an http(s) address on the page's origin is
                    // downloaded with the app's session; a `blob:` one cannot be read from here.
                    RaftArtifactViewerBlockedTarget.Download ->
                        currentOnDownload(
                            if (blocked.trim().startsWith("blob:", ignoreCase = true)) {
                                RaftWebViewDownload.Failed("blob_new_window")
                            } else {
                                RaftWebViewDownload.Url(blocked.trim(), pageFileName = null, contentDisposition = null, mimeType = null)
                            }
                        )
                    is RaftArtifactViewerBlockedTarget.OpenMessage -> {
                        RaftMessageLinkIngress.accept(routed.url, "artifact_viewer", scope.webOrigin)
                        if (standaloneWindow) {
                            raftPlatformForegroundMainShellForServer(scope.serverId)
                        }
                    }
                    is RaftArtifactViewerBlockedTarget.OpenArtifact ->
                        if (standaloneWindow) {
                            controller.evaluateJavaScript(
                                raftArtifactViewerNavigateScript(
                                    scope.webOrigin,
                                    settingsWebViewAuthStorageJavaScript(session, binding, includeLastServerSlug = false),
                                    routed.target,
                                    conversationId,
                                    hostHead,
                                    raftEmbeddedWebLangTag(),
                                    desktopModeOffered = desktopModeOffered,
                                    floatWindowOffered = floatWindowOffered,
                                    openInNewWindowOffered = openInNewWindowOffered,
                                ),
                            )
                        } else if (!inColumn || !host.pager.openRaftArtifactViewerPage(routed.target, host.openStoreScope)) {
                            RaftArtifactLinkInbox.Process.submit(routed.target, "artifact_viewer")
                        }
                    RaftArtifactViewerBlockedTarget.Ignore -> {
                        val sameArtifact = raftArtifactViewerNavigation(blocked, scope.webOrigin, shownTarget.id) as? RaftArtifactViewerNavigation.Stay
                        if (sameArtifact != null && !raftArtifactViewerHasEmbedContract(blocked)) {
                            val currentStay = raftArtifactViewerNavigation(address, scope.webOrigin, shownTarget.id) as? RaftArtifactViewerNavigation.Stay
                            val currentVersion = if (currentStay != null) currentStay.version else shownTarget.version
                            if (sameArtifact.version != currentVersion) {
                                controller.evaluateJavaScript(
                                    raftArtifactViewerNavigateScript(
                                        scope.webOrigin,
                                        settingsWebViewAuthStorageJavaScript(session, binding, includeLastServerSlug = !standaloneWindow),
                                        ArtifactLinkTarget(shownTarget.id, sameArtifact.version),
                                        conversationId,
                                        hostHead,
                                        raftEmbeddedWebLangTag(),
                                        desktopModeOffered = desktopModeOffered,
                                        floatWindowOffered = floatWindowOffered,
                                        openInNewWindowOffered = openInNewWindowOffered,
                                    )
                                )
                            }
                        }
                    }
                }
            },
            // A file the page saves (Android DownloadListener, an iOS attachment response): the browser can.
            onDownloadRequested = { download -> currentOnDownload(download) },
            // A Raft link the page opened in place (Android: `window.open` loads in this one window): routed
            // as the blocked navigation above, the viewer staying, as on the web and iOS.
            routesMainFrameNavigation = { url -> raftArtifactViewerRoutesDocumentAsLink(url, scope.webOrigin, shownTarget.id) },
            onContentProcessGone = { reason ->
                onPageDocumentReset()
                // Android rebuilds the WebView (its back-forward list starts again at 0): the old
                // anchor would point past the new history. Re-anchored on the next armed session entry.
                lastNavigationState = null
                systemBack.onDocumentReset(systemBackOwner)
                documentReady = false
                if (
                    !left &&
                    !closingForHostBack &&
                    raftArtifactViewerShouldRecoverOnContentProcessGone(
                        sessionLossEvident =
                            pageTokens.sessionLossEvident(
                                currentToken = currentAppToken,
                                nowMs = build.raft.app.data.defaultNowMillis(),
                            ),
                        sessionRecoveryAvailable = currentSessionRecoveryAvailable(),
                    )
                ) {
                    left = true
                    raftLogWarn(
                        RAFT_ARTIFACT_VIEWER_DIAGNOSTICS_TAG,
                        "artifact_viewer_process_gone_recover reason=${reason.take(48)}",
                    )
                    currentOnSessionLost("content_process_gone", true, pageTokens.pageToken)
                }
            },
        )
        SettingsWebViewAccessTokenSyncEffect(
            snapshot = snapshot,
            documentReady = documentReady,
            controller = controller,
            binding = binding,
            surface = SettingsWebViewSurface.ArtifactViewer,
            logger = host.bridge::log,
            refresher = accessTokenRefresher,
            visible = rememberRaftPagerAppeared(host.pager),
            onAccessTokenDispatched = { token -> pageTokens.onPushed(token, build.raft.app.data.defaultNowMillis()) },
            webOrigin = scope.webOrigin,
            currentUrl = address.ifBlank { src },
            allowsUrl = { url -> raftArtifactViewerAllowsAccessTokenSyncUrl(url, scope.webOrigin) },
            allowedPathnameGuardJs = RAFT_ARTIFACT_VIEWER_ACCESS_TOKEN_PATH_GUARD_JS,
            reloadIfSignedOut = true,
        )
        if (loadError) {
            SettingsWebViewErrorContent(
                actionLabel = stringResource(Res.string.common_retry),
                actionIcon = RaftLucideIconName.RefreshCw,
                body = settingsWebViewErrorBody(loadWatchdog.state.phase),
                onAction = onRetry,
            )
        }
    }
    if (loadingIndicator == RaftArtifactViewerLoadingIndicator.AppSplash) {
        RaftArtifactViewerSplashCover(
            splashKinds,
            splashOpenedAt,
            desktopMode,
            underPageBar = drawsBar,
            headerOverlaid = overlayHeader,
            loadedAt = pageLoadedAt,
            onGone = { splashEnded = true },
        )
    }
    }
}

/**
 * Whether the Artifact viewer takes the host's edge back swipe as one Back (instead of letting iOS
 * pop the whole viewer page): only on full-screen viewer pages ([inColumn] == false), when either
 * the page has an overlay open ([overlayTakesBack]) or in-page history can step back to a previous
 * Artifact/entry ([canGoBackInPage], #wg-mobile-sync:#586).
 */
internal fun raftArtifactViewerTakesBackSwipe(
    inColumn: Boolean,
    overlayTakesBack: Boolean,
    canGoBackInPage: Boolean,
): Boolean = !inColumn && (overlayTakesBack || canGoBackInPage)

/**
 * The viewer's system Back (#proj-workspace:#512): while the WebView's current back-forward entry is
 * past the one this session started on ([anchorIndex]), Back goes back in the page (same-document
 * `pushState` entries included, e.g. the page's full-screen table, which closes on `popstate`);
 * otherwise it closes the viewer ([raftArtifactViewerSystemBackGoesBackInPage]).
 *
 * The anchor is the WebView's own history index ([RaftWebViewNavigationState.historyIndex]) on the
 * first navigation state that shows this session's Artifact once the body is armed: a kept
 * document's older entries (the warm route, an earlier Artifact) lie at or below it. Each body
 * [attach]es with its own owner token and starts afresh; a call with another owner (an old body's
 * late dispose or callback after a re-key) changes nothing.
 */
internal class RaftArtifactViewerSystemBack {
    private var owner: Any? = null
    private var pageReady: Boolean = false
    private var askPage: () -> Boolean = { false }
    private var historyIndex: Int = -1

    /** The back-forward index this session started on; -1 until known (Back then closes). */
    var anchorIndex: Int = -1
        private set

    /**
     * Whether system Back now goes back inside the page (Compose state: the iOS edge back swipe
     * follows it through `RaftTakeBackSwipe` so swiping back from an in-page Artifact returns to
     * the previous one instead of popping the whole viewer).
     */
    var canGoBackInPage: Boolean by mutableStateOf(false)
        private set

    /** [owner]'s body takes Back over: nothing of an earlier body's session carries over. */
    fun attach(owner: Any) {
        this.owner = owner
        reset()
    }

    /** [owner]'s body leaves; a newer body's state is kept. */
    fun detach(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        reset()
    }

    /** Whether the page may take Back now (up, routed, no error) and how it is asked. */
    fun update(owner: Any, pageReady: Boolean, askPage: () -> Boolean) {
        if (this.owner !== owner) return
        this.pageReady = pageReady
        this.askPage = askPage
        syncCanGoBackInPage()
    }

    /**
     * The WebView's navigation state: its current [historyIndex], and whether that entry shows this
     * session's Artifact in an armed body ([sessionEntry]); the first such entry is the anchor.
     */
    fun onHistory(owner: Any, historyIndex: Int, sessionEntry: Boolean) {
        if (this.owner !== owner) return
        this.historyIndex = historyIndex
        if (anchorIndex < 0 && sessionEntry && historyIndex >= 0) anchorIndex = historyIndex
        syncCanGoBackInPage()
    }

    /**
     * A new document in this body's WebView (load commit), or its renderer gone (Android rebuilds
     * the WebView with a fresh back-forward list): the index and anchor no longer describe it. Back
     * closes until the next session entry of an armed body ([onHistory]) anchors again.
     */
    fun onDocumentReset(owner: Any) {
        if (this.owner !== owner) return
        historyIndex = -1
        anchorIndex = -1
        syncCanGoBackInPage()
    }

    /**
     * True when the page took Back ([raftArtifactViewerHistoryBackScript]); false: close the viewer.
     * The index steps back at once, before the page's next navigation state: a second Back in the
     * meantime never asks the page past the anchor (at worst it closes one entry early).
     */
    fun goBackInPage(): Boolean {
        if (!raftArtifactViewerSystemBackGoesBackInPage(historyIndex, anchorIndex, pageReady)) return false
        if (!askPage()) return false
        historyIndex -= 1
        syncCanGoBackInPage()
        return true
    }

    private fun syncCanGoBackInPage() {
        val next = raftArtifactViewerSystemBackGoesBackInPage(historyIndex, anchorIndex, pageReady)
        if (canGoBackInPage != next) canGoBackInPage = next
    }

    private fun reset() {
        pageReady = false
        askPage = { false }
        historyIndex = -1
        anchorIndex = -1
        syncCanGoBackInPage()
    }
}

/**
 * Whether the Artifact viewer body should replace its WebView and loading splash with the native
 * error + Retry state: either the platform reported a main-frame load failure (`onLoadFailure`,
 * e.g. Android `WebViewClient.ERROR_CONNECT` / SSL error or iOS navigation failure) or the load
 * watchdog reached a terminal stall / render-process-gone phase.
 *
 * [RaftWebViewLoadWatchdog.showsError] intentionally stays false for [RaftWebViewLoadPhase.Failed]
 * so each host owns its platform-error UI; without tracking [platformLoadError], a failed
 * main-frame load cancels the 15 s stall timer and leaves the "正在获取页面" splash covering the
 * screen indefinitely (Hands a9f83f40).
 */
internal fun raftArtifactViewerHasLoadError(
    platformLoadError: String?,
    watchdogShowsError: Boolean,
): Boolean = platformLoadError != null || watchdogShowsError

/** The App's splash cover over the viewer's body ([RaftArtifactViewerSplashCover]), for tests. */
internal const val RAFT_ARTIFACT_VIEWER_SPLASH_COVER_TAG = "artifact_viewer_splash_cover"

/**
 * The App's loading splash over the viewer's body (#301): the web's ArtifactLoadingSplash, ported
 * ([RaftArtifactLoadingSplash]), where the page's own will show, so the hand-over moves nothing.
 * The page's splash lies over its content area, under its toolbar and above its bottom safe area;
 * that toolbar takes the place of the App's bar when the page draws itself. In the Artifact column
 * it is one row exactly the App's head height, which the App sends as `hostHead`
 * ([raftArtifactViewerHostHead]), so centred in the body below the App's bar the icon is where the
 * page's will be. A page of its own (a phone) gets no `hostHead` and keeps its own toolbar, whose
 * height is the page's, not the App's bar's. The bottom: what the WebView is padded by (Android) or
 * the safe area the page keeps (iOS, `safe-bottom`). In Desktop Mode the page is fitted from a
 * desktop width, so its splash is drawn smaller: scaled alike.
 * The kind is the card's (null: a document and "Loading Artifact", as the page's link screen); one
 * learned mid-cycle takes over at the next cycle ([RaftArtifactSplashKindState]). [loadedAt]: the
 * page said its content loaded: the ending plays, then [onGone].
 *
 * One bar (#301): while the App's bar is up the cover hides the whole body, the page's own loading
 * toolbar row (Back alone, `back=host`) too, so no second bar shows under the App's; [underPageBar]
 * (the page draws the only bar, `hostToolbar=1`, the App's is gone) it starts under the page's bar
 * ([raftArtifactViewerSplashCoverTop]: the App's head height, which the page's bar has in the
 * Artifact column), so that bar shows and the splash does not move. When [headerOverlaid] is true
 * and [underPageBar] is false, the cover still fills from the top of the overlaid body so nothing
 * peeks behind the native bar while applying the same bar-height top inset inside so the splash
 * icon stays stationary across the bar handoff.
 */
@Composable
internal fun RaftArtifactViewerSplashCover(
    kinds: RaftArtifactSplashKindState,
    openedAt: kotlin.time.TimeMark,
    desktopMode: Boolean,
    underPageBar: Boolean = false,
    headerOverlaid: Boolean = false,
    loadedAt: kotlin.time.TimeMark? = null,
    onGone: () -> Unit = {},
) {
    val density = LocalDensity.current
    val insetMode = rememberRaftArtifactWebViewInsetMode()
    val navBarBottomPx = with(density) { raftBottomSafeAreaPadding().roundToPx() }
    val bottomPx =
        if (raftWebViewNeedsHostBottomInsets && insetMode == WebContainerAndroidInsetMode.HostHandled) {
            raftArtifactViewerWebBottomInsetPx(
                imeBottomPx = raftImeBottomPx(density),
                navigationBarBottomPx = navBarBottomPx,
                hostPadsWebView = true,
                androidInsetMode = insetMode,
            )
        } else {
            navBarBottomPx
        }
    val windowWidthDp = with(density) { LocalWindowInfo.current.containerSize.width.toDp().value }
    val widthDp = LocalRaftArtifactViewerColumnWidthDp.current ?: windowWidthDp
    val scale = raftArtifactViewerSplashScale(desktopMode, widthDp)
    val loadingArtifact = stringResource(Res.string.artifacts_card_loading)
    val gettingPage = stringResource(Res.string.artifacts_viewer_getting_page)
    val barOffset = raftArtifactViewerSplashCoverTop(pageDrawsBar = true, barHeight = RaftTheme.controls.headHeight, scale = scale)
    val outerTop = if (underPageBar) barOffset else 0.dp
    val innerTop = if (!underPageBar && headerOverlaid) barOffset else 0.dp
    Box(
        Modifier
            .fillMaxSize()
            .padding(top = outerTop)
            .testTag(RAFT_ARTIFACT_VIEWER_SPLASH_COVER_TAG)
            .background(RaftColor.Canvas)
            .padding(top = innerTop, bottom = with(density) { bottomPx.toDp() })
    ) {
        RaftArtifactLoadingSplash(
            kinds = kinds,
            labelFor = { kind -> if (kind == null) loadingArtifact else gettingPage },
            openedAt = openedAt,
            loadedAt = loadedAt,
            scale = scale,
            onGone = onGone,
        )
    }
}

@Composable
internal fun RaftArtifactViewerUnavailable(onClose: () -> Unit) {
    build.raft.app.components.RaftDesignSystemTheme {
        build.raft.designsystem.components.RaftEmptyState(
            title = stringResource(Res.string.artifacts_viewer_unavailable_title),
            description = stringResource(Res.string.artifacts_viewer_unavailable_body),
            modifier = Modifier.fillMaxSize().background(build.raft.designsystem.theme.RaftTheme.colors.layerCanvas),
            icon = { RaftSlotIcon(RaftLucideIconName.Artifact) },
            actions = {
                RaftButton(
                    text = stringResource(Res.string.common_close),
                    onClick = onClose,
                    variant = build.raft.designsystem.components.RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                )
            },
        )
    }
}

/**
 * Saves a file the page saved ([RaftWebViewDownload]) as a message attachment is saved (Android:
 * Downloads; iOS: the system's save sheet), with the name the page gave it:
 * - [RaftWebViewDownload.Bytes] (a `blob:` save read in the page, an iOS WKDownload): from those
 *   bytes, under a `raft-local:` address never fetched;
 * - [RaftWebViewDownload.Url] (an http(s) address on the page's own web origin): downloaded with the
 *   app's own session (in memory for that transfer, never over the bridge), named by the page's
 *   `download` name or else the response's Content-Disposition.
 * A failure says so (with the response's trace id when one was answered); nothing opens the browser.
 */
private suspend fun raftArtifactViewerSaveDownload(
    host: RaftArtifactViewerHost,
    scope: RaftArtifactViewerScope,
    download: RaftWebViewDownload,
    savedMessage: String,
    savedToDownloadsMessage: String,
    alreadySavedMessage: String,
    savedToFilesMessage: String,
    failedMessage: String,
    openActionLabel: String,
    openResultTerms: RaftAttachmentOpenResultTerms,
) {
    raftSaveArtifactDownloadWithOpenToast(
        bridge = host.bridge,
        scope = scope,
        owner = currentAttachmentOwnerLease(host.storeScope),
        readSession = {
            runCatchingPreservingCancellation { host.sharedStores.authStore(host.storeScope).readSession() }
                .getOrNull()
        },
        download = download,
        savedMessage = savedMessage,
        savedToDownloadsMessage = savedToDownloadsMessage,
        alreadySavedMessage = alreadySavedMessage,
        savedToFilesMessage = savedToFilesMessage,
        failedMessage = failedMessage,
        openActionLabel = openActionLabel,
        openResultTerms = openResultTerms,
    )
}

internal suspend fun raftSaveArtifactDownloadWithOpenToast(
    bridge: BridgeModule,
    scope: RaftArtifactViewerScope,
    owner: AttachmentOwnerLease?,
    readSession: suspend () -> StoredAuthSession?,
    download: RaftWebViewDownload,
    savedMessage: String,
    savedToDownloadsMessage: String,
    alreadySavedMessage: String,
    savedToFilesMessage: String,
    failedMessage: String,
    openActionLabel: String,
    openResultTerms: RaftAttachmentOpenResultTerms,
    hasDesktopDownloadBar: Boolean = raftPlatformSavedFileHost() != null,
    openScope: kotlinx.coroutines.CoroutineScope = raftSavedDownloadToastOpenScope,
) {
    raftSaveWebViewDownloadWithOpenToast(
        bridge = bridge,
        logPrefix = "artifact_viewer_download",
        cachePrefix = "artifact",
        serverId = scope.serverId,
        accountId = scope.accountId,
        webOrigin = scope.webOrigin,
        owner = owner,
        readSession = readSession,
        download = download,
        strings =
            RaftWebViewDownloadToastStrings(
                savedMessage = savedMessage,
                savedToDownloadsMessage = savedToDownloadsMessage,
                alreadySavedMessage = alreadySavedMessage,
                savedToFilesMessage = savedToFilesMessage,
                failedMessage = failedMessage,
                openActionLabel = openActionLabel,
                openResultTerms = openResultTerms,
            ),
        hasDesktopDownloadBar = hasDesktopDownloadBar,
        openScope = openScope,
    )
}

/**
 * The toast after the host saved a file an Artifact page downloads, by the result's status words,
 * never its `message` (the host's own English, for diagnostics). Android answers a file it had
 * saved before with `alreadySaved`, and a copy committed to Downloads with `cached`; any other
 * save (the iOS Files export, desktop) says [saved].
 */
internal fun raftArtifactViewerSavedToast(
    result: JSONObject?,
    saved: String,
    savedToDownloads: String,
    alreadySaved: String,
    savedToFiles: String,
): String =
    when {
        result?.optBoolean("alreadySaved") == true -> alreadySaved
        result?.optBoolean("cached") == true -> savedToDownloads
        // iOS: exported through the Files picker (HRBridgeModule `savedTo`).
        result?.optString("savedTo") == "files" -> savedToFiles
        else -> saved
    }

/**
 * Hands [url] to the host's native share sheet (`shareText`, slock #16442 `hostMenu=share-link`),
 * falling back to copying the link with a toast on hosts without a share sheet (desktop).
 */
internal suspend fun raftArtifactViewerShareLink(
    bridge: BridgeModule,
    url: String,
    copiedMessage: String,
): Boolean {
    val shared =
        bridge.settingsCapability(JSONObject().put("action", "shareText").put("text", url))
            ?.optString("status") == "ok"
    if (!shared) {
        bridge.copyToPasteboard(url)
        bridge.toast(copiedMessage)
    }
    return shared
}

/** A file-name-safe key for the device copy of [url] in [serverId]: `artifact-<16 hex>` (FNV-1a 64). */
internal fun raftArtifactViewerDownloadCacheId(serverId: String, url: String): String =
    raftWebViewDownloadCacheId("artifact", serverId, url)
