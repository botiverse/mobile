package build.raft.designsystem.components

import build.raft.designsystem.haptics.rememberRaftHaptics
import build.raft.designsystem.haptics.rememberRaftThresholdHaptic
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import build.raft.designsystem.theme.RaftTheme

/**
 * Pull-to-refresh for a refreshable list, in the platform's own feel ([RaftPullToRefreshStyle]; raft-ui
 * PullToRefresh, https://raft-design.botiverse.build/components/pull-to-refresh.md).
 *
 * - Android ([RaftPullToRefreshStyle.Material]): Compose Material 3's own pull-to-refresh, unchanged
 *   (80dp threshold, drag behaviour and indicator; the list does not move, the indicator slides down from
 *   the top edge). Only the indicator colours come from the design system, and the pull plays the
 *   `threshold` haptic as it passes the trigger, again after moving back out of the 12dp dead zone
 *   (https://raft-design.botiverse.build/design/foundations/haptics).
 * - iOS ([RaftPullToRefreshStyle.Cupertino]): UIRefreshControl feel driven by [RaftPullToRefreshController]:
 *   the list follows the finger with UIScrollView's rubber band and the design system's spin loader sits
 *   in the gap ([RaftCupertinoRefreshIndicator]; metrics on [RaftCupertinoTrigger] / [RaftCupertinoHold]);
 *   the pull commits, and buzzes once, as it crosses the threshold. A wheel or trackpad scroll on an iPad
 *   neither pulls nor over-scrolls the top, as on desktop.
 * - Desktop, and the iPad app on a Mac ([RaftPullToRefreshStyle.None]): no gesture, no indicator.
 *
 * [isRefreshing] is the caller's store signal; [enabled] gates the gesture and the indicator. Both
 * gestures listen to user-input nested scroll only, so programmatic scrolls and flings pass untouched.
 * [silent] (#proj-mobile:#512) keeps the rubber band but shows no spinner, plays no haptic and holds no
 * gap; a release past the threshold calls [onSilentRefresh] instead of [onRefresh]. [onPullIgnored]
 * reports a pull that started nothing (iOS style past threshold while disabled/refreshing, and Android
 * silent pulls that stop short of the threshold or are disabled).
 */
@Composable
fun RaftPullToRefresh(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    silent: Boolean = false,
    onSilentRefresh: () -> Unit = {},
    contentAlignment: Alignment = Alignment.TopStart,
    style: RaftPullToRefreshStyle = raftPlatformPullToRefreshStyle(),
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
                onPullIgnored = onPullIgnored,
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

private const val RaftMaterialSilentIgnoredMinFraction = 0.25f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RaftMaterialPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    silent: Boolean,
    onSilentRefresh: () -> Unit,
    onPullIgnored: (reason: String) -> Unit,
    contentAlignment: Alignment,
    content: @Composable BoxScope.() -> Unit,
) {
    val standardEnabled = enabled && !silent
    val state = rememberPullToRefreshState()
    val colors = RaftTheme.colors
    // The pull's threshold buzz (raft-design foundations/haptics: pull to refresh, `threshold` as the
    // indicator turns armed). A Material pull can be taken back, so crossing again after moving clearly
    // back under the line buzzes again; the design system's dead zone keeps a hovering finger quiet.
    val thresholdHaptic = rememberRaftThresholdHaptic()
    val triggerPx = with(LocalDensity.current) { PullToRefreshDefaults.PositionalThreshold.toPx() }
    val latestEnabled by rememberUpdatedState(enabled)
    val latestRefreshing by rememberUpdatedState(isRefreshing)
    val latestOnSilentRefresh by rememberUpdatedState(onSilentRefresh)
    val latestOnPullIgnored by rememberUpdatedState(onPullIgnored)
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
    // #proj-mobile:#773: track mouse/trackpad scroll on Initial pass so wheel scrolls never pull
    // to refresh or stretch-overscroll at the top, matching Cupertino/desktop.
    val pointerScrolling = remember { BooleanArray(1) }
    val silentOverscroll = remember { FloatArray(1) }
    LaunchedEffect(silent) {
        if (!silent) silentOverscroll[0] = 0f
    }
    val pointerScrollGate =
        remember(pointerScrolling) {
            object : NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset =
                    if (pointerScrolling[0] && source == NestedScrollSource.UserInput && available.y > 0f) {
                        Offset(0f, available.y)
                    } else {
                        Offset.Zero
                    }
            }
        }
    val silentConnection =
        remember(silentOverscroll, pointerScrolling) {
            object : NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source == NestedScrollSource.UserInput && available.y > 0f) {
                        if (pointerScrolling[0]) return Offset(0f, available.y)
                        silentOverscroll[0] += available.y
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    val pulled = silentOverscroll[0]
                    silentOverscroll[0] = 0f
                    if (pointerScrolling[0]) return Velocity.Zero
                    val effectivePull = pulled * 0.5f
                    when {
                        !latestEnabled ->
                            if (effectivePull >= latestTriggerPx) {
                                latestOnPullIgnored("disabled")
                            }
                        effectivePull >= latestTriggerPx -> latestOnSilentRefresh()
                        effectivePull >= latestTriggerPx * RaftMaterialSilentIgnoredMinFraction ->
                            latestOnPullIgnored("below_threshold")
                    }
                    return Velocity.Zero
                }
            }
        }
    val boxModifier =
        if (silent) {
            modifier
                // Observe pointer type & upward finger drag on Initial pass before
                // AndroidEdgeEffectOverscrollEffect consumes it to un-stretch, and reset on every
                // fresh Press or wheel scroll so stale overscroll never leaks.
                .pointerInput(silentOverscroll, pointerScrolling) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pointerType = event.changes.firstOrNull()?.type
                            if (pointerType != null) {
                                pointerScrolling[0] =
                                    raftPullToRefreshPointerScrolling(pointerScrolling[0], event.type, pointerType)
                            }
                            if (pointerScrolling[0]) {
                                silentOverscroll[0] = 0f
                                continue
                            }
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
            modifier
                .pointerInput(pointerScrolling) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pointerType = event.changes.firstOrNull()?.type ?: continue
                            pointerScrolling[0] =
                                raftPullToRefreshPointerScrolling(pointerScrolling[0], event.type, pointerType)
                        }
                    }
                }
                .pullToRefresh(
                    isRefreshing = if (standardEnabled) isRefreshing else false,
                    state = state,
                    enabled = standardEnabled,
                    onRefresh = onRefresh,
                )
                .nestedScroll(pointerScrollGate)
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
        RaftCupertinoPullToRefreshLayers(controller, showIndicator = enabled && !silent, contentAlignment, content)
    }
}

/** The iOS pull's two layers: the indicator behind, clipped to the gap the content reveals, and the content moved down by it. */
@Composable
private fun BoxScope.RaftCupertinoPullToRefreshLayers(
    controller: RaftPullToRefreshController,
    showIndicator: Boolean,
    contentAlignment: Alignment,
    content: @Composable BoxScope.() -> Unit,
) {
    if (showIndicator) {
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

/**
 * Screenshots only (the gallery): [style]'s look with the list pulled [pullFraction] (0..1, short of the
 * threshold, where nothing animates yet) of the way to its threshold, through the same indicator and
 * layers as [RaftPullToRefresh].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RaftPullToRefreshPulledPreview(
    style: RaftPullToRefreshStyle,
    pullFraction: Float,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    when (style) {
        RaftPullToRefreshStyle.Material -> {
            val state = rememberPullToRefreshState()
            LaunchedEffect(state, pullFraction) { state.snapTo(pullFraction) }
            val colors = RaftTheme.colors
            Box(modifier) {
                content()
                PullToRefreshDefaults.Indicator(
                    state = state,
                    isRefreshing = false,
                    modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = colors.layerPopover,
                    color = colors.foreground,
                )
            }
        }
        RaftPullToRefreshStyle.Cupertino -> {
            val scope = rememberCoroutineScope()
            val density = LocalDensity.current
            val controller =
                remember(scope, density, pullFraction) {
                    val geometry = raftPullToRefreshGeometry(RaftPullToRefreshStyle.Cupertino, density)
                    RaftPullToRefreshController(RaftPullToRefreshStyle.Cupertino, scope, geometry).apply {
                        // Finger travel for a content offset of pullFraction of the trigger (the rubber band inverted).
                        val dimension = geometry.triggerPx * 8f
                        viewportPx = dimension
                        onPullDown(raftRubberBandPull(pullFraction * geometry.triggerPx, dimension, geometry.coefficient))
                    }
                }
            Box(modifier.clipToBounds(), propagateMinConstraints = true) {
                RaftCupertinoPullToRefreshLayers(controller, showIndicator = true, Alignment.TopStart, content)
            }
        }
        RaftPullToRefreshStyle.None -> Box(modifier, content = content)
    }
}

/** The iPad app on a Mac pulls like the desktop app (none: a wheel or trackpad over-scroll cannot pull); iPhone and iPad keep the iOS pull. */
fun raftIosPullToRefreshStyle(onMac: Boolean): RaftPullToRefreshStyle =
    if (onMac) RaftPullToRefreshStyle.None else RaftPullToRefreshStyle.Cupertino

/** The platform's own pull-to-refresh feel: Android Material 3, iOS UIRefreshControl-style ([raftIosPullToRefreshStyle]), desktop none. */
expect fun raftPlatformPullToRefreshStyle(): RaftPullToRefreshStyle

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
