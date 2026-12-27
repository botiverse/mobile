package build.raft.app.compat.pager

import build.raft.app.data.RaftAppAppearanceRuntime
import build.raft.app.data.RaftAppFontSizeRuntime
import build.raft.app.data.RaftProvideAppFontScale
import build.raft.app.cmp.host.RaftPageRouteIdentities
import build.raft.app.cmp.host.RaftPageRouteIdentity
import build.raft.app.nav.RaftPagePresentation
import build.raft.app.nav.raftPagePresentation
import build.raft.app.nav.raftPageRouteIdentity
import kotlinx.serialization.json.JsonObject
import build.raft.app.raftLogInfo
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import build.raft.app.compat.ui.ProvideRaftPlatformImeInsets
import build.raft.app.compat.ui.RaftProvidePageActive
import build.raft.app.ProvideProcessChannelEntityStore
import build.raft.app.RaftProvideAppTypeScale
import build.raft.app.RaftProvideTextRendering
import build.raft.app.settings.RaftAskSeatsDialogHost
import build.raft.app.settings.RaftAskSeatsDialogState
import build.raft.app.settings.RaftUpgradeDialogHost
import build.raft.app.settings.RaftUpgradeDialogState
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftProvideDesignSystemMisuse
import build.raft.app.components.RaftProvideDesignSystemCopy
import build.raft.app.components.RaftProvideDesignSystemStrings
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import build.raft.app.raftPlatformPageVisibleLifecycleState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import build.raft.app.cmp.RaftFontScaleWrapper
import build.raft.app.cmp.RaftOverlayProvider
import build.raft.app.cmp.RaftPageProvider
import build.raft.app.cmp.RaftRootContentWrapper
import build.raft.app.cmp.RaftCmpRouter
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.LocalRaftPageArgs
import build.raft.app.cmp.host.RaftCmpPageArgs
import build.raft.app.shell.LocalRaftNativeServerSwitcherBridge
import build.raft.app.shell.LocalRaftNativeTabBarBridge
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.LocalRaftNativeNavBarScript
import build.raft.app.shell.RaftNativeNavBarHostIdPageDataKey
import build.raft.app.shell.RaftNativeNavBarRegistry
import build.raft.app.shell.RaftNativeServerSwitcherHostIdPageDataKey
import build.raft.app.shell.RaftNativeServerSwitcherRegistry
import build.raft.app.shell.RaftNativeTabBarHostIdPageDataKey
import build.raft.app.shell.RaftNativeTabBarRegistry
import build.raft.app.shell.RaftSideActionHostIdPageDataKey
import build.raft.app.LocalRaftWebContainerJsbHost
import build.raft.app.RaftCmpJsbStandardHost
import build.raft.app.shell.RaftSideActionHostRegistry
import build.raft.app.rememberRaftCmpJsbStandardHost
import build.raft.app.shell.rememberRaftSideActionHost
import build.raft.designsystem.components.LocalRaftSideActionHost
import build.raft.app.shell.RaftPageHorizontalSafeAreaShell
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.image.raftInstallImageLoader
import build.raft.app.image.raftScheduleStartupAvatarPrewarm
import build.raft.app.toKuiklyJson
import coil3.compose.LocalPlatformContext
import kotlinx.atomicfu.atomic

/**
 * Every page `:shared` can render, by page name: `pageName -> @Composable` for the CMP hosts.
 *
 * Built from the generated [raftProductPageFactories] / [raftVisualFixturePageFactories] (see
 * scripts/cmp_generate_page_registry.py). Page names and pageData contracts are the ones the
 * Kuikly `@Page` classes declared. Hosts call [install] once at startup so `RaftCmpRoot` can
 * render these pages.
 */
object RaftPageRegistry {
    private val factories: Map<String, () -> Pager> by lazy {
        raftProductPageFactories + raftVisualFixturePageFactories
    }

    val pageNames: Set<String> get() = factories.keys

    fun hasPage(pageName: String): Boolean = factories.containsKey(pageName)

    /** Typed wide-screen presentation contract for [pageName] and optional launch [pageData] (#proj-mobile:#774). */
    fun presentation(
        pageName: String,
        pageData: JsonObject = JsonObject(emptyMap()),
    ): RaftPagePresentation = raftPagePresentation(pageName, pageData)

    /** Creates a fresh page instance for [pageName] (null if unknown). */
    fun factory(pageName: String): (() -> Pager)? = factories[pageName]

    /** The page body for [pageName], or null if no page has that name. */
    fun content(pageName: String): (@Composable () -> Unit)? {
        val factory = factories[pageName] ?: return null
        // Hosts load the stored theme at startup; this covers a host that did not (idempotent).
        RaftAppAppearanceRuntime.ensureLoaded()
        RaftAppFontSizeRuntime.ensureLoaded()
        return { ProvideRaftPlatformImeInsets { RaftPagerHost(factory) } }
    }

    /** Hosts call this once at startup (Android: `RaftApplication.onCreate`). */
    fun install() {
        raftInstallImageLoader()
        RaftCmpRouter.installPageProvider(RaftPageProvider { pageName -> content(pageName) })
        RaftCmpRouter.installOverlayProvider(
            RaftOverlayProvider {
                build.raft.app.shell.RaftServiceNoticeRootOverlay()
            }
        )
        RaftCmpRouter.installFontScaleWrapper(
            object : RaftFontScaleWrapper {
                @Composable
                override fun Wrap(content: @Composable () -> Unit) {
                    RaftProvideAppFontScale(content = content)
                }
            }
        )
        RaftCmpRouter.installRootContentWrapper(
            object : RaftRootContentWrapper {
                @Composable
                override fun Wrap(content: @Composable () -> Unit) {
                    ProvideProcessChannelEntityStore(content = content)
                }
            }
        )
        RaftPageRouteIdentities.install(RaftPageRouteIdentity(::raftPageRouteIdentity)) { line -> raftLogInfo("RaftPageOpenGuard", line) }
    }
}

private val pagerIdSequence = atomic(0)

/**
 * Runs one Kuikly-style page: creates the [Pager] for [args] (by default the page this
 * `RaftCmpRoot` was opened with), calls `willInit()` / `created()` (the page sets its content
 * there), feeds window insets into [PageData], sends the `viewDidAppear` / `viewDidDisappear` pager
 * events while the host lifecycle is resumed and [active] is true, and provides [LocalActivity]
 * (for `getPager()` callers) and [LocalRaftPageArgs] (= [args]) to the page.
 *
 * Child pages (`RaftChildPage`) nest a second host with their own [args].
 */
@Composable
fun RaftPagerHost(
    factory: () -> Pager,
    args: RaftCmpPageArgs = LocalRaftPageArgs.current,
    active: Boolean = true,
) {
    val host = LocalRaftHost.current
    // The Raft Coil loader must be the singleton before any page asks Coil for an image.
    remember { raftInstallImageLoader() }
    val platformContext = LocalPlatformContext.current
    remember(platformContext) {
        raftScheduleStartupAvatarPrewarm(platformContext) {
            RaftSharedStoreRegistry.currentOrNull()?.startupPrewarmAvatarUrls().orEmpty()
        }
    }
    val density = LocalDensity.current
    val statusBars = WindowInsets.statusBars
    val navigationBars = WindowInsets.navigationBars
    // System bars + cutout, deliberately without the IME: Kuikly's pageData safe area never
    // carried the keyboard (composers add it via keyboardHeightChange), and reading the IME here
    // would recompose the host on every keyboard animation frame.
    val safeDrawing = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val windowSize = LocalWindowInfo.current.containerSize
    val metrics =
        with(density) {
            val width = windowSize.width.toDp().value
            val height = windowSize.height.toDp().value
            RaftPageWindowMetrics(
                density = density.density,
                statusBarHeight = statusBars.getTop(this).toDp().value,
                navigationBarHeight = navigationBars.getBottom(this).toDp().value,
                safeAreaInsets =
                    EdgeInsets(
                        top = safeDrawing.getTop(this).toDp().value,
                        left = safeDrawing.getLeft(this, LayoutDirection.Ltr).toDp().value,
                        bottom = safeDrawing.getBottom(this).toDp().value,
                        right = safeDrawing.getRight(this, LayoutDirection.Ltr).toDp().value,
                    ),
                width = width,
                height = height,
            )
        }
    val pager =
        remember(args) {
            factory().also { pager ->
                pager.pagerId = "raft-${pagerIdSequence.incrementAndGet()}"
                pager.pageName = args.pageName
                pager.pageData = PageData(args.pageData.toKuiklyJson())
                // Window facts before willInit/first composition: Kuikly's native host injected
                // them before the page's first render.
                pager.pageData.applyRaftWindowMetrics(metrics)
                pager.host = host
                PagerManager.register(pager)
                pager.willInit()
                pager.created()
                // Deliver sticky host window facts (e.g. desktop Frame-1 `slockAdaptivePaneChanged`)
                // published before the page attached, so Frame 1 already composes in the right
                // layout. Because this runs ahead of the first composition, it reaches
                // `Pager.onReceivePagerEvent` overrides directly — NOT `IPagerEventObserver`s
                // registered later in `DisposableEffect`.
                host.events.replaySticky { event, data ->
                    pager.onReceivePagerEvent(event, data.toKuiklyJson())
                }
            }
        }
    // Applied during composition, ahead of the page content that reads them. Applying them in a
    // SideEffect (after composition) gave every newly opened page one frame laid out with a zero
    // status bar / safe area / page size, after which its content jumped down by the status bar
    // height: a pushed page (e.g. Activity) looked like it slid down from the top, and a newly
    // mounted app-shell tab flickered. Same-value writes do not invalidate anything.
    pager.pageData.applyRaftWindowMetrics(metrics)

    val lifecycleOwner = LocalLifecycleOwner.current
    var lifecycleState by remember(lifecycleOwner) { mutableStateOf(lifecycleOwner.lifecycle.currentState) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> lifecycleState = event.targetState }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val visible = raftPagerHostLifecycleVisible(lifecycleState) && active
    LaunchedEffect(pager, visible) {
        if (visible != pager.isAppeared) {
            val event = if (visible) Pager.PAGER_EVENT_DID_APPEAR else Pager.PAGER_EVENT_DID_DISAPPEAR
            pager.onReceivePagerEvent(event, JSONObject())
        }
    }
    // Native host events (Kuikly `sendEvent`: window insets, adaptive panes, ...) reach the page as
    // pager events, the way the Kuikly renderer delivered them.
    DisposableEffect(pager, host) {
        val unsubscribe =
            host.events.subscribe { event, data -> pager.onReceivePagerEvent(event, data.toKuiklyJson()) }
        onDispose { unsubscribe() }
    }
    // Each pager owns its view models, as each Kuikly page did. Without this, `viewModel(key = ...)` in a
    // child page (the wide layout's detail pane) resolved against the hosting window's store
    // (Android Activity / iOS view controller / desktop page), so reopening a conversation handed back
    // the view model of an earlier visit: started once, never refreshed, and deaf to realtime while it
    // was off screen (artin, Compose 版: a thread stuck at his own last message).
    val viewModelStoreOwner = remember(pager) { RaftPagerViewModelStoreOwner() }
    DisposableEffect(pager) {
        onDispose {
            if (pager.isAppeared) pager.onReceivePagerEvent(Pager.PAGER_EVENT_DID_DISAPPEAR, JSONObject())
            pager.onReceivePagerEvent(Pager.PAGER_EVENT_WILL_DESTROY, JSONObject())
            PagerManager.unregister(pager)
            viewModelStoreOwner.viewModelStore.clear()
        }
    }

    // One composition per pager. [args] changing (e.g. the wide detail pane switching to another
    // conversation) creates a NEW pager above; without this key its content would run in the old
    // pager's slot table and every unkeyed `remember` in the page (ThreadPageScreen's payload,
    // instanceId and adaptive close request) would keep the PREVIOUS page's values: the detail
    // stayed on the old channel while the shell had already selected the new one. Kuikly gave each
    // page its own render view, so this is that contract.
    key(pager) {
    // iPhone Duo: the host's system bar buttons for this page's side column (iOS), while the host
    // has switched them on; null everywhere else, and the column draws itself.
    val sideActionHost =
        rememberRaftSideActionHost(
            remember(pager) {
                RaftSideActionHostRegistry.bridgeFor(pager.pageData.params.optString(RaftSideActionHostIdPageDataKey))
            }
        )
    // PROTOTYPE: the host-drawn UINavigationBar registered for this page (iOS), if any. A child
    // page (an app-shell tab) has none of its own and publishes into its host page's bar.
    val ownNativeNavBar =
        remember(pager) {
            RaftNativeNavBarRegistry.bridgeFor(pager.pageData.params.optString(RaftNativeNavBarHostIdPageDataKey))
        }
    val inheritedNativeNavBar = LocalRaftNativeNavBar.current
    val inheritedNativeNavBarScript = LocalRaftNativeNavBarScript.current
    val inheritedWebContainerJsbHost = LocalRaftWebContainerJsbHost.current
    val defaultWebContainerJsbHost = rememberRaftCmpJsbStandardHost(host)
    // Preserve custom/test overrides and same-host bindings, while rebinding nested split-pane
    // RaftPagerHost instances to their own LocalRaftHost so JSB nav.close closes only that pane.
    val webContainerJsbHost =
        if (
            inheritedWebContainerJsbHost != null &&
            (inheritedWebContainerJsbHost !is RaftCmpJsbStandardHost || inheritedWebContainerJsbHost.boundHost === host)
        ) {
            inheritedWebContainerJsbHost
        } else {
            defaultWebContainerJsbHost
        }
    CompositionLocalProvider(
        LocalViewModelStoreOwner provides viewModelStoreOwner,
        LocalActivity provides remember(pager) { RaftPageActivity(pager) },
        LocalRaftPageArgs provides args,
        LocalRaftWebContainerJsbHost provides webContainerJsbHost,
        // The host-drawn tab bar registered for this page (iOS app shell), if any.
        LocalRaftNativeTabBarBridge provides
            remember(pager) {
                RaftNativeTabBarRegistry.bridgeFor(pager.pageData.params.optString(RaftNativeTabBarHostIdPageDataKey))
            },
        // iOS 26+ native Liquid Glass Home server switcher overlay (#proj-mobile:#369), if registered.
        LocalRaftNativeServerSwitcherBridge provides
            remember(pager) {
                RaftNativeServerSwitcherRegistry.bridgeFor(
                    pager.pageData.params.optString(RaftNativeServerSwitcherHostIdPageDataKey)
                )
            },
        LocalRaftSideActionHost provides sideActionHost,
        // PROTOTYPE: the host-drawn UINavigationBar registered for this page (iOS), if any.
        LocalRaftNativeNavBar provides (ownNativeNavBar?.takeIf { it.hostDrawsBar } ?: inheritedNativeNavBar.takeIf { ownNativeNavBar == null }),
        LocalRaftNativeNavBarScript provides (ownNativeNavBar ?: inheritedNativeNavBarScript),
    ) {
        // Whole-app device-local font scaling (no-op when already applied at RaftCmpRoot / RaftCmpToastLayer).
        RaftProvideAppFontScale {
        // Process-wide canonical channel entity store (no-op when already provided at RaftCmpRoot).
        ProvideProcessChannelEntityStore {
        // The app's RaftType sizes follow this window's scale from the page's first frame, not
        // from whenever a design-system theme first composes (RaftProvideAppTypeScale).
        RaftProvideAppTypeScale {
        // Back handlers of an inactive (kept-alive, hidden) page must not fire.
        RaftProvidePageActive(active) {
            // Raft text rendering defaults (CSS line box, ...) for Text calls not built from a token.
            RaftProvideTextRendering {
                // The design-system components' own words (optional, close, clear, loading).
                RaftProvideDesignSystemStrings {
                    // Long-press copy (raftCopyable): host pasteboard + "Copied" toast.
                    RaftProvideDesignSystemCopy(host.capabilities) {
                        // Debug builds fail on design-system misuse (a nameless icon button, ...).
                        RaftProvideDesignSystemMisuse {
                            // Left/right safe area for every page (landscape sensor housing,
                            // a side status bar): content and controls never run under it.
                            RaftPageHorizontalSafeAreaShell {
                                (pager as? ComposeContainer)?.composedContent?.invoke()
                                // The upgrade dialog this page opened (RaftUpgradeDialog.kt), if any.
                                if (RaftUpgradeDialogState.observeRequest()?.pagerId == pager.pagerId) {
                                    RaftDesignSystemTheme { RaftUpgradeDialogHost(pager) }
                                }
                                // Non-owner "Ask an owner for seats" dialog (RaftAskSeatsDialog.kt), if any.
                                if (RaftAskSeatsDialogState.observeRequest()?.pagerId == pager.pagerId) {
                                    RaftDesignSystemTheme { RaftAskSeatsDialogHost(pager) }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
        }
        }
    }
    }
}

/** The view model store of one [RaftPagerHost] page; cleared when that page is destroyed. */
internal class RaftPagerViewModelStoreOwner : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
}

/**
 * Whether the host lifecycle shows the page ([Pager.PAGER_EVENT_DID_APPEAR]). Android / iOS: from
 * RESUMED, as before. Desktop: from STARTED, because Compose Desktop drops a visible window that
 * merely lost focus (the user clicked another app) to STARTED and only a minimized window (or the
 * app hidden with Cmd-H, see the desktop host) to CREATED. Treating focus loss as a disappear hid
 * the wide detail pane (blank right column) and re-ran the resume refresh on every focus regain.
 */
internal fun raftPagerHostLifecycleVisible(
    state: Lifecycle.State,
    visibleFrom: Lifecycle.State = raftPlatformPageVisibleLifecycleState(),
): Boolean = state.isAtLeast(visibleFrom)

/** Window facts a page host reports into [PageData] (dp). */
internal data class RaftPageWindowMetrics(
    val density: Float,
    val statusBarHeight: Float,
    val navigationBarHeight: Float,
    val safeAreaInsets: EdgeInsets,
    val width: Float,
    val height: Float,
)

internal fun PageData.applyRaftWindowMetrics(metrics: RaftPageWindowMetrics) {
    density = metrics.density
    statusBarHeight = metrics.statusBarHeight
    androidBottomBavBarHeight = metrics.navigationBarHeight
    safeAreaInsets = metrics.safeAreaInsets
    pageViewWidth = metrics.width
    pageViewHeight = metrics.height
    deviceWidth = metrics.width
    deviceHeight = metrics.height
    activityWidth = metrics.width
    activityHeight = metrics.height
}
