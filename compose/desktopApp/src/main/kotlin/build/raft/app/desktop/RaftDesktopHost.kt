package build.raft.app.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import build.raft.app.RaftDesktopDownloadBar
import build.raft.app.cmp.RaftCmpRoot
import build.raft.app.cmp.RaftCmpToastLayer
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.nav.RaftPageStackDisplay
import build.raft.designsystem.components.LocalRaftWindowTitleBar

/**
 * Renders [navigator]'s back stack with Navigation 3: :shared's [RaftPageStackDisplay], a
 * `NavDisplay` over [RaftDesktopNavigator.pages] with the shared stack scene. Every page stays
 * composed while it is on the stack (its state and ViewModels survive a page opened on top, like an
 * Android Activity) but only the top one is laid out and drawn. Each page gets its own host (bridge,
 * navigator, events) and ViewModel store, cleared when the page leaves the stack. Esc / Cmd+[ go back. A mouse's back / forward
 * buttons step through the shell's history ([RaftDesktopNavigator.history]).
 */
@Composable
fun RaftDesktopHost(
    navigator: RaftDesktopNavigator,
    fallbackWindowSize: () -> DpSize = { DpSize.Unspecified },
) {
    // The window's one toast host, over every page of the stack (each page's RaftCmpRoot uses it).
    RaftCmpToastLayer {
        Box(Modifier.fillMaxSize()) {
            RaftDesktopNavDisplay(navigator) { page ->
                RaftDesktopPageContent(navigator, page, fallbackWindowSize)
            }
            // Downloads outlive their file page: the window says how they are going.
            RaftDesktopDownloadBar(Modifier.align(Alignment.BottomEnd))
        }
    }
}

/**
 * The back stack's `NavDisplay` ([RaftPageStackDisplay]) with the window's back input; [pageContent]
 * draws one entry. Back with only the root page left does nothing here: the key handler leaves the
 * key unconsumed (the shell's own back handling — closing a pane, its wide history — gets it) and
 * `NavDisplay`'s back handler is off (no previous entry) and a no-op anyway.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun RaftDesktopNavDisplay(
    navigator: RaftDesktopNavigator,
    pageContent: @Composable (RaftDesktopPage) -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            // Bubbling, not preview: a focused popup, menu or suggestion list that handles Esc itself
            // (closing) wins over going back.
            .onKeyEvent { event ->
                val back =
                    event.type == KeyEventType.KeyDown &&
                        (event.key == Key.Escape || (event.isMetaPressed && event.key == Key.LeftBracket))
                back && navigator.back()
            }
            // Initial pass: no control below uses the side buttons, and a list that consumes the
            // press for its own scrolling must not swallow them.
            .onPointerEvent(PointerEventType.Press, pass = PointerEventPass.Initial) { event ->
                raftDesktopHistoryMouseButton(event.button)?.let(navigator::history)
            }
    ) {
        RaftPageStackDisplay(navigator.stack, pageContent = pageContent)
    }
}

@Composable
private fun RaftDesktopPageContent(
    navigator: RaftDesktopNavigator,
    page: RaftDesktopPage,
    fallbackWindowSize: () -> DpSize,
) {
    val transport = remember { RaftDesktopBridgeTransport(onClosePage = { navigator.close(page) }) }
    val host =
        remember {
            RaftCmpHost(
                capabilities = BridgeWireHostCapabilities(transport),
                navigator = navigator.navigatorFor(page),
                bridgeTransport = transport,
                events = page.events,
            )
        }
    // Window facts for the adaptive layout (rail + split panes at >= 744dp): seed synchronously
    // when constructing the publisher before RaftCmpRoot creates its pager (replayed via sticky
    // events ahead of Frame 1), then republish on every resize. A page under the top one is 0x0
    // and publishes nothing. Logging is deferred to LaunchedEffect so composition stays I/O-free.
    val density = LocalDensity.current.density
    val windowInfo = LocalWindowInfo.current
    val initialSize =
        remember {
            Snapshot.withoutReadObservation {
                raftDesktopInitialAdaptivePaneSize(
                    isTopPage = navigator.pages.lastOrNull() === page,
                    containerSize = windowInfo.containerSize,
                    fallbackWindowSize = fallbackWindowSize(),
                    density = density,
                )
            }
        }
    var size by remember { mutableStateOf(initialSize) }
    val (publisher, seededInitialPane) =
        remember {
            val instance = RaftDesktopAdaptivePanePublisher(page.events::sendSticky)
            val seeded = instance.publish(initialSize.width, initialSize.height, density)
            instance to seeded
        }
    LaunchedEffect(Unit) {
        if (seededInitialPane) {
            log(
                "adaptive pane seed page=${page.args.pageName} widthPx=${initialSize.width} " +
                    "heightPx=${initialSize.height} density=$density"
            )
        }
    }
    // macOS: the title bar's band over the window's top as the page's top safe area (a page header
    // starts under the traffic lights; the wide top bar covers the band itself).
    val insetsPublisher = remember { RaftDesktopWindowInsetsPublisher(page.events::send) }
    val titleBarBand = LocalRaftWindowTitleBar.current.height
    // After the first composition is applied, i.e. after the page subscribed to page.events
    // (and after RaftAppSafeArea registered its pager-event observer for window insets).
    LaunchedEffect(size, density, titleBarBand) {
        val resized = publisher.publish(size.width, size.height, density)
        // Again with each resize: a page part that observes the insets may have joined since.
        val insets = insetsPublisher.publish(titleBarBand, density, resend = resized)
        if (resized || insets) {
            log(
                "adaptive pane page=${page.args.pageName} widthPx=${size.width} heightPx=${size.height} " +
                    "density=$density titleBarBand=$titleBarBand"
            )
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
        RaftCmpRoot(args = page.args, host = host)
    }
}
