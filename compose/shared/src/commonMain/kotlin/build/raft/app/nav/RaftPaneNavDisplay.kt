package build.raft.app.nav

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.ui.NavDisplay
import build.raft.app.ARTIFACTS_HOME_PAGE
import build.raft.app.ASSISTANT_PAGE
import build.raft.app.RaftBackHandler
import build.raft.app.TASK_PENDING_CONVERSATION_PAGE
import build.raft.app.base.BridgeModule
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.cmp.host.RaftCmpPageArgs
import build.raft.app.cmp.host.RaftPageOpenTransition
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.parseRaftJsonObjectOrNull
import build.raft.app.settings.HOME_DRAFTS_PAGE
import build.raft.app.settings.HOME_SAVED_PAGE
import build.raft.app.settings.HOME_SEARCH_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_TARGET_URL
import build.raft.app.settings.raftOwnWebPageIsChromeless
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.LocalRaftNativeNavBarScript
import build.raft.app.shell.LocalRaftSidePanePage
import build.raft.app.shell.LocalRaftTopSafeAreaClearedAbovePage
import build.raft.app.shell.LocalRaftTopSafeAreaConsumed
import build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE
import build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT
import build.raft.app.shell.RaftChildPage
import build.raft.app.shell.RaftSidePanePage
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.toKuiklyJson
import build.raft.designsystem.components.LocalRaftPaneGridColumnShown
import build.raft.designsystem.components.LocalRaftToastAvoidanceActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Bridge method name for Android/iOS/Desktop attachment/camera/avatar Activity-result pickers
 * guarded per-page inside [RaftPaneNavDisplay].
 */
internal const val RAFT_PANE_ACTIVITY_RESULT_ATTACHMENT_PICKER = "threadAttachmentUpload"

/** Cancelled response envelope delivered when a pane page closes before its picker returns. */
internal const val RAFT_PANE_ACTIVITY_RESULT_CANCELLED_JSON = """{"code":204,"bodyText":""}"""

/**
 * Conversation and top-level workspace pages that belong to the outer shell/workspace navigator
 * rather than pushing inside a Settings / Computers [RaftPanePlacement.DetailSubStack] pane.
 */
private val RaftPaneNonSettingsDetailEscapePages: Set<String> =
    setOf(
        THREAD_PAGE,
        TASK_PENDING_CONVERSATION_PAGE,
        HOME_SEARCH_PAGE,
        HOME_SAVED_PAGE,
        HOME_DRAFTS_PAGE,
        ARTIFACTS_HOME_PAGE,
        ASSISTANT_PAGE,
        RAFT_APP_SHELL_SERVER_PAGE,
    )

/**
 * Decides whether an `openPage(pageName, pageData)` call initiated inside a [RaftPaneNavDisplay]
 * should stay in this pane's local Navigation 3 sub-stack (`true`) or escape to the enclosing
 * host navigator (`false`).
 *
 * Rules:
 * - Opening [RAFT_APP_SHELL_PAGE] or passing [RAFT_CLEAR_TO_SHELL_ROOT] always escapes.
 * - Any page whose [raftPagePresentation] placement differs from [placement] escapes (for example
 *   [RaftPagePresentation.FullWindow] such as Sign Out / Login, [RaftPagePresentation.Supporting]
 *   such as Member Profile / Artifact Viewer, or [RaftPagePresentation.DialogLightbox] such as
 *   File Preview never get trapped inside a Settings / Computers right pane).
 * - Chromeless full-screen own-web pages (such as `/recap/2026`) escape from [RaftPanePlacement.DetailSubStack].
 * - Conversation and top-level workspace routes ([RaftPaneNonSettingsDetailEscapePages]) escape
 *   from a Settings / Computers [RaftPanePlacement.DetailSubStack].
 */
internal fun raftPaneSubStackAcceptsOpen(
    placement: RaftPanePlacement,
    pageName: String,
    pageData: JsonObject = JsonObject(emptyMap()),
    fromRoot: Boolean = false,
    presentationOf: (String, JsonObject) -> RaftPagePresentation = ::raftPagePresentation,
): Boolean {
    if (pageName == RAFT_APP_SHELL_PAGE) return false
    val clearToShellRoot = (pageData[RAFT_CLEAR_TO_SHELL_ROOT] as? JsonPrimitive)?.booleanOrNull == true
    if (clearToShellRoot) return false
    val presentation = presentationOf(pageName, pageData)
    if (presentation.placement != placement) return false
    val replace = (pageData[RAFT_REPLACE_CURRENT_PAGE] as? JsonPrimitive)?.booleanOrNull == true
    if (replace && fromRoot && presentation == RaftPagePresentation.FullWindow) return false
    if (placement == RaftPanePlacement.DetailSubStack) {
        if (pageName == SETTINGS_WEB_VIEW_PAGE) {
            val targetUrl = (pageData[SETTINGS_WEB_VIEW_TARGET_URL] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (targetUrl.isNotBlank() && raftOwnWebPageIsChromeless(targetUrl)) return false
        }
        if (pageName in RaftPaneNonSettingsDetailEscapePages) return false
    }
    return true
}

/**
 * Pure Back-arbitration predicate for a [RaftPaneNavDisplay]: only claims Back when the pane is
 * active, its [RaftPaneGrid] column is currently visible (not hidden behind a row tab), and the
 * sub-stack has a pushed child above its root (`depth > 1`).
 */
internal fun raftPaneNavHandlesBack(
    active: Boolean,
    columnShown: Boolean,
    depth: Int,
): Boolean = active && columnShown && depth > 1

/**
 * State holder for a wide-screen pane's Navigation 3 sub-stack (#proj-mobile:#774 PR 4).
 *
 * Hold this instance OUTSIDE `RaftPaneGrid` / `RaftAdaptiveListDetailSplit` so column reordering,
 * sidebar collapse, row-tab switching, or wide-narrow layout changes do not recreate the sub-stack
 * or lose navigation history.
 */
@Stable
class RaftPaneSubStack(
    val placement: RaftPanePlacement = RaftPanePlacement.DetailSubStack,
    private val log: (String) -> Unit = {},
) {
    private var nextId = 0L

    /** The pane's back stack, bottom first; the last entry is the visible top page. */
    val pages: SnapshotStateList<RaftStackPage> = mutableStateListOf()

    val isEmpty: Boolean
        get() = pages.isEmpty()

    val depth: Int
        get() = pages.size

    val canPop: Boolean
        get() = pages.size > 1

    val root: RaftStackPage?
        get() = pages.firstOrNull()

    val top: RaftStackPage?
        get() = pages.lastOrNull()

    /**
     * Sets the pane's root page. When the current root already matches `(pageName, pageData)` and
     * [forceReset] is false, this is a no-op so existing root state and any pushed children stay
     * intact across recompositions and tab switches. Switching to a different root replaces the
     * entire sub-stack cleanly at depth 1.
     */
    fun setRoot(
        pageName: String,
        pageData: JsonObject = JsonObject(emptyMap()),
        forceReset: Boolean = false,
    ) {
        val currentRoot = pages.firstOrNull()
        val normalized = normalizeKeyData(pageName, pageData)
        if (!forceReset && currentRoot != null &&
            currentRoot.key.pageName == pageName &&
            currentRoot.key.pageData == normalized
        ) {
            return
        }
        val next = createPage(pageName, normalized)
        log("set_root page=$pageName forceReset=$forceReset prevDepth=${pages.size} data=${raftRedactedPageDataForLog(normalized).take(200)}")
        pages.clear()
        pages.add(next)
    }

    /** Convenience overload accepting a Kuikly [JSONObject] page payload. */
    fun setRoot(
        pageName: String,
        pageData: JSONObject,
        forceReset: Boolean = false,
    ) {
        setRoot(
            pageName = pageName,
            pageData = parseRaftJsonObjectOrNull(pageData.toString()) ?: JsonObject(emptyMap()),
            forceReset = forceReset,
        )
    }

    /**
     * Pushes [pageName] onto the pane sub-stack (or replaces [from] when
     * [RAFT_REPLACE_CURRENT_PAGE] is true). Suppresses duplicate pushes of the route already on
     * top ([raftPageRouteIdentity]).
     */
    fun push(
        pageName: String,
        pageData: JsonObject = JsonObject(emptyMap()),
        from: RaftStackPage? = pages.lastOrNull(),
    ) {
        val replace = (pageData[RAFT_REPLACE_CURRENT_PAGE] as? JsonPrimitive)?.booleanOrNull == true
        val topPage = pages.lastOrNull()
        if (!replace && topPage != null &&
            raftPageRouteIdentity(topPage.key.pageName, topPage.key.pageData) == raftPageRouteIdentity(pageName, pageData)
        ) {
            log("push page=$pageName ignored: same route as top ${topPage.contentKey}")
            return
        }
        val next = createPage(pageName, pageData)
        log("push page=$pageName replace=$replace from=${from?.args?.pageName} depth=${pages.size} data=${raftRedactedPageDataForLog(pageData).take(200)}")
        if (replace && from != null) {
            val index = pages.indexOf(from)
            if (index >= 0) {
                pages[index] = next
                return
            }
        }
        pages.add(next)
    }

    /** Convenience overload accepting a Kuikly [JSONObject] page payload. */
    fun push(
        pageName: String,
        pageData: JSONObject,
        from: RaftStackPage? = pages.lastOrNull(),
    ) {
        push(
            pageName = pageName,
            pageData = parseRaftJsonObjectOrNull(pageData.toString()) ?: JsonObject(emptyMap()),
            from = from,
        )
    }

    /**
     * Routes an `openPage` call from [from]: if [acceptsOpen] returns true, pushes onto this pane
     * sub-stack; otherwise forwards to [outerOpenPage]. Returns true when handled in-pane.
     */
    fun open(
        pageName: String,
        pageData: JsonObject,
        from: RaftStackPage?,
        outerOpenPage: (String, JsonObject) -> Unit,
        acceptsOpen: (pageName: String, pageData: JsonObject, fromRoot: Boolean) -> Boolean = { name, data, fromRoot ->
            raftPaneSubStackAcceptsOpen(placement = placement, pageName = name, pageData = data, fromRoot = fromRoot)
        },
    ): Boolean {
        val fromRoot = from == null || from === pages.firstOrNull()
        if (acceptsOpen(pageName, pageData, fromRoot)) {
            push(pageName, pageData, from = from)
            return true
        }
        log("escape page=$pageName from=${from?.args?.pageName} placement=$placement")
        outerOpenPage(pageName, pageData)
        return false
    }

    /**
     * Closes [page]. When [page] is above the root (`depth > 1`), removes it from the sub-stack.
     * When [page] is the root (`depth == 1`):
     * - For [RaftPanePlacement.DetailSubStack] (non-closable main detail area): keeps the root
     *   intact and invokes [onRootClose] (if provided) without closing the outer window.
     * - For closable placements ([RaftPanePlacement.Supporting] / [RaftPanePlacement.DialogLightbox]):
     *   invokes [onRootClose] if provided, else clears the stack.
     */
    fun close(
        page: RaftStackPage,
        onRootClose: (() -> Unit)? = null,
    ): Boolean {
        if (page === pages.firstOrNull()) {
            log("close_root page=${page.args.pageName} placement=$placement")
            if (placement == RaftPanePlacement.DetailSubStack) {
                onRootClose?.invoke()
                return false
            }
            if (onRootClose != null) {
                onRootClose()
            } else {
                pages.clear()
            }
            return true
        }
        val removed = pages.remove(page)
        if (removed) {
            log("close page=${page.args.pageName} remainingDepth=${pages.size}")
        }
        return removed
    }

    /** Pops the top entry when `depth > 1`; returns false at root (`depth <= 1`). */
    fun back(): Boolean {
        if (pages.size <= 1) return false
        val removed = pages.removeAt(pages.lastIndex)
        log("back popped=${removed.args.pageName} remainingDepth=${pages.size}")
        return true
    }

    /** Pops all entries above the root, keeping the root alive. Returns true if anything popped. */
    fun popToRoot(): Boolean {
        if (pages.size <= 1) return false
        while (pages.size > 1) {
            pages.removeAt(pages.lastIndex)
        }
        log("pop_to_root root=${pages.firstOrNull()?.args?.pageName}")
        return true
    }

    /** Clears all entries from the pane sub-stack. */
    fun clear() {
        if (pages.isNotEmpty()) {
            log("clear prevDepth=${pages.size}")
            pages.clear()
        }
    }

    /** True while [page] is still present on this sub-stack. */
    fun contains(page: RaftStackPage): Boolean = pages.any { it === page }

    private fun normalizeKeyData(pageName: String, pageData: JsonObject): JsonObject =
        RaftPageKey.create(pageName, pageData, id = 0L).pageData

    private fun createPage(pageName: String, pageData: JsonObject): RaftStackPage {
        val key =
            RaftPageKey.create(pageName, pageData, nextId++) { field ->
                log("open page=$pageName dropped non-identity pageData key=$field")
            }
        return RaftStackPage(key, RaftCmpPageArgs(pageName, key.pageData))
    }
}

/**
 * Bridge wire for a page hosted inside [RaftPaneNavDisplay]:
 * - Routes `closePage` (`BridgeModule.CLOSE_PAGE`) to [onClosePage] instead of finishing the shell
 *   Activity/window.
 * - Guards Activity-result bridge calls ([RAFT_PANE_ACTIVITY_RESULT_ATTACHMENT_PICKER]: Feedback
 *   attachment picker / camera, Account avatar picker) with [isPageOpen] so results deliver
 *   directly to the requesting pane page while it stays open and resolve cleanly as cancelled
 *   ([RAFT_PANE_ACTIVITY_RESULT_CANCELLED_JSON]) if the page closed before the result returned.
 * - Forwards every other bridge call unchanged to [delegate].
 */
internal class RaftPanePageBridgeTransport(
    private val delegate: HostBridgeTransport,
    private val onClosePage: () -> Unit,
    private val isPageOpen: () -> Boolean,
) : HostBridgeTransport {
    override fun call(method: String, paramsJson: String, callback: ((String?) -> Unit)?) {
        if (method == BridgeModule.CLOSE_PAGE) {
            onClosePage()
            return
        }
        if (method == RAFT_PANE_ACTIVITY_RESULT_ATTACHMENT_PICKER && callback != null) {
            delegate.call(method, paramsJson) { answer ->
                callback(if (isPageOpen()) answer else RAFT_PANE_ACTIVITY_RESULT_CANCELLED_JSON)
            }
            return
        }
        delegate.call(method, paramsJson, callback)
    }

    override fun callSync(method: String, paramsJson: String): String? = delegate.callSync(method, paramsJson)
}

/**
 * Pane-scoped [Scene] for [RaftPaneNavDisplay]:
 * - Keeps covered entries composed at `0.dp` (preserving scroll position, drafts, and ViewModels)
 *   and lays out only the top entry at `fillMaxSize()`.
 * - Declares `previousEntries = emptyList()` so Navigation 3's `NavDisplay` NEVER enables its own
 *   built-in `NavigationBackHandler`; Back is governed exclusively by [RaftPaneNavDisplay]'s
 *   `LocalRaftPaneGridColumnShown`-gated [RaftBackHandler] and outer arbiter.
 */
internal class RaftPaneStackScene<T : Any>(override val entries: List<NavEntry<T>>) : Scene<T> {
    init {
        require(entries.isNotEmpty()) { "RaftPaneStackScene needs at least one entry" }
    }

    override val key: Any = entries.first().contentKey

    /** Always empty so `NavDisplay` disables its built-in back handler inside panes. */
    override val previousEntries: List<NavEntry<T>> = emptyList()

    override val content: @Composable () -> Unit = {
        val topKey = entries.last().contentKey
        val parentAvoidanceActive = LocalRaftToastAvoidanceActive.current
        entries.forEach { entry ->
            val isTop = entry.contentKey == topKey
            key(entry.contentKey) {
                CompositionLocalProvider(LocalRaftToastAvoidanceActive provides (parentAvoidanceActive && isTop)) {
                    Box(if (isTop) Modifier.fillMaxSize() else Modifier.size(0.dp).clearAndSetSemantics {}) {
                        entry.Content()
                    }
                }
            }
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is RaftPaneStackScene<*> && entries == other.entries)

    override fun hashCode(): Int = entries.hashCode()

    override fun toString(): String = "RaftPaneStackScene(entries=${entries.map { it.contentKey }})"
}

internal class RaftPaneStackSceneStrategy<T : Any> : SceneStrategy<T> {
    override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? =
        if (entries.isEmpty()) null else RaftPaneStackScene(entries)
}

private val RaftPaneNoMotionTransform: ContentTransform =
    EnterTransition.None togetherWith ExitTransition.None

/**
 * Wide-screen in-pane Navigation 3 sub-stack host (#proj-mobile:#774 PR 4 & PR 5).
 *
 * Wraps ONLY the pane cell content (never a column-declaring shell/page), uses zero slide
 * transition animation so pane headers never overlap, disables `NavDisplay`'s built-in Back
 * handler (`previousEntries = emptyList()` + `onBack = {}`), filters hidden `RaftPaneGrid` row-tab
 * columns via [LocalRaftPaneGridColumnShown], caps covered entries via [RaftStackPageActivity],
 * scopes ViewModels per entry via [RaftStackPageViewModels], and supplies unified
 * [LocalRaftPaneContext] + pane-scoped [LocalRaftHost] to every entry.
 *
 * Set [handlesBack] to `false` when an enclosing [RaftWideOverlayBackArbiter] + cell-level
 * [RaftSupportingCellBackHandler] pair governs Back arbitration across sibling columns via
 * [raftArbitrateWideBack].
 */
@Composable
internal fun RaftPaneNavDisplay(
    stack: RaftPaneSubStack,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    handlesBack: Boolean = true,
    topBarCleared: Boolean =
        LocalRaftTopSafeAreaConsumed.current ||
            LocalRaftTopSafeAreaClearedAbovePage.current ||
            LocalRaftPaneContext.current.topBarCleared,
    onRootClose: (() -> Unit)? = null,
    onClosePane: (() -> Unit)? = null,
    acceptsOpen: ((pageName: String, pageData: JsonObject, fromRoot: Boolean) -> Boolean)? = null,
    pageContent: @Composable (RaftStackPage) -> Unit = { page -> RaftPaneDefaultPageContent(page) },
) {
    if (stack.pages.isEmpty()) return
    val currentParentHost by rememberUpdatedState(LocalRaftHost.current)
    val currentOnRootClose by rememberUpdatedState(onRootClose)
    val currentAcceptsOpen by rememberUpdatedState(acceptsOpen)
    RaftPaneNavDisplay(
        entries = stack.pages,
        placement = stack.placement,
        entryContentKey = { it.contentKey },
        entryPageName = { it.args.pageName },
        entryPageData = { it.key.pageData },
        onOpenPage = { from, pageName, pageData ->
            val matcher = currentAcceptsOpen
            if (matcher != null) {
                stack.open(
                    pageName = pageName,
                    pageData = pageData,
                    from = from,
                    outerOpenPage = currentParentHost.navigator::openPage,
                    acceptsOpen = matcher,
                )
            } else {
                stack.open(
                    pageName = pageName,
                    pageData = pageData,
                    from = from,
                    outerOpenPage = currentParentHost.navigator::openPage,
                )
            }
        },
        onCloseEntry = { page ->
            stack.close(page, onRootClose = { currentOnRootClose?.invoke() })
        },
        modifier = modifier,
        active = active,
        handlesBack = handlesBack,
        onBack = { stack.back() },
        topBarCleared = topBarCleared,
        onClosePane = onClosePane,
        openTransition = { from, pageName, pageData ->
            val fromRoot = from === stack.pages.firstOrNull()
            val staysInPane =
                currentAcceptsOpen?.invoke(pageName, pageData, fromRoot)
                    ?: raftPaneSubStackAcceptsOpen(
                        placement = stack.placement,
                        pageName = pageName,
                        pageData = pageData,
                        fromRoot = fromRoot,
                    )
            if (staysInPane) {
                RaftPageOpenTransition.Untimed
            } else {
                currentParentHost.navigator.openTransition(pageName, pageData)
            }
        },
        pageContent = { page, _ -> pageContent(page) },
    )
}

/**
 * Shared Navigation 3 in-pane host for both [RaftPaneSubStack] (`DetailSubStack`) and externally
 * held supporting-pane stacks (`RaftProfileColumnPanes` / `RaftArtifactColumnPane`), where stack
 * state lives outside `RaftPaneGrid` so drag-resize, column reordering, row-tab switching, and
 * wide-narrow transitions never lose stack history.
 */
@Composable
internal fun <T : Any> RaftPaneNavDisplay(
    entries: List<T>,
    placement: RaftPanePlacement,
    entryContentKey: (T) -> Any,
    entryPageName: (T) -> String,
    entryPageData: (T) -> JsonObject,
    onOpenPage: (from: T, pageName: String, pageData: JsonObject) -> Unit,
    onCloseEntry: (T) -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    handlesBack: Boolean = true,
    onBack: (() -> Unit)? = null,
    topBarCleared: Boolean =
        LocalRaftTopSafeAreaConsumed.current ||
            LocalRaftTopSafeAreaClearedAbovePage.current ||
            LocalRaftPaneContext.current.topBarCleared,
    onClosePane: (() -> Unit)? = null,
    openTransition: ((from: T, pageName: String, pageData: JsonObject) -> RaftPageOpenTransition)? = null,
    pageContent: @Composable (entry: T, active: Boolean) -> Unit,
) {
    if (entries.isEmpty()) return
    val columnShown = LocalRaftPaneGridColumnShown.current
    val parentHost = LocalRaftHost.current
    val currentActive by rememberUpdatedState(active)
    val currentPlacement by rememberUpdatedState(placement)
    val currentTopBarCleared by rememberUpdatedState(topBarCleared)
    val currentHasClosePane by rememberUpdatedState(
        placement != RaftPanePlacement.DetailSubStack &&
            placement != RaftPanePlacement.FullWindow &&
            onClosePane != null,
    )
    val currentParentHost by rememberUpdatedState(parentHost)
    val currentEntries by rememberUpdatedState(entries)
    val currentEntryContentKey by rememberUpdatedState(entryContentKey)
    val currentEntryPageName by rememberUpdatedState(entryPageName)
    val currentEntryPageData by rememberUpdatedState(entryPageData)
    val currentOnOpenPage by rememberUpdatedState(onOpenPage)
    val currentOnCloseEntry by rememberUpdatedState(onCloseEntry)
    val currentOnClosePane by rememberUpdatedState(onClosePane)
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOpenTransition by rememberUpdatedState(openTransition)
    val currentPageContent by rememberUpdatedState(pageContent)
    val sceneStrategy = remember { RaftPaneStackSceneStrategy<T>() }
    val focusManager = LocalFocusManager.current

    // Clear focus from covered entries before composing the newly active top entry.
    val topContentKey = entryContentKey(entries.last())
    DisposableEffect(topContentKey) {
        focusManager.clearFocus(force = true)
        onDispose {}
    }

    // Registered BEFORE NavDisplay when this pane owns its own Back (standalone DetailSubStack);
    // disabled when an enclosing RaftWideOverlayBackArbiter + cell-level RaftSupportingCellBackHandler
    // pair governs Back across sibling columns via raftArbitrateWideBack.
    if (handlesBack) {
        RaftBackHandler(
            enabled = raftPaneNavHandlesBack(active = active, columnShown = columnShown, depth = entries.size),
            label = "raft_pane_nav_${placement.name.lowercase()}",
            blocksBackSwipe = false,
        ) {
            currentOnBack?.invoke() ?: currentEntries.lastOrNull()?.let { currentOnCloseEntry(it) }
        }
    }

    Box(modifier) {
        NavDisplay(
            backStack = entries,
            // Built-in NavDisplay back handling is explicitly disabled inside panes (alongside
            // RaftPaneStackScene.previousEntries = emptyList()) so outer Back arbitration wins.
            onBack = {},
            sceneStrategies = listOf(sceneStrategy),
            transitionSpec = { RaftPaneNoMotionTransform },
            popTransitionSpec = { RaftPaneNoMotionTransform },
            predictivePopTransitionSpec = { RaftPaneNoMotionTransform },
            entryProvider = { entry ->
                val contentKey = entryContentKey(entry)
                val pageName = entryPageName(entry)
                val pageData = entryPageData(entry)
                NavEntry(
                    key = entry,
                    contentKey = contentKey,
                    metadata = raftPagePresentationMetadata(pageName, pageData),
                ) {
                    val currentEntry by rememberUpdatedState(entry)
                    val entryColumnShown = LocalRaftPaneGridColumnShown.current
                    val liveActive = currentActive
                    val livePlacement = currentPlacement
                    val liveTopBarCleared = currentTopBarCleared
                    val liveHasClosePane = currentHasClosePane
                    val liveParentHost = currentParentHost
                    val index = currentEntries.indexOfFirst { currentEntryContentKey(it) == contentKey }
                    val depth = (if (index >= 0) index else currentEntries.lastIndex.coerceAtLeast(0)) + 1
                    val isTop = currentEntries.lastOrNull()?.let { currentEntryContentKey(it) == contentKey } == true
                    val entryActive = liveActive && entryColumnShown && isTop
                    val entryHost =
                        remember(liveParentHost, contentKey) {
                            val closeThisPage: () -> Unit = { currentOnCloseEntry(currentEntry) }
                            val wrappedTransport =
                                liveParentHost.bridgeTransport?.let { transport ->
                                    RaftPanePageBridgeTransport(
                                        delegate = transport,
                                        onClosePage = closeThisPage,
                                        isPageOpen = { currentEntries.any { currentEntryContentKey(it) == contentKey } },
                                    )
                                }
                            val wrappedCapabilities =
                                if (wrappedTransport != null && liveParentHost.capabilities is BridgeWireHostCapabilities) {
                                    BridgeWireHostCapabilities(wrappedTransport)
                                } else {
                                    liveParentHost.capabilities
                                }
                            val navigator =
                                object : RaftCmpNavigator {
                                    override fun openPage(pageName: String, pageData: JsonObject) {
                                        currentOnOpenPage(currentEntry, pageName, pageData)
                                    }

                                    override fun closePage() = closeThisPage()

                                    override fun openTransition(
                                        pageName: String,
                                        pageData: JsonObject,
                                    ): RaftPageOpenTransition =
                                        currentOpenTransition?.invoke(currentEntry, pageName, pageData)
                                            ?: liveParentHost.navigator.openTransition(pageName, pageData)

                                    override fun topPage(): RaftCmpPageArgs? =
                                        currentEntries.lastOrNull()?.let {
                                            RaftCmpPageArgs(currentEntryPageName(it), currentEntryPageData(it))
                                        } ?: liveParentHost.navigator.topPage()
                                }
                            RaftCmpHost(
                                capabilities = wrappedCapabilities,
                                navigator = navigator,
                                bridgeTransport = wrappedTransport,
                                events = liveParentHost.events,
                                childPageLoads = liveParentHost.childPageLoads,
                            )
                        }
                    val paneContext =
                        remember(contentKey, depth, liveTopBarCleared, livePlacement, liveHasClosePane) {
                            RaftPaneContext(
                                placement = livePlacement,
                                depth = depth,
                                topBarCleared = liveTopBarCleared,
                                onNavigateBack =
                                    when {
                                        livePlacement == RaftPanePlacement.FullWindow -> ({ currentOnCloseEntry(currentEntry) })
                                        depth > 1 -> ({ currentOnCloseEntry(currentEntry) })
                                        else -> null
                                    },
                                onClosePane =
                                    if (liveHasClosePane) {
                                        { currentOnClosePane?.invoke() }
                                    } else {
                                        null
                                    },
                            )
                        }
                    val sidePaneBridge =
                        remember(livePlacement, depth, liveHasClosePane) {
                            if (livePlacement == RaftPanePlacement.Supporting && liveHasClosePane) {
                                RaftSidePanePage(depth = depth) { currentOnClosePane?.invoke() }
                            } else {
                                null
                            }
                        }
                    RaftStackPageViewModels {
                        RaftStackPageActivity(
                            resumed = liveActive && isTop,
                            active = entryActive,
                            toastAvoidActive = entryActive,
                        ) {
                            // Isolate embedded wide panes from the outer iOS UINavigationBar so pane
                            // headers (Settings, Computers, Profile, Details, Artifact) never
                            // publish into or overwrite the enclosing shell's native navigation bar.
                            CompositionLocalProvider(
                                LocalRaftHost provides entryHost,
                                LocalRaftPaneContext provides paneContext,
                                LocalRaftSidePanePage provides sidePaneBridge,
                                LocalRaftNativeNavBar provides null,
                                LocalRaftNativeNavBarScript provides null,
                            ) {
                                currentPageContent(entry, entryActive)
                            }
                        }
                    }
                }
            },
        )
    }
}

/**
 * Default entry renderer for [RaftPaneNavDisplay]: renders [page] via [RaftChildPage], injecting a
 * unique `instanceId` derived from [RaftStackPage.contentKey] when absent so same-page pushes
 * (such as Feedback list -> Feedback ticket detail, or Computers list -> Machine detail) never
 * collide in `RaftChildPageOriginRegistry`.
 */
@Composable
internal fun RaftPaneDefaultPageContent(page: RaftStackPage) {
    val active = LocalRaftPageActive.current
    val pageData =
        remember(page.contentKey, page.args.pageData) {
            page.args.pageData.toKuiklyJson().apply {
                if (optString("instanceId").isBlank()) {
                    put("instanceId", page.contentKey)
                }
            }
        }
    RaftChildPage(
        pageName = page.args.pageName,
        pageData = pageData,
        modifier = Modifier.fillMaxSize(),
        active = active,
    )
}
