package build.raft.app.components

import build.raft.designsystem.haptics.rememberRaftHaptics
import build.raft.designsystem.haptics.rememberRaftThresholdHaptic
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import build.raft.app.raftPlatformPullToRefreshStyle
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.theme.RaftTheme

/**
 * Pull-to-refresh for every refreshable list, in the platform's own feel ([RaftPullToRefreshStyle]).
 *
 * - Android: Compose Material 3's own pull-to-refresh, unchanged (default threshold, drag behaviour
 *   and indicator; the list does not move, the indicator slides down from the top edge). Only the
 *   indicator colours come from the design system, and the pull plays the `threshold` haptic as it
 *   passes the trigger (https://raft-design.botiverse.build/design/foundations/haptics).
 * - iOS: UIRefreshControl feel driven by [RaftPullToRefreshController]: the list follows the finger
 *   with UIScrollView's rubber band and the design system's spin loader sits in the gap
 *   ([RaftCupertinoRefreshIndicator]; metrics on [RaftCupertinoTrigger] / [RaftCupertinoHold]).
 *   A wheel or trackpad scroll on an iPad neither pulls nor over-scrolls the top, as on desktop.
 *
 * [isRefreshing] is the caller's store signal; [enabled] gates the gesture and the indicator. Both
 * gestures listen to user-input nested scroll only, so programmatic scrolls and flings pass untouched.
 */
internal enum class RaftPullToRefreshMode {
    /** Standard pull-to-refresh with spinner, threshold haptic, hold gap, and visible refresh. */
    Standard,

    /**
     * Realtime-page silent pull (#proj-mobile:#512): rubber-band overscroll bounce is kept,
     * with no spinner, no threshold haptic, and no hold gap; releasing past threshold invokes
     * [onSilentRefresh] (a 10 s debounced background incremental sync sharing `#500`'s entry).
     */
    Silent,

    /** Completely disabled (e.g. while initial loading skeleton is showing). */
    Disabled,
}

internal val RaftPullToRefreshMode.enabled: Boolean
    get() = this != RaftPullToRefreshMode.Disabled

internal val RaftPullToRefreshMode.silent: Boolean
    get() = this == RaftPullToRefreshMode.Silent

@Composable
internal fun RaftPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    silent: Boolean = false,
    onSilentRefresh: () -> Unit = {},
    contentAlignment: Alignment = Alignment.TopStart,
    style: RaftPullToRefreshStyle = raftPlatformPullToRefreshStyle(),
    /** See [RaftPullToRefreshController.onPullIgnored] (Cupertino; Material reports nothing). */
    onPullIgnored: (reason: String) -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    when (style) {
        RaftPullToRefreshStyle.Material ->
            RaftMaterialPullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = modifier,
                enabled = enabled,
                silent = silent,
                onSilentRefresh = onSilentRefresh,
                contentAlignment = contentAlignment,
                content = content,
            )
        RaftPullToRefreshStyle.Cupertino ->
            RaftCupertinoPullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = modifier,
                enabled = enabled,
                silent = silent,
                onSilentRefresh = onSilentRefresh,
                contentAlignment = contentAlignment,
                onPullIgnored = onPullIgnored,
                content = content,
            )
        // Desktop: no gesture, no indicator; refresh state is the page header's spinner.
        RaftPullToRefreshStyle.None -> Box(modifier, contentAlignment = contentAlignment, content = content)
    }
}

/**
 * Whether a page header's refresh spinner shows (artin task #22). While the user's pull owns the
 * refresh, the pull indicator is the only refresh chrome: the header spinner would duplicate it.
 * Refreshes the user did not pull keep the header spinner.
 */
internal fun raftHeaderRefreshIndicatorVisible(refreshing: Boolean, pullRefreshing: Boolean): Boolean =
    refreshing && !pullRefreshing

/**
 * Hoistable pull state of [RaftStorePullToRefreshBox], so a page header can tell a pulled refresh
 * from any other refresh of the same store flag ([raftHeaderRefreshIndicatorVisible]).
 */
internal class RaftStorePullRefreshState {
    var pulled by mutableStateOf(false)
        internal set

    /** The store is refreshing because of a pull on this box. */
    fun pullRefreshing(refreshing: Boolean): Boolean = refreshing && pulled

    /** The header spinner for the same [refreshing] flag: hidden while the pull indicator shows. */
    fun headerRefreshing(refreshing: Boolean): Boolean =
        raftHeaderRefreshIndicatorVisible(refreshing, pullRefreshing(refreshing))
}

@Composable
internal fun rememberRaftStorePullRefreshState(): RaftStorePullRefreshState = remember { RaftStorePullRefreshState() }

/**
 * [RaftPullToRefreshBox] over a store whose [refreshing] flag also covers refreshes the user did
 * not pull (open, resume, realtime, retry). The indicator follows only a refresh this box asked
 * for; a pull while the store is already refreshing joins that refresh instead of starting
 * another, so [onRefresh] (the page's store Refresh intent) runs once per idle pull.
 */
@Composable
internal fun RaftStorePullToRefreshBox(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    silent: Boolean = false,
    onSilentRefresh: () -> Unit = {},
    contentAlignment: Alignment = Alignment.TopStart,
    pullState: RaftStorePullRefreshState = rememberRaftStorePullRefreshState(),
    content: @Composable BoxScope.() -> Unit,
) {
    LaunchedEffect(refreshing, silent) {
        if (!refreshing || silent) pullState.pulled = false
    }
    // A hoisted state outlives this box: if the box leaves mid-refresh, nothing would clear the
    // pull, and a later refresh the user did not pull would read as pulled.
    DisposableEffect(pullState) {
        onDispose { pullState.pulled = false }
    }
    val latestRefreshing by rememberUpdatedState(refreshing)
    RaftPullToRefreshBox(
        isRefreshing = if (silent) false else pullState.pullRefreshing(refreshing),
        onRefresh = {
            if (!silent) {
                pullState.pulled = true
                if (!latestRefreshing) onRefresh()
            }
        },
        modifier = modifier,
        enabled = enabled,
        silent = silent,
        onSilentRefresh = onSilentRefresh,
        contentAlignment = contentAlignment,
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RaftMaterialPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    silent: Boolean,
    onSilentRefresh: () -> Unit,
    contentAlignment: Alignment,
    content: @Composable BoxScope.() -> Unit,
) {
    val standardEnabled = enabled && !silent
    val silentEnabled = enabled && silent
    val state = rememberPullToRefreshState()
    val colors = RaftTheme.colors
    // The pull's threshold buzz (raft-design foundations/haptics: pull to refresh, `threshold` as the
    // indicator turns armed). A Material pull can be taken back, so crossing again after moving clearly
    // back under the line buzzes again; the design system's dead zone keeps a hovering finger quiet.
    val thresholdHaptic = rememberRaftThresholdHaptic()
    val triggerPx = with(LocalDensity.current) { PullToRefreshDefaults.PositionalThreshold.toPx() }
    val latestRefreshing by rememberUpdatedState(isRefreshing)
    val latestOnSilentRefresh by rememberUpdatedState(onSilentRefresh)
    val latestTriggerPx by rememberUpdatedState(triggerPx)
    LaunchedEffect(state, thresholdHaptic, triggerPx, standardEnabled) {
        if (!standardEnabled) return@LaunchedEffect
        var previous = 0f
        snapshotFlow { state.distanceFraction to latestRefreshing }.collect { (fraction, refreshing) ->
            val distancePx = fraction * triggerPx
            when {
                // The indicator held or springing back during a refresh is not a pull: seed, no buzz.
                refreshing -> thresholdHaptic.start(distancePx, triggerPx)
                previous <= 0f && fraction > 0f -> {
                    thresholdHaptic.start(0f, triggerPx)
                    thresholdHaptic.update(distancePx, triggerPx)
                }
                else -> thresholdHaptic.update(distancePx, triggerPx)
            }
            previous = fraction
        }
    }
    // #proj-mobile:#512: observe unconsumed downward overscroll without consuming it so Android's
    // native stretch overscroll (rubber-band) remains intact; on release past threshold, invoke
    // silent debounced sync with no spinner, no haptic, and no hold gap.
    val silentOverscroll = remember { FloatArray(1) }
    LaunchedEffect(silentEnabled) {
        if (!silentEnabled) silentOverscroll[0] = 0f
    }
    val silentConnection =
        remember(silentOverscroll) {
            object : NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source == NestedScrollSource.UserInput && available.y > 0f) {
                        silentOverscroll[0] += available.y
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    val pulled = silentOverscroll[0]
                    silentOverscroll[0] = 0f
                    if (pulled * 0.5f >= latestTriggerPx) {
                        latestOnSilentRefresh()
                    }
                    return Velocity.Zero
                }
            }
        }
    val boxModifier =
        if (silentEnabled) {
            modifier
                // Observe upward finger drag on Initial pass before AndroidEdgeEffectOverscrollEffect
                // consumes it to un-stretch, and reset on every fresh Press so stale overscroll never leaks.
                .pointerInput(silentOverscroll) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            when (event.type) {
                                PointerEventType.Press -> silentOverscroll[0] = 0f
                                PointerEventType.Move ->
                                    if (silentOverscroll[0] > 0f) {
                                        val change = event.changes.firstOrNull { it.pressed } ?: continue
                                        val dy = change.position.y - change.previousPosition.y
                                        if (dy < 0f) {
                                            silentOverscroll[0] = (silentOverscroll[0] + dy).coerceAtLeast(0f)
                                        }
                                    }
                                else -> Unit
                            }
                        }
                    }
                }
                .nestedScroll(silentConnection)
        } else {
            modifier.pullToRefresh(
                isRefreshing = if (standardEnabled) isRefreshing else false,
                state = state,
                enabled = standardEnabled,
                onRefresh = onRefresh,
            )
        }
    Box(
        boxModifier,
        contentAlignment = contentAlignment,
    ) {
        content()
        if (standardEnabled) {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = isRefreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = colors.layerPopover,
                color = colors.foreground,
            )
        }
    }
}

@Composable
private fun RaftCupertinoPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    silent: Boolean,
    onSilentRefresh: () -> Unit,
    contentAlignment: Alignment,
    onPullIgnored: (reason: String) -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val style = RaftPullToRefreshStyle.Cupertino
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val geometry = remember(density) { raftPullToRefreshGeometry(style, density) }
    val controller = remember(scope) { RaftPullToRefreshController(style, scope, geometry) }
    val latestOnRefresh by rememberUpdatedState(onRefresh)
    val latestOnSilentRefresh by rememberUpdatedState(onSilentRefresh)
    val latestOnPullIgnored by rememberUpdatedState(onPullIgnored)
    SideEffect {
        controller.geometry = geometry
        controller.onRefresh = { latestOnRefresh() }
        controller.onSilentRefresh = { latestOnSilentRefresh() }
        controller.onPullIgnored = { reason -> latestOnPullIgnored(reason) }
    }
    LaunchedEffect(controller, silent) { controller.onSilentModeChanged(silent) }
    LaunchedEffect(controller, isRefreshing) { controller.onStoreRefreshingChanged(isRefreshing) }
    LaunchedEffect(controller, enabled) { controller.onEnabledChanged(enabled) }

    Box(
        modifier
            .onSizeChanged { controller.viewportPx = it.height.toFloat() }
            // Watches (never consumes) the pointer events on their way to the list, so a wheel or
            // trackpad scroll does not pull (raftPullToRefreshPointerScrolling).
            .pointerInput(controller) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val type = event.changes.firstOrNull()?.type ?: continue
                        controller.pointerScrolling =
                            raftPullToRefreshPointerScrolling(controller.pointerScrolling, event.type, type)
                    }
                }
            }
            .nestedScroll(controller.nestedScrollConnection)
            .clipToBounds(),
        contentAlignment = contentAlignment,
        propagateMinConstraints = true,
    ) {
        if (enabled && !silent) {
            // Behind the content, clipped to the gap it reveals.
            Box(
                Modifier.matchParentSize().drawWithContent {
                    clipRect(bottom = controller.contentOffset) { this@drawWithContent.drawContent() }
                },
            ) {
                RaftCupertinoRefreshIndicator(controller, Modifier.align(Alignment.TopCenter))
            }
        }
        Box(
            Modifier.graphicsLayer { translationY = controller.contentOffset },
            contentAlignment = contentAlignment,
            content = content,
        )
    }
}

internal fun raftPullToRefreshGeometry(style: RaftPullToRefreshStyle, density: Density): RaftPullToRefreshGeometry =
    with(density) {
        when (style) {
            RaftPullToRefreshStyle.Material ->
                RaftPullToRefreshGeometry(
                    triggerPx = PullToRefreshDefaults.PositionalThreshold.toPx(),
                    indicatorHoldPx = PullToRefreshDefaults.PositionalThreshold.toPx(),
                    coefficient = RaftMaterialRubberBandCoefficient,
                )
            RaftPullToRefreshStyle.Cupertino,
            RaftPullToRefreshStyle.None ->
                RaftPullToRefreshGeometry(
                    triggerPx = RaftCupertinoTrigger.toPx(),
                    indicatorHoldPx = RaftCupertinoHold.toPx(),
                    coefficient = RaftCupertinoRubberBandCoefficient,
                )
        }
    }

/**
 * The iOS pull indicator is the design system's spin loader ([RaftSpinner], raft-ui Spinner),
 * centred in the revealed gap (up to the hold band). While pulling, its four pixels light up
 * clockwise with the pull. It spins from the moment the pull commits at the threshold (with
 * UIRefreshControl's commit haptic) through the refresh, and keeps spinning while the gap springs
 * closed after it, as UIRefreshControl's spinner does after `endRefreshing()`.
 */
@Composable
private fun RaftCupertinoRefreshIndicator(controller: RaftPullToRefreshController, modifier: Modifier) {
    val color = RaftTheme.colors.foregroundMuted
    // The iOS-style pull plays a threshold buzz where UIRefreshControl does (RaftHaptics: light impact).
    val haptic = rememberRaftHaptics()
    val committed by remember(controller) {
        derivedStateOf { controller.armed || controller.showsRefreshing }
    }
    var spinning by remember(controller) { mutableStateOf(false) }
    val phase = controller.phase
    LaunchedEffect(committed, phase) {
        when {
            committed -> spinning = true
            // Released short of the threshold or back at rest: the light follows the pull again.
            phase == RaftPullToRefreshPhase.Idle || phase == RaftPullToRefreshPhase.Pulling -> spinning = false
        }
    }
    LaunchedEffect(controller) {
        snapshotFlow { controller.phase == RaftPullToRefreshPhase.Pulling }.collect { if (it) haptic.prepare() }
    }
    LaunchedEffect(controller) {
        snapshotFlow { controller.armed }.collect { if (it) haptic.threshold() }
    }
    val layer =
        modifier.graphicsLayer {
            val band = controller.contentOffset.coerceAtMost(controller.geometry.indicatorHoldPx)
            translationY = (band - size.height) / 2f
            alpha = if (spinning) 1f else controller.pullProgress
        }
    if (spinning) {
        RaftSpinner(modifier = layer, size = RaftCupertinoSpinnerSize, color = color)
    } else {
        // Before the threshold the light walks with the pull: step n lights the n-th pixel.
        val step by remember(controller) {
            derivedStateOf { (controller.pullProgress * 3.999f).toInt() }
        }
        RaftSpinner(modifier = layer, size = RaftCupertinoSpinnerSize, color = color, stillStep = step)
    }
}

private const val RaftMaterialRubberBandCoefficient = 0.5f

/** UIScrollView's rubber-band constant (`c = 0.55`, the widely reproduced UIKit value). */
private const val RaftCupertinoRubberBandCoefficient = 0.55f

/**
 * Content offset at which an iOS pull commits. Apple does not document UIRefreshControl's
 * threshold; Flutter's iOS-fidelity port (`CupertinoSliverRefreshControl`,
 * `_defaultRefreshTriggerPullDistance = 100.0`) commits at 100pt of visible overscroll, and so
 * does this (the content offset, after the rubber band). It exceeds [RaftCupertinoHold], so the
 * indicator finishes filling in after the gap passes its resting height, as on the system control.
 */
private val RaftCupertinoTrigger = 100.dp

/**
 * Gap held open while refreshing: UIRefreshControl's own height, 60pt (observed default frame
 * height; the scroll view's top inset grows by it while refreshing, Apple does not document it).
 * Flutter's iOS port uses the same (`_defaultRefreshIndicatorExtent = 60.0`).
 */
private val RaftCupertinoHold = 60.dp
private val RaftCupertinoSpinnerSize = RaftSpinnerSize.Md
