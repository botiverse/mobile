package build.raft.app.agents

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.app.RaftAppAvatarSticker
import build.raft.app.shell.RaftAppBottomTabBarHostZIndex
import build.raft.app.RaftAvatarKind
import build.raft.app.RaftAvatarWithStatus
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftFloatingPillChromeSpec
import build.raft.app.RaftFloatingPillEdge
import build.raft.app.shell.RaftHorizontalSafeArea
import build.raft.app.RaftLucideIconName
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.raftImeBottomPx
import build.raft.app.data.CODEX_REALTIME_CALL_MAX_MINUTES
import build.raft.app.data.CodexRealtimeAudioRoute
import build.raft.app.data.AgentVoiceCallEndReason
import build.raft.app.data.AgentVoiceCallPhase
import build.raft.app.data.AgentVoiceCallProblem
import build.raft.app.data.AgentVoiceCallState
import build.raft.app.data.AgentVoiceCaption
import build.raft.app.data.SharedAgentVoiceCallStore
import build.raft.app.data.formatAgentVoiceCallClock
import build.raft.app.data.raftNowEpochMillis
import build.raft.app.model.MemberKind
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.raftHorizontalSafeArea
import build.raft.app.raftMemberAvatarCacheSubject
import build.raft.app.shell.raftWindowTopSafeAreaPadding
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconToggleButton
import build.raft.designsystem.components.RaftScrollbarSize
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftMaskFadeY
import build.raft.designsystem.components.raftScrollbar
import build.raft.designsystem.gesture.raftKeepsBackSwipe
import build.raft.designsystem.gesture.raftKeepsEdgeTouches
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Floating call card of a Codex Realtime voice call (`#wg-mobile-sync:#480`), mirroring web
// `AgentVoiceCallWindow.tsx`, `AgentVoiceCallCard.tsx`, and `AgentVoiceCallPanel.tsx` (no feedback, no
// "Sound off": Speaker switches the route).
// Mounted once at the app shell root (and on standalone pushed pages when outside the shell)
// so an active call survives tab switches, navigation, and server switches without blocking
// interaction with the conversation behind it.

/** True inside an ancestor host that already mounts [AgentVoiceCallOverlayHost]. */
internal val LocalAgentVoiceCallHostMounted = compositionLocalOf { false }

/** Above content and bottom tab bar, below modals/popovers/banners/toasts (mirrors web `z-app`). */
internal const val AgentVoiceCallOverlayZIndex: Float = RaftAppBottomTabBarHostZIndex + 0.25f

internal const val AgentVoiceCallCollapseButtonTestTag: String = "agent-voice-call-collapse"
internal const val AgentVoiceCallEdgePillTestTag: String = "agent-voice-call-edge-pill"
internal const val AgentVoiceCallWideCollapsedCardTestTag: String = "agent-voice-call-collapsed-card"
internal const val AgentVoiceCallCollapsedExpandTestTag: String = "agent-voice-call-collapsed-expand"
internal const val AgentVoiceCallCaptionsJumpButtonTestTag: String = "agent-voice-call-captions-jump"
internal const val AgentVoiceCallPillClockTestTag: String = "agent-voice-call-pill-clock"
internal const val AgentVoiceCallPillMutedTestTag: String = "agent-voice-call-pill-muted"
internal const val AgentVoiceCallPillSpeakingRingTestTag: String = "agent-voice-call-pill-speaking-ring"
internal const val AgentVoiceCallPillStatusDotTestTag: String = "agent-voice-call-pill-status-dot"

/**
 * Non-pill container corner radius for collapsed voice-call floating surfaces (`raft-design#1677`,
 * `slock#19189` `rounded-container` / `rounded-l-container`, never full pill).
 */
internal val AgentVoiceCallCollapsedCornerRadius: Dp = RaftRadius.Container

/** Bounded scrollable caption pane height cap (mirrors web `max-h-[min(12rem,32dvh)]`, `slock#19170`). */
internal val AgentVoiceCallCaptionsDefaultMaxHeight: Dp = 192.dp
internal val AgentVoiceCallCaptionsMinMaxHeight: Dp = 96.dp
internal const val AgentVoiceCallCaptionsViewportHeightFraction: Float = 0.32f
private val AgentVoiceCallCaptionsAtBottomThreshold: Dp = 24.dp
private const val AgentVoiceCallCaptionsBottomSentinelKey: String = "agent-voice-call-captions-bottom-sentinel"

internal fun resolveAgentVoiceCallCaptionsMaxHeight(viewportHeight: Dp): Dp {
    if (viewportHeight <= 0.dp) return AgentVoiceCallCaptionsDefaultMaxHeight
    return (viewportHeight * AgentVoiceCallCaptionsViewportHeightFraction)
        .coerceAtMost(AgentVoiceCallCaptionsDefaultMaxHeight)
        .coerceAtLeast(AgentVoiceCallCaptionsMinMaxHeight)
}

/**
 * Resolves physical corner radii and horizontal padding for the compact/phone collapsed voice-call
 * edge tab (`raft-design#1677`, `slock#19189`):
 * - Uses [AgentVoiceCallCollapsedCornerRadius] (`RaftRadius.Container`, NOT full pill).
 * - Docked Right (default): flat physical right edge (`0.dp`), rounded left corners (`Container`).
 * - Docked Left: flat physical left edge (`0.dp`), rounded right corners (`Container`).
 * - Detached mid-drag: all four corners rounded with `Container`.
 */
internal fun resolveAgentVoiceCallCollapsedEdgeChromeSpec(
    edge: RaftFloatingPillEdge,
    isDetached: Boolean,
): RaftFloatingPillChromeSpec =
    when {
        isDetached ->
            RaftFloatingPillChromeSpec(
                topLeftDp = AgentVoiceCallCollapsedCornerRadius,
                topRightDp = AgentVoiceCallCollapsedCornerRadius,
                bottomRightDp = AgentVoiceCallCollapsedCornerRadius,
                bottomLeftDp = AgentVoiceCallCollapsedCornerRadius,
                leftPaddingDp = 9.dp,
                rightPaddingDp = 9.dp,
            )
        edge == RaftFloatingPillEdge.Left ->
            RaftFloatingPillChromeSpec(
                topLeftDp = 0.dp,
                topRightDp = AgentVoiceCallCollapsedCornerRadius,
                bottomRightDp = AgentVoiceCallCollapsedCornerRadius,
                bottomLeftDp = 0.dp,
                leftPaddingDp = 8.dp,
                rightPaddingDp = 10.dp,
            )
        else ->
            RaftFloatingPillChromeSpec(
                topLeftDp = AgentVoiceCallCollapsedCornerRadius,
                topRightDp = 0.dp,
                bottomRightDp = 0.dp,
                bottomLeftDp = AgentVoiceCallCollapsedCornerRadius,
                leftPaddingDp = 10.dp,
                rightPaddingDp = 8.dp,
            )
    }

private val AgentVoiceCallCardMaxWidth = 360.dp
private val AgentVoiceCallCardHorizontalInset = 12.dp
private val AgentVoiceCallCardTopGap = 12.dp
private val AgentVoiceCallCardBottomGap = 16.dp
private val AgentVoiceCallDragMaxOverscroll = 20.dp
private val AgentVoiceCallDragHandleWidth = 32.dp
private val AgentVoiceCallDragHandleHeight = 4.dp
private val AgentVoiceCallDragHandleRadius = 2.dp
private val AgentVoiceCallDragHandleTopInset = 6.dp
private const val AgentVoiceCallDragHandleAlpha = 0.35f
private val AgentVoiceCallCardRestElevationLight = 4.dp
private val AgentVoiceCallCardRestElevationDark = 8.dp
private val AgentVoiceCallCardDragElevationLight = 10.dp
private val AgentVoiceCallCardDragElevationDark = 14.dp
private const val AgentVoiceCallOverscrollSpringDamping = 0.78f
private val AgentVoiceCallSpeakingRingStroke = 2.dp
private val AgentVoiceCallSpeakingRingPadding = 2.dp
private const val AgentVoiceCallTabularFiguresFeature = "tnum"

/** Physical top-left pixel coordinate of the floating voice call card inside its overlay host. */
internal data class AgentVoiceCallFloatingOffset(
    val xPx: Float,
    val yPx: Float,
)

/**
 * Container, card, safe-area, and keyboard geometry (in physical pixels) used to compute the
 * default placement and clamp dragged coordinates of the floating Agent Voice call card.
 */
internal data class AgentVoiceCallFloatingBounds(
    val hostWidthPx: Float,
    val hostHeightPx: Float,
    val cardWidthPx: Float,
    val cardHeightPx: Float,
    val leftSafeAreaPx: Float = 0f,
    val rightSafeAreaPx: Float = 0f,
    val topSafeAreaPx: Float = 0f,
    val bottomSafeAreaPx: Float = 0f,
    val imeBottomPx: Float = 0f,
    val horizontalInsetPx: Float = 0f,
    val topGapPx: Float = 0f,
    val bottomGapPx: Float = 0f,
    val wide: Boolean = false,
    val isLtr: Boolean = true,
)

/** Single-axis result of applying an incremental pointer drag delta. */
internal data class AgentVoiceCallDragAxisStep(
    val positionPx: Float,
    val rawOverscrollPx: Float,
)

/** Saved floating-card placement (in dp, top-left inside the overlay host) for an active call. */
internal data class AgentVoiceCallSavedPosition(
    val sessionKey: String,
    val xDp: Float,
    val yDp: Float,
)

/**
 * Session-scoped holder for the user's dragged floating-card position so repositioning the card
 * on one screen (for example a pushed phone DM) carries across navigation back to the app shell
 * or another conversation while the same call stays live. Backed by [MutableStateFlow] rather
 * than top-level Compose snapshot state.
 */
internal class AgentVoiceCallFloatingPositionHolder {
    private val mutablePosition = MutableStateFlow<AgentVoiceCallSavedPosition?>(null)

    val position: StateFlow<AgentVoiceCallSavedPosition?> = mutablePosition.asStateFlow()

    fun currentOffsetPx(
        sessionKey: String,
        density: Density,
    ): AgentVoiceCallFloatingOffset? {
        val saved = mutablePosition.value ?: return null
        if (saved.sessionKey != sessionKey) return null
        if (!saved.xDp.isFinite() || !saved.yDp.isFinite() || density.density <= 0f) return null
        return AgentVoiceCallFloatingOffset(
            xPx = saved.xDp * density.density,
            yPx = saved.yDp * density.density,
        )
    }

    fun save(
        sessionKey: String,
        xDp: Float,
        yDp: Float,
    ) {
        if (sessionKey.isBlank() || !xDp.isFinite() || !yDp.isFinite()) return
        mutablePosition.value = AgentVoiceCallSavedPosition(sessionKey = sessionKey, xDp = xDp, yDp = yDp)
    }

    fun clear() {
        if (mutablePosition.value != null) {
            mutablePosition.value = null
        }
    }
}

internal val DefaultAgentVoiceCallFloatingPositionHolder = AgentVoiceCallFloatingPositionHolder()

/** Valid horizontal range for the floating card's physical left edge in [bounds]. */
internal fun agentVoiceCallHorizontalRange(
    bounds: AgentVoiceCallFloatingBounds,
): ClosedFloatingPointRange<Float> {
    val hostW = bounds.hostWidthPx.coerceAtLeast(0f)
    val cardW = bounds.cardWidthPx.coerceAtLeast(0f)
    val minX = bounds.leftSafeAreaPx.coerceAtLeast(0f) + bounds.horizontalInsetPx.coerceAtLeast(0f)
    val maxX = hostW - cardW - bounds.rightSafeAreaPx.coerceAtLeast(0f) - bounds.horizontalInsetPx.coerceAtLeast(0f)
    if (maxX < minX) {
        val centered = ((hostW - cardW) / 2f).coerceAtLeast(0f)
        return centered..centered
    }
    return minX..maxX
}

/** Valid vertical range for the floating card's physical top edge in [bounds]. */
internal fun agentVoiceCallVerticalRange(
    bounds: AgentVoiceCallFloatingBounds,
): ClosedFloatingPointRange<Float> {
    val hostH = bounds.hostHeightPx.coerceAtLeast(0f)
    val cardH = bounds.cardHeightPx.coerceAtLeast(0f)
    val minY = bounds.topSafeAreaPx.coerceAtLeast(0f) + bounds.topGapPx.coerceAtLeast(0f)
    val effectiveBottomInset = maxOf(bounds.bottomSafeAreaPx.coerceAtLeast(0f), bounds.imeBottomPx.coerceAtLeast(0f))
    val maxY = hostH - cardH - effectiveBottomInset - bounds.bottomGapPx.coerceAtLeast(0f)
    if (maxY < minY) {
        // When a keyboard or split-screen window compresses vertical height below the card height,
        // keep the card right below the top safe area unless even that would push it off the host.
        val pinned = minY.coerceAtMost((hostH - cardH).coerceAtLeast(0f))
        return pinned..pinned
    }
    return minY..maxY
}

/**
 * Untouched initial placement matching the static layout: bottom-center on compact viewports,
 * bottom-end (right in LTR, left in RTL) on wide viewports, resting above safe-area + IME insets.
 */
internal fun defaultVoiceCallFloatingOffset(
    bounds: AgentVoiceCallFloatingBounds,
): AgentVoiceCallFloatingOffset {
    val xRange = agentVoiceCallHorizontalRange(bounds)
    val yRange = agentVoiceCallVerticalRange(bounds)
    val xPx =
        when {
            bounds.wide && bounds.isLtr -> xRange.endInclusive
            bounds.wide -> xRange.start
            else -> (xRange.start + xRange.endInclusive) / 2f
        }
    return AgentVoiceCallFloatingOffset(xPx = xPx, yPx = yRange.endInclusive)
}

/**
 * Clamps [offset] strictly inside the visible safe-area viewport defined by [bounds].
 * Non-finite coordinates fall back to [defaultVoiceCallFloatingOffset].
 */
internal fun clampVoiceCallFloatingOffset(
    offset: AgentVoiceCallFloatingOffset,
    bounds: AgentVoiceCallFloatingBounds,
): AgentVoiceCallFloatingOffset {
    val xRange = agentVoiceCallHorizontalRange(bounds)
    val yRange = agentVoiceCallVerticalRange(bounds)
    val fallback = defaultVoiceCallFloatingOffset(bounds)
    val safeX = if (offset.xPx.isFinite()) offset.xPx else fallback.xPx
    val safeY = if (offset.yPx.isFinite()) offset.yPx else fallback.yPx
    return AgentVoiceCallFloatingOffset(
        xPx = safeX.coerceIn(xRange.start, xRange.endInclusive),
        yPx = safeY.coerceIn(yRange.start, yRange.endInclusive),
    )
}

/**
 * Soft rubber-band displacement for dragging past a safe-area edge: strictly monotonic, bounded
 * within `(-maxOverscrollPx, maxOverscrollPx)`, and zero when [excessPx] is zero.
 */
internal fun dampVoiceCallFloatingOverscrollPx(
    excessPx: Float,
    maxOverscrollPx: Float,
): Float {
    if (!excessPx.isFinite() || !maxOverscrollPx.isFinite() || maxOverscrollPx <= 0f || excessPx == 0f) {
        return 0f
    }
    val absExcess = abs(excessPx)
    val damped = maxOverscrollPx * (absExcess / (absExcess + maxOverscrollPx * 2.5f))
    return if (excessPx > 0f) damped else -damped
}

/**
 * Applies one pointer drag delta along a single axis. Axes with meaningful travel
 * (`maxPx - minPx >= maxOverscrollPx`) follow the finger 1:1 inside `[minPx, maxPx]` and gently
 * rubber-band past the edges; narrow locked axes (such as full-width portrait phone X) stay
 * strictly clamped with zero sideways wobble.
 */
internal fun stepVoiceCallFloatingDragAxis(
    positionPx: Float,
    rawOverscrollPx: Float,
    deltaPx: Float,
    minPx: Float,
    maxPx: Float,
    maxOverscrollPx: Float,
): AgentVoiceCallDragAxisStep {
    val clampedMin = minPx.coerceAtMost(maxPx)
    val clampedMax = maxPx.coerceAtLeast(minPx)
    if (!deltaPx.isFinite()) {
        return AgentVoiceCallDragAxisStep(positionPx = positionPx.coerceIn(clampedMin, clampedMax), rawOverscrollPx = 0f)
    }
    val span = (clampedMax - clampedMin).coerceAtLeast(0f)
    val allowOverscroll = maxOverscrollPx.isFinite() && maxOverscrollPx > 0f && span >= maxOverscrollPx
    val clampedPos = if (positionPx.isFinite()) positionPx.coerceIn(clampedMin, clampedMax) else clampedMin
    val safeOverscroll = if (allowOverscroll && rawOverscrollPx.isFinite()) rawOverscrollPx else 0f
    val nextVirtual = clampedPos + safeOverscroll + deltaPx
    return when {
        nextVirtual < clampedMin -> {
            val excess =
                if (allowOverscroll) {
                    (nextVirtual - clampedMin).coerceAtLeast(-maxOverscrollPx * 3f)
                } else {
                    0f
                }
            AgentVoiceCallDragAxisStep(positionPx = clampedMin, rawOverscrollPx = excess)
        }
        nextVirtual > clampedMax -> {
            val excess =
                if (allowOverscroll) {
                    (nextVirtual - clampedMax).coerceAtMost(maxOverscrollPx * 3f)
                } else {
                    0f
                }
            AgentVoiceCallDragAxisStep(positionPx = clampedMax, rawOverscrollPx = excess)
        }
        else -> {
            AgentVoiceCallDragAxisStep(positionPx = nextVirtual, rawOverscrollPx = 0f)
        }
    }
}

private class AgentVoiceCallMeasuredSizeBox(
    var value: IntSize = IntSize.Zero,
)

private class AgentVoiceCallMutableBooleanBox(
    var value: Boolean = false,
)

private class AgentVoiceCallPillMeasuredSizeBox(
    var widthPx: Float,
    var heightPx: Float,
)

private data class AgentVoiceCallPillHostMetrics(
    val viewportWidthPx: Float,
    val viewportHeightPx: Float,
    val leftSafeAreaPx: Float,
    val rightSafeAreaPx: Float,
    val topSafeAreaPx: Float,
    val bottomSafeAreaPx: Float,
    val topGapPx: Float,
    val bottomGapPx: Float,
    val density: Density,
) {
    fun toBounds(
        pillWidthPx: Float,
        pillHeightPx: Float,
        imeBottomPx: Float,
    ): AgentVoiceCallPillBounds =
        AgentVoiceCallPillBounds(
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            pillWidthPx = pillWidthPx,
            pillHeightPx = pillHeightPx,
            leftSafeAreaPx = leftSafeAreaPx,
            rightSafeAreaPx = rightSafeAreaPx,
            topSafeAreaPx = topSafeAreaPx,
            bottomSafeAreaPx = bottomSafeAreaPx,
            imeBottomPx = imeBottomPx,
            topGapPx = topGapPx,
            bottomGapPx = bottomGapPx,
        )
}

private data class AgentVoiceCallPillLiveYBounds(
    val minY: Float,
    val maxY: Float,
    val bounds: AgentVoiceCallPillBounds,
)

private data class AgentVoiceCallHostMetrics(
    val hostWidthPx: Float,
    val hostHeightPx: Float,
    val leftSafeAreaPx: Float,
    val rightSafeAreaPx: Float,
    val topSafeAreaPx: Float,
    val bottomSafeAreaPx: Float,
    val horizontalInsetPx: Float,
    val topGapPx: Float,
    val bottomGapPx: Float,
    val maxOverscrollPx: Float,
    val wide: Boolean,
    val isLtr: Boolean,
    val density: Density,
) {
    fun toBounds(
        cardWidthPx: Float,
        cardHeightPx: Float,
        imeBottomPx: Float,
    ): AgentVoiceCallFloatingBounds =
        AgentVoiceCallFloatingBounds(
            hostWidthPx = hostWidthPx,
            hostHeightPx = hostHeightPx,
            cardWidthPx = cardWidthPx,
            cardHeightPx = cardHeightPx,
            leftSafeAreaPx = leftSafeAreaPx,
            rightSafeAreaPx = rightSafeAreaPx,
            topSafeAreaPx = topSafeAreaPx,
            bottomSafeAreaPx = bottomSafeAreaPx,
            imeBottomPx = imeBottomPx,
            horizontalInsetPx = horizontalInsetPx,
            topGapPx = topGapPx,
            bottomGapPx = bottomGapPx,
            wide = wide,
            isLtr = isLtr,
        )
}

/**
 * Observes [store] and floats a draggable [AgentVoiceCallCard] (collapsible into a bilateral
 * magnetic edge-docked [AgentVoiceCallEdgePill] while active) inside visible safe-area bounds
 * while a call is active, ended, or failed. Emits nothing while idle.
 */
@Composable
internal fun AgentVoiceCallOverlayHost(
    store: SharedAgentVoiceCallStore?,
    bottomClearance: Dp = raftBottomSafeAreaPadding(),
    modifier: Modifier = Modifier,
    topSafeArea: Dp? = null,
    horizontalSafeArea: RaftHorizontalSafeArea? = null,
    positionHolder: AgentVoiceCallFloatingPositionHolder = DefaultAgentVoiceCallFloatingPositionHolder,
    floatingStateHolder: AgentVoiceCallFloatingStateHolder = DefaultAgentVoiceCallFloatingStateHolder,
) {
    if (store == null) return
    val call by store.call.collectAsState()
    val currentCall = call
    LaunchedEffect(currentCall == null, positionHolder, floatingStateHolder) {
        if (currentCall == null) {
            positionHolder.clear()
            floatingStateHolder.clearSession()
        }
    }
    if (currentCall == null) return
    val runningClock = currentCall.phase == AgentVoiceCallPhase.Live || currentCall.phase == AgentVoiceCallPhase.Reconnecting
    var nowEpochMs by remember(currentCall.callId, currentCall.liveSinceEpochMs) {
        mutableStateOf(raftNowEpochMillis())
    }
    LaunchedEffect(runningClock, currentCall.callId, currentCall.liveSinceEpochMs) {
        if (!runningClock) return@LaunchedEffect
        nowEpochMs = raftNowEpochMillis()
        while (true) {
            delay(1_000L)
            nowEpochMs = raftNowEpochMillis()
        }
    }
    AgentVoiceCallDraggableOverlay(
        call = currentCall,
        nowEpochMs = nowEpochMs,
        onToggleMute = store::toggleMute,
        onToggleSpeaker = store::toggleSpeaker,
        onHangUp = store::hangUp,
        onClose = store::close,
        bottomClearance = bottomClearance,
        modifier = modifier,
        topSafeArea = topSafeArea,
        horizontalSafeArea = horizontalSafeArea,
        positionHolder = positionHolder,
        floatingStateHolder = floatingStateHolder,
    )
}

/**
 * Draggable overlay surface hosting [AgentVoiceCallCard] and its collapsed bilateral edge-docked
 * [AgentVoiceCallEdgePill] with safe-area + IME clamping, full touch pass-through outside bounds,
 * and session-scoped position/presentation persistence.
 */
@Composable
internal fun AgentVoiceCallDraggableOverlay(
    call: AgentVoiceCallState,
    nowEpochMs: Long,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangUp: () -> Unit,
    onClose: () -> Unit,
    bottomClearance: Dp = raftBottomSafeAreaPadding(),
    modifier: Modifier = Modifier,
    topSafeArea: Dp? = null,
    horizontalSafeArea: RaftHorizontalSafeArea? = null,
    positionHolder: AgentVoiceCallFloatingPositionHolder = DefaultAgentVoiceCallFloatingPositionHolder,
    floatingStateHolder: AgentVoiceCallFloatingStateHolder = DefaultAgentVoiceCallFloatingStateHolder,
) {
    val resolvedTopSafeArea = (topSafeArea ?: raftWindowTopSafeAreaPadding()).coerceAtLeast(0.dp)
    val resolvedBottomClearance = bottomClearance.coerceAtLeast(0.dp)
    val resolvedHorizontalSafeArea = horizontalSafeArea ?: raftHorizontalSafeArea()
    val rawFloatingState by floatingStateHolder.state.collectAsState()
    val effectiveFloatingState = reconcileAgentVoiceCallFloatingState(rawFloatingState, call)
    val isWide = RaftTheme.scale == RaftScale.Wide

    LaunchedEffect(
        call.serverId,
        call.agent.id,
        call.callId,
        call.phase,
        call.micLost,
        call.problem,
        call.focusNonce,
        floatingStateHolder,
    ) {
        floatingStateHolder.syncWithCall(call)
    }

    if (effectiveFloatingState.mode == AgentVoiceCallPresentationMode.EdgePill) {
        if (isWide) {
            AgentVoiceCallWideCollapsedOverlay(
                call = call,
                nowEpochMs = nowEpochMs,
                onExpand = floatingStateHolder::expandToCard,
                onToggleMute = onToggleMute,
                onHangUp = onHangUp,
                bottomClearance = resolvedBottomClearance,
                topSafeArea = resolvedTopSafeArea,
                horizontalSafeArea = resolvedHorizontalSafeArea,
                modifier = modifier,
            )
        } else {
            AgentVoiceCallEdgePillOverlay(
                call = call,
                nowEpochMs = nowEpochMs,
                pillEdge = effectiveFloatingState.pillEdge,
                pillYFraction = effectiveFloatingState.pillYFraction,
                onPillDockPositionChange = floatingStateHolder::setPillDockPosition,
                onExpand = floatingStateHolder::expandToCard,
                bottomClearance = resolvedBottomClearance,
                topSafeArea = resolvedTopSafeArea,
                horizontalSafeArea = resolvedHorizontalSafeArea,
                modifier = modifier,
            )
        }
    } else {
        AgentVoiceCallDraggableCardOverlay(
            call = call,
            nowEpochMs = nowEpochMs,
            onToggleMute = onToggleMute,
            onToggleSpeaker = onToggleSpeaker,
            onHangUp = onHangUp,
            onClose = onClose,
            onCollapseToPill =
                if (canCollapseAgentVoiceCallToPill(call)) {
                    { floatingStateHolder.collapseToPill(call) }
                } else {
                    null
                },
            bottomClearance = resolvedBottomClearance,
            topSafeArea = resolvedTopSafeArea,
            horizontalSafeArea = resolvedHorizontalSafeArea,
            positionHolder = positionHolder,
            modifier = modifier,
        )
    }
}

@Composable
private fun AgentVoiceCallDraggableCardOverlay(
    call: AgentVoiceCallState,
    nowEpochMs: Long,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangUp: () -> Unit,
    onClose: () -> Unit,
    onCollapseToPill: (() -> Unit)?,
    bottomClearance: Dp,
    topSafeArea: Dp,
    horizontalSafeArea: RaftHorizontalSafeArea,
    positionHolder: AgentVoiceCallFloatingPositionHolder,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val isWide = RaftTheme.scale == RaftScale.Wide
    val isLtr = layoutDirection == LayoutDirection.Ltr
    val resolvedTopSafeArea = topSafeArea.coerceAtLeast(0.dp)
    val resolvedBottomClearance = bottomClearance.coerceAtLeast(0.dp)
    val resolvedHorizontalSafeArea = horizontalSafeArea
    val imeInsets = WindowInsets.ime
    val hostImeInsets = LocalRaftHostImeInsets.current
    val scope = rememberCoroutineScope()
    val sessionKey = agentVoiceCallSessionKey(call)

    val savedPosition by positionHolder.position.collectAsState()
    var localPositionPx by remember(sessionKey) {
        mutableStateOf(positionHolder.currentOffsetPx(sessionKey, density))
    }
    var isDragging by remember(sessionKey) { mutableStateOf(false) }
    val overscrollOffset = remember(sessionKey) { Animatable(Offset.Zero, Offset.VectorConverter) }
    val measuredCardSize = remember { AgentVoiceCallMeasuredSizeBox() }

    LaunchedEffect(savedPosition, sessionKey, density.density) {
        if (!isDragging) {
            val saved = savedPosition?.takeIf { it.sessionKey == sessionKey }
            localPositionPx =
                saved?.let {
                    if (it.xDp.isFinite() && it.yDp.isFinite() && density.density > 0f) {
                        AgentVoiceCallFloatingOffset(
                            xPx = it.xDp * density.density,
                            yPx = it.yDp * density.density,
                        )
                    } else {
                        null
                    }
                }
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().zIndex(AgentVoiceCallOverlayZIndex),
    ) {
        val maxAvailableCardWidth =
            (maxWidth - resolvedHorizontalSafeArea.left - resolvedHorizontalSafeArea.right - AgentVoiceCallCardHorizontalInset * 2)
                .coerceAtLeast(0.dp)
                .coerceAtMost(AgentVoiceCallCardMaxWidth)
        val hostMetrics =
            AgentVoiceCallHostMetrics(
                hostWidthPx = with(density) { maxWidth.toPx() },
                hostHeightPx = with(density) { maxHeight.toPx() },
                leftSafeAreaPx = with(density) { resolvedHorizontalSafeArea.left.coerceAtLeast(0.dp).toPx() },
                rightSafeAreaPx = with(density) { resolvedHorizontalSafeArea.right.coerceAtLeast(0.dp).toPx() },
                topSafeAreaPx = with(density) { resolvedTopSafeArea.toPx() },
                bottomSafeAreaPx = with(density) { resolvedBottomClearance.toPx() },
                horizontalInsetPx = with(density) { AgentVoiceCallCardHorizontalInset.toPx() },
                topGapPx = with(density) { AgentVoiceCallCardTopGap.toPx() },
                bottomGapPx = with(density) { AgentVoiceCallCardBottomGap.toPx() },
                maxOverscrollPx = with(density) { AgentVoiceCallDragMaxOverscroll.toPx() },
                wide = isWide,
                isLtr = isLtr,
                density = density,
            )
        val latestMetrics by rememberUpdatedState(hostMetrics)
        val latestPositionHolder by rememberUpdatedState(positionHolder)

        AgentVoiceCallCard(
            call = call,
            nowEpochMs = nowEpochMs,
            onToggleMute = onToggleMute,
            onToggleSpeaker = onToggleSpeaker,
            onHangUp = onHangUp,
            onClose = onClose,
            draggable = true,
            isDragging = isDragging,
            onCollapseToPill = onCollapseToPill,
            maxCaptionsHeight = resolveAgentVoiceCallCaptionsMaxHeight(maxHeight),
            modifier =
                Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        measuredCardSize.value = IntSize(placeable.width, placeable.height)
                        layout(placeable.width, placeable.height) {
                            // Read live IME, drag, and spring state inside placement so drag and
                            // keyboard frames skip composition and measurement.
                            val liveImeBottomPx = raftImeBottomPx(imeInsets, hostImeInsets, hostMetrics.density).toFloat()
                            val liveBounds =
                                hostMetrics.toBounds(
                                    cardWidthPx = placeable.width.toFloat(),
                                    cardHeightPx = placeable.height.toFloat(),
                                    imeBottomPx = liveImeBottomPx,
                                )
                            val desired = localPositionPx ?: defaultVoiceCallFloatingOffset(liveBounds)
                            val clamped = clampVoiceCallFloatingOffset(desired, liveBounds)
                            val visualOverscroll = overscrollOffset.value
                            placeable.place(
                                x = (clamped.xPx + visualOverscroll.x).roundToInt(),
                                y = (clamped.yPx + visualOverscroll.y).roundToInt(),
                            )
                        }
                    }
                    .widthIn(max = maxAvailableCardWidth)
                    .fillMaxWidth()
                    .raftKeepsBackSwipe()
                    .pointerInput(sessionKey) {
                        var rawOverscrollX = 0f
                        var rawOverscrollY = 0f

                        fun resolveLiveBounds(): AgentVoiceCallFloatingBounds {
                            val metrics = latestMetrics
                            val measured = measuredCardSize.value
                            val liveImeBottomPx = raftImeBottomPx(imeInsets, hostImeInsets, metrics.density).toFloat()
                            return metrics.toBounds(
                                cardWidthPx = measured.width.toFloat(),
                                cardHeightPx = measured.height.toFloat(),
                                imeBottomPx = liveImeBottomPx,
                            )
                        }

                        fun finishDrag() {
                            val bounds = resolveLiveBounds()
                            val finalPos = localPositionPx?.let { clampVoiceCallFloatingOffset(it, bounds) }
                            if (finalPos != null) {
                                localPositionPx = finalPos
                                val d = latestMetrics.density.density
                                if (d > 0f) {
                                    latestPositionHolder.save(
                                        sessionKey = sessionKey,
                                        xDp = finalPos.xPx / d,
                                        yDp = finalPos.yPx / d,
                                    )
                                }
                            }
                            val hadOverscroll =
                                rawOverscrollX != 0f || rawOverscrollY != 0f || overscrollOffset.value != Offset.Zero
                            isDragging = false
                            rawOverscrollX = 0f
                            rawOverscrollY = 0f
                            if (hadOverscroll) {
                                scope.launch {
                                    overscrollOffset.animateTo(
                                        targetValue = Offset.Zero,
                                        animationSpec =
                                            spring(
                                                dampingRatio = AgentVoiceCallOverscrollSpringDamping,
                                                stiffness = Spring.StiffnessMedium,
                                            ),
                                    )
                                }
                            }
                        }

                        detectDragGestures(
                            onDragStart = {
                                val bounds = resolveLiveBounds()
                                val currentOverscroll = overscrollOffset.value
                                val currentBase =
                                    clampVoiceCallFloatingOffset(
                                        localPositionPx ?: defaultVoiceCallFloatingOffset(bounds),
                                        bounds,
                                    )
                                localPositionPx =
                                    clampVoiceCallFloatingOffset(
                                        AgentVoiceCallFloatingOffset(
                                            xPx = currentBase.xPx + currentOverscroll.x,
                                            yPx = currentBase.yPx + currentOverscroll.y,
                                        ),
                                        bounds,
                                    )
                                rawOverscrollX = 0f
                                rawOverscrollY = 0f
                                isDragging = true
                                if (currentOverscroll != Offset.Zero) {
                                    scope.launch { overscrollOffset.snapTo(Offset.Zero) }
                                }
                            },
                            onDragEnd = { finishDrag() },
                            onDragCancel = { finishDrag() },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val bounds = resolveLiveBounds()
                                val current =
                                    localPositionPx
                                        ?: clampVoiceCallFloatingOffset(defaultVoiceCallFloatingOffset(bounds), bounds)
                                val xRange = agentVoiceCallHorizontalRange(bounds)
                                val yRange = agentVoiceCallVerticalRange(bounds)
                                val maxOverscroll = latestMetrics.maxOverscrollPx
                                val nextX =
                                    stepVoiceCallFloatingDragAxis(
                                        positionPx = current.xPx,
                                        rawOverscrollPx = rawOverscrollX,
                                        deltaPx = dragAmount.x,
                                        minPx = xRange.start,
                                        maxPx = xRange.endInclusive,
                                        maxOverscrollPx = maxOverscroll,
                                    )
                                val nextY =
                                    stepVoiceCallFloatingDragAxis(
                                        positionPx = current.yPx,
                                        rawOverscrollPx = rawOverscrollY,
                                        deltaPx = dragAmount.y,
                                        minPx = yRange.start,
                                        maxPx = yRange.endInclusive,
                                        maxOverscrollPx = maxOverscroll,
                                    )
                                localPositionPx = AgentVoiceCallFloatingOffset(xPx = nextX.positionPx, yPx = nextY.positionPx)
                                rawOverscrollX = nextX.rawOverscrollPx
                                rawOverscrollY = nextY.rawOverscrollPx
                                val damped =
                                    Offset(
                                        x = dampVoiceCallFloatingOverscrollPx(rawOverscrollX, maxOverscroll),
                                        y = dampVoiceCallFloatingOverscrollPx(rawOverscrollY, maxOverscroll),
                                    )
                                if (damped != overscrollOffset.value) {
                                    scope.launch { overscrollOffset.snapTo(damped) }
                                }
                            },
                        )
                    },
        )
    }
}

/**
 * Draggable magnetic edge-docked pill overlay for a collapsed active Agent Voice call.
 *
 * Reads live IME, drag, and spring-snap state strictly inside `.layout` placement so drag, snap,
 * and keyboard frames skip composition and measurement. Leaves all viewport area outside the pill
 * unobstructed for touch pass-through.
 */
@Composable
internal fun AgentVoiceCallEdgePillOverlay(
    call: AgentVoiceCallState,
    nowEpochMs: Long,
    pillEdge: RaftFloatingPillEdge,
    pillYFraction: Float,
    onPillDockPositionChange: (RaftFloatingPillEdge, Float) -> Unit,
    onExpand: () -> Unit,
    bottomClearance: Dp = raftBottomSafeAreaPadding(),
    topSafeArea: Dp = raftWindowTopSafeAreaPadding(),
    horizontalSafeArea: RaftHorizontalSafeArea = RaftHorizontalSafeArea.Zero,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val hostImeInsets = LocalRaftHostImeInsets.current
    val reducedMotion = rememberRaftReducedMotion()
    val coroutineScope = rememberCoroutineScope()
    val leftSafeAreaPx = with(density) { horizontalSafeArea.left.coerceAtLeast(0.dp).toPx() }
    val rightSafeAreaPx = with(density) { horizontalSafeArea.right.coerceAtLeast(0.dp).toPx() }
    val topSafeAreaPx = with(density) { topSafeArea.coerceAtLeast(0.dp).toPx() }
    val bottomSafeAreaPx = with(density) { bottomClearance.coerceAtLeast(0.dp).toPx() }
    val topGapPx = with(density) { AgentVoiceCallCardTopGap.toPx() }
    val bottomGapPx = with(density) { AgentVoiceCallCardBottomGap.toPx() }
    val defaultPillWidthPx = with(density) { 88.dp.toPx() }
    val defaultPillHeightPx = with(density) { 48.dp.toPx() }

    val measuredPillSize = remember { AgentVoiceCallPillMeasuredSizeBox(defaultPillWidthPx, defaultPillHeightPx) }
    var localPillEdge by remember { mutableStateOf(pillEdge) }
    var localPillYFraction by remember { mutableFloatStateOf(normalizeAgentVoiceCallPillYFraction(pillYFraction)) }
    var dragging by remember { mutableStateOf(false) }
    var snapAnimating by remember { mutableStateOf(false) }
    var dragXPx by remember { mutableFloatStateOf(0f) }
    var dragYPx by remember { mutableFloatStateOf(0f) }
    val snapOffsetFromDockedX = remember { Animatable(0f) }

    LaunchedEffect(pillEdge) {
        if (!dragging && localPillEdge != pillEdge) {
            localPillEdge = pillEdge
            snapAnimating = false
            if (snapOffsetFromDockedX.isRunning || snapOffsetFromDockedX.value != 0f) {
                snapOffsetFromDockedX.snapTo(0f)
            }
        }
    }

    LaunchedEffect(pillYFraction) {
        if (!dragging) {
            localPillYFraction = normalizeAgentVoiceCallPillYFraction(pillYFraction)
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().zIndex(AgentVoiceCallOverlayZIndex),
    ) {
        val viewportWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val viewportHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val hostMetrics =
            AgentVoiceCallPillHostMetrics(
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                leftSafeAreaPx = leftSafeAreaPx,
                rightSafeAreaPx = rightSafeAreaPx,
                topSafeAreaPx = topSafeAreaPx,
                bottomSafeAreaPx = bottomSafeAreaPx,
                topGapPx = topGapPx,
                bottomGapPx = bottomGapPx,
                density = density,
            )
        val latestMetrics by rememberUpdatedState(hostMetrics)
        val latestReducedMotion by rememberUpdatedState(reducedMotion)
        val latestOnPillDockPositionChange by rememberUpdatedState(onPillDockPositionChange)

        AgentVoiceCallEdgePill(
            call = call,
            nowEpochMs = nowEpochMs,
            onExpand = onExpand,
            edge = localPillEdge,
            isDetached = dragging || snapAnimating,
            modifier =
                Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        if (placeable.width > 0) {
                            measuredPillSize.widthPx = placeable.width.toFloat()
                        }
                        if (placeable.height > 0) {
                            measuredPillSize.heightPx = placeable.height.toFloat()
                        }
                        layout(placeable.width, placeable.height) {
                            // Read live IME, drag, and spring state strictly in placement so drag,
                            // snap, and keyboard frames skip composition and measurement.
                            val liveImeBottomPx = raftImeBottomPx(imeInsets, hostImeInsets, hostMetrics.density).toFloat()
                            val liveBounds =
                                hostMetrics.toBounds(
                                    pillWidthPx = placeable.width.toFloat(),
                                    pillHeightPx = placeable.height.toFloat(),
                                    imeBottomPx = liveImeBottomPx,
                                )
                            val minY = agentVoiceCallPillTopBoundPx(liveBounds)
                            val maxY =
                                (liveBounds.viewportHeightPx - agentVoiceCallPillBottomBoundPx(liveBounds) - liveBounds.pillHeightPx)
                                    .coerceAtLeast(minY)
                            val yPx =
                                if (dragging) {
                                    dragYPx.coerceIn(minY, maxY)
                                } else {
                                    resolveAgentVoiceCallPillOffsetYPx(liveBounds, localPillYFraction)
                                }
                            val activeEdge = localPillEdge
                            val dockedX = resolveAgentVoiceCallPillDockedOffsetXPx(activeEdge, liveBounds)
                            val xPx =
                                if (dragging) {
                                    clampAgentVoiceCallPillOffsetXPx(
                                        offsetXPx = dragXPx,
                                        bounds = liveBounds,
                                        fallbackEdge = activeEdge,
                                    )
                                } else {
                                    clampAgentVoiceCallPillOffsetXPx(
                                        offsetXPx = dockedX + snapOffsetFromDockedX.value,
                                        bounds = liveBounds,
                                        fallbackEdge = activeEdge,
                                    )
                                }
                            placeable.place(
                                x = xPx.roundToInt(),
                                y = yPx.roundToInt(),
                            )
                        }
                    }
                    .raftKeepsEdgeTouches()
                    .pointerInput(Unit) {
                        var snapGeneration = 0

                        fun resolveLiveYBounds(): AgentVoiceCallPillLiveYBounds {
                            val metrics = latestMetrics
                            val liveImeBottomPx = raftImeBottomPx(imeInsets, hostImeInsets, metrics.density).toFloat()
                            val liveBounds =
                                metrics.toBounds(
                                    pillWidthPx = measuredPillSize.widthPx,
                                    pillHeightPx = measuredPillSize.heightPx,
                                    imeBottomPx = liveImeBottomPx,
                                )
                            val minY = agentVoiceCallPillTopBoundPx(liveBounds)
                            val maxY =
                                (liveBounds.viewportHeightPx - agentVoiceCallPillBottomBoundPx(liveBounds) - liveBounds.pillHeightPx)
                                    .coerceAtLeast(minY)
                            return AgentVoiceCallPillLiveYBounds(
                                minY = minY,
                                maxY = maxY,
                                bounds = liveBounds,
                            )
                        }

                        fun finishDrag(
                            commitTargetEdge: Boolean,
                            animateSnap: Boolean,
                        ) {
                            val live = resolveLiveYBounds()
                            val currentEdge = localPillEdge
                            val finalY = dragYPx.coerceIn(live.minY, live.maxY)
                            val finalX =
                                clampAgentVoiceCallPillOffsetXPx(
                                    offsetXPx = dragXPx,
                                    bounds = live.bounds,
                                    fallbackEdge = currentEdge,
                                )
                            val fraction =
                                clampAgentVoiceCallPillYFraction(
                                    offsetYPx = finalY,
                                    bounds = live.bounds,
                                    fallbackYFraction = localPillYFraction,
                                )
                            val targetEdge =
                                if (commitTargetEdge) {
                                    resolveAgentVoiceCallPillSnapEdge(
                                        offsetXPx = finalX,
                                        bounds = live.bounds,
                                        currentEdge = currentEdge,
                                    )
                                } else {
                                    currentEdge
                                }
                            val targetDockedX = resolveAgentVoiceCallPillDockedOffsetXPx(targetEdge, live.bounds)
                            val deltaFromTarget = finalX - targetDockedX

                            localPillEdge = targetEdge
                            localPillYFraction = fraction
                            latestOnPillDockPositionChange(targetEdge, fraction)
                            dragging = false

                            val myGeneration = ++snapGeneration
                            if (!animateSnap || latestReducedMotion || abs(deltaFromTarget) < 0.5f) {
                                snapAnimating = false
                                if (snapOffsetFromDockedX.isRunning || snapOffsetFromDockedX.value != 0f) {
                                    coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        snapOffsetFromDockedX.snapTo(0f)
                                    }
                                }
                            } else {
                                snapAnimating = true
                                coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    try {
                                        snapOffsetFromDockedX.snapTo(deltaFromTarget)
                                        snapOffsetFromDockedX.animateTo(
                                            targetValue = 0f,
                                            animationSpec =
                                                spring(
                                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                                    stiffness = Spring.StiffnessMedium,
                                                ),
                                        )
                                    } finally {
                                        if (snapGeneration == myGeneration) {
                                            snapAnimating = false
                                        }
                                    }
                                }
                            }
                        }

                        detectDragGestures(
                            onDragStart = {
                                val live = resolveLiveYBounds()
                                val currentEdge = localPillEdge
                                val currentDockedY = resolveAgentVoiceCallPillOffsetYPx(live.bounds, localPillYFraction)
                                val currentDockedX = resolveAgentVoiceCallPillDockedOffsetXPx(currentEdge, live.bounds)
                                val currentVisualX =
                                    clampAgentVoiceCallPillOffsetXPx(
                                        offsetXPx = currentDockedX + snapOffsetFromDockedX.value,
                                        bounds = live.bounds,
                                        fallbackEdge = currentEdge,
                                    )
                                dragXPx = currentVisualX
                                dragYPx = currentDockedY.coerceIn(live.minY, live.maxY)
                                snapGeneration += 1
                                snapAnimating = false
                                dragging = true
                                if (snapOffsetFromDockedX.isRunning || snapOffsetFromDockedX.value != 0f) {
                                    coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        snapOffsetFromDockedX.snapTo(0f)
                                    }
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val live = resolveLiveYBounds()
                                val xRange = agentVoiceCallPillHorizontalRange(live.bounds)
                                dragXPx = (dragXPx + dragAmount.x).coerceIn(xRange.minX, xRange.maxX)
                                dragYPx = (dragYPx + dragAmount.y).coerceIn(live.minY, live.maxY)
                            },
                            onDragEnd = { finishDrag(commitTargetEdge = true, animateSnap = true) },
                            onDragCancel = { finishDrag(commitTargetEdge = false, animateSnap = false) },
                        )
                    },
        )
    }
}

/**
 * Bottom-end rounded-container collapsed floating voice-call card overlay for wide/tablet
 * viewports (`#proj-raft-ui:#369`, `raft-design#1677`, `slock#19189`).
 *
 * Uses [defaultVoiceCallFloatingOffset] strictly inside `.layout` placement so live IME and
 * safe-area updates skip composition and measurement, while preserving full touch pass-through
 * outside the compact card and existing Toast / jump-to-bottom avoidance.
 */
@Composable
internal fun AgentVoiceCallWideCollapsedOverlay(
    call: AgentVoiceCallState,
    nowEpochMs: Long,
    onExpand: () -> Unit,
    onToggleMute: () -> Unit,
    onHangUp: () -> Unit,
    bottomClearance: Dp = raftBottomSafeAreaPadding(),
    topSafeArea: Dp = raftWindowTopSafeAreaPadding(),
    horizontalSafeArea: RaftHorizontalSafeArea = RaftHorizontalSafeArea.Zero,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val isLtr = layoutDirection == LayoutDirection.Ltr
    val resolvedTopSafeArea = topSafeArea.coerceAtLeast(0.dp)
    val resolvedBottomClearance = bottomClearance.coerceAtLeast(0.dp)
    val imeInsets = WindowInsets.ime
    val hostImeInsets = LocalRaftHostImeInsets.current

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().zIndex(AgentVoiceCallOverlayZIndex),
    ) {
        val hostMetrics =
            AgentVoiceCallHostMetrics(
                hostWidthPx = with(density) { maxWidth.toPx() },
                hostHeightPx = with(density) { maxHeight.toPx() },
                leftSafeAreaPx = with(density) { horizontalSafeArea.left.coerceAtLeast(0.dp).toPx() },
                rightSafeAreaPx = with(density) { horizontalSafeArea.right.coerceAtLeast(0.dp).toPx() },
                topSafeAreaPx = with(density) { resolvedTopSafeArea.toPx() },
                bottomSafeAreaPx = with(density) { resolvedBottomClearance.toPx() },
                horizontalInsetPx = with(density) { AgentVoiceCallCardHorizontalInset.toPx() },
                topGapPx = with(density) { AgentVoiceCallCardTopGap.toPx() },
                bottomGapPx = with(density) { AgentVoiceCallCardBottomGap.toPx() },
                maxOverscrollPx = 0f,
                wide = true,
                isLtr = isLtr,
                density = density,
            )

        AgentVoiceCallWideCollapsedCard(
            call = call,
            nowEpochMs = nowEpochMs,
            onExpand = onExpand,
            onToggleMute = onToggleMute,
            onHangUp = onHangUp,
            modifier =
                Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            val liveImeBottomPx = raftImeBottomPx(imeInsets, hostImeInsets, hostMetrics.density).toFloat()
                            val liveBounds =
                                hostMetrics.toBounds(
                                    cardWidthPx = placeable.width.toFloat(),
                                    cardHeightPx = placeable.height.toFloat(),
                                    imeBottomPx = liveImeBottomPx,
                                )
                            val offset = defaultVoiceCallFloatingOffset(liveBounds)
                            placeable.place(
                                x = offset.xPx.roundToInt(),
                                y = offset.yPx.roundToInt(),
                            )
                        }
                    }
                    .raftKeepsBackSwipe(),
        )
    }
}

/**
 * Pure presentation for the tablet/wide collapsed floating voice-call card (`raft-design#1677`,
 * `slock#19189` `AgentVoiceCallPill`):
 * - Uses [AgentVoiceCallCollapsedCornerRadius] (`RaftRadius.Container`, NOT full pill).
 * - Shows avatar + speaking ring + live status dot + elapsed duration (tap to expand),
 *   compact Mute toggle, and Warning Hang up button.
 */
@Composable
internal fun AgentVoiceCallWideCollapsedCard(
    call: AgentVoiceCallState,
    nowEpochMs: Long,
    onExpand: () -> Unit,
    onToggleMute: () -> Unit,
    onHangUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val dark = RaftTheme.isDark
    val agentName = call.agent.name
    val phase = call.phase
    val inCall = phase == AgentVoiceCallPhase.Live || phase == AgentVoiceCallPhase.Reconnecting
    val micBlocked = call.micLost
    val collapsedClock =
        when (phase) {
            AgentVoiceCallPhase.Live -> {
                val liveSince = call.liveSinceEpochMs ?: nowEpochMs
                formatAgentVoiceCallClock((nowEpochMs - liveSince).coerceAtLeast(0L))
            }
            AgentVoiceCallPhase.Reconnecting -> stringResource(Res.string.agent_voice_call_reconnecting)
            else -> stringResource(Res.string.agent_voice_call_connecting)
        }
    val windowLabel = stringResource(Res.string.agent_voice_call_window, agentName)
    val expandLabel = stringResource(Res.string.agent_voice_call_pill_expand_a11y, agentName, collapsedClock)
    val muteLabel = stringResource(Res.string.agent_voice_call_mute)
    val micUnavailableLabel = stringResource(Res.string.agent_voice_call_mic_unavailable)
    val hangUpLabel = stringResource(Res.string.agent_voice_call_hang_up)
    val statusDotColor = agentVoiceCallStatusDotColor(phase, colors.foregroundHint)
    val cardShape = RoundedCornerShape(AgentVoiceCallCollapsedCornerRadius)
    val expandShape = RoundedCornerShape(RaftRadius.Chip)

    CompositionLocalProvider(
        LocalRaftContentColor provides colors.foreground,
        LocalRaftSurfaceColor provides colors.layerPopover,
    ) {
        Row(
            modifier =
                modifier
                    .testTag(AgentVoiceCallWideCollapsedCardTestTag)
                    .semantics { contentDescription = windowLabel }
                    .shadow(
                        elevation = if (dark) AgentVoiceCallCardRestElevationDark else AgentVoiceCallCardRestElevationLight,
                        shape = cardShape,
                    )
                    .clip(cardShape)
                    .background(colors.layerPopover, cardShape)
                    .border(RaftStroke.Hairline, colors.lineSeam, cardShape)
                    .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .testTag(AgentVoiceCallCollapsedExpandTestTag)
                        .semantics { contentDescription = expandLabel }
                        .clip(expandShape)
                        .raftClickable(onClick = onExpand, shape = expandShape, tier = RaftHoverTier.Subtle)
                        .padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AgentVoiceCallCollapsedAvatar(
                    call = call,
                    statusDotColor = statusDotColor,
                    cutoutColor = colors.layerPopover,
                )
                RaftText(
                    text = collapsedClock,
                    modifier = Modifier.testTag(AgentVoiceCallPillClockTestTag),
                    style =
                        typography.footnote.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = AgentVoiceCallTabularFiguresFeature,
                        ),
                    color = colors.foreground,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            RaftIconToggleButton(
                checked = call.muted,
                onCheckedChange = { onToggleMute() },
                tooltip = if (micBlocked) micUnavailableLabel else muteLabel,
                size = RaftIconButtonSize.Sm,
                enabled = inCall && !micBlocked,
                modifier = Modifier.testTag("agent-voice-call-mute"),
            ) {
                RaftContentLucideIcon(
                    name = if (call.muted || micBlocked) RaftLucideIconName.MicOff else RaftLucideIconName.Mic,
                    size = 16.dp,
                )
            }
            RaftIconButton(
                onClick = onHangUp,
                tooltip = hangUpLabel,
                variant = RaftButtonVariant.Warning,
                size = RaftIconButtonSize.Sm,
                modifier = Modifier.testTag("agent-voice-call-hang-up"),
            ) {
                RaftContentLucideIcon(
                    name = RaftLucideIconName.PhoneOff,
                    size = 16.dp,
                )
            }
        }
    }
}

private fun agentVoiceCallStatusDotColor(
    phase: AgentVoiceCallPhase,
    inactiveColor: Color,
): Color =
    when (phase) {
        AgentVoiceCallPhase.Live -> RaftUiPalette.presenceOnline
        AgentVoiceCallPhase.Reconnecting -> RaftUiPalette.warning
        AgentVoiceCallPhase.Starting,
        AgentVoiceCallPhase.Connecting -> RaftUiPalette.presenceBusy
        AgentVoiceCallPhase.Ended,
        AgentVoiceCallPhase.Failed -> inactiveColor
    }

@Composable
private fun AgentVoiceCallCollapsedAvatar(
    call: AgentVoiceCallState,
    statusDotColor: Color,
    cutoutColor: Color,
) {
    val ringShape = RoundedCornerShape(RaftRadius.Control)
    val ringModifier =
        if (call.agentSpeaking) {
            Modifier
                .testTag(AgentVoiceCallPillSpeakingRingTestTag)
                .border(AgentVoiceCallSpeakingRingStroke, RaftUiPalette.presenceOnline, ringShape)
                .padding(AgentVoiceCallSpeakingRingPadding)
        } else {
            Modifier.padding(AgentVoiceCallSpeakingRingPadding)
        }
    Box(modifier = ringModifier) {
        // The avatar's own presence light (the square pixel in its corner, cut out of the
        // container), not a round dot of the card's.
        RaftAvatarWithStatus(
            statusColor = statusDotColor,
            avatarSize = RaftAvatarSize.Sm.edge,
            cutoutColor = cutoutColor,
            statusModifier = Modifier.testTag(AgentVoiceCallPillStatusDotTestTag),
        ) {
            RaftAppAvatarSticker(
                kind = RaftAvatarKind.Agent,
                avatarWireValue = call.agent.avatarWireValue,
                label = call.agent.name,
                size = RaftAvatarSize.Sm,
                cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Agent, call.agent.id),
                cacheServerId = call.serverId,
            )
        }
    }
}

/**
 * Pure presentation for the collapsed compact/phone edge-docked Agent Voice call tab
 * (`raft-design#1677`, `slock#19189`):
 * - Uses [resolveAgentVoiceCallCollapsedEdgeChromeSpec] with [AgentVoiceCallCollapsedCornerRadius]
 *   (`RaftRadius.Container`, flat outer edge flush with the screen, never full pill).
 * - Shows agent avatar (with a `presence-online` speaking ring while the agent speaks), live phase
 *   status dot, muted/mic-blocked indicator when active, and compact tabular elapsed clock (`m:ss`).
 * - Single tap expands back to [AgentVoiceCallCard] without interrupting the live call session.
 */
@Composable
internal fun AgentVoiceCallEdgePill(
    call: AgentVoiceCallState,
    nowEpochMs: Long,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    edge: RaftFloatingPillEdge = AgentVoiceCallPillDefaultEdge,
    isDetached: Boolean = false,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val dark = RaftTheme.isDark
    val layoutDirection = LocalLayoutDirection.current
    val agentName = call.agent.name
    val phase = call.phase
    val blockedMic = call.micLost
    val inCall = phase == AgentVoiceCallPhase.Live || phase == AgentVoiceCallPhase.Reconnecting
    val showMutedBadge = inCall && (call.muted || blockedMic)
    val liveClock =
        if (phase == AgentVoiceCallPhase.Live) {
            val liveSince = call.liveSinceEpochMs ?: nowEpochMs
            formatAgentVoiceCallClock((nowEpochMs - liveSince).coerceAtLeast(0L))
        } else {
            null
        }
    val statusSummary =
        liveClock
            ?: when (phase) {
                AgentVoiceCallPhase.Starting,
                AgentVoiceCallPhase.Connecting -> stringResource(Res.string.agent_voice_call_connecting)
                AgentVoiceCallPhase.Reconnecting -> stringResource(Res.string.agent_voice_call_reconnecting)
                AgentVoiceCallPhase.Live -> stringResource(Res.string.agent_voice_call_connected)
                AgentVoiceCallPhase.Ended ->
                    stringResource(Res.string.agent_voice_call_ended, formatAgentVoiceCallClock(call.durationMs ?: 0L))
                AgentVoiceCallPhase.Failed -> stringResource(Res.string.agent_voice_call_not_connected)
            }
    val a11yLabel = stringResource(Res.string.agent_voice_call_pill_expand_a11y, agentName, statusSummary)
    val statusDotColor = agentVoiceCallStatusDotColor(phase, colors.foregroundHint)
    val chromeSpec = resolveAgentVoiceCallCollapsedEdgeChromeSpec(edge = edge, isDetached = isDetached)
    val pillShape = chromeSpec.toShape(layoutDirection)

    CompositionLocalProvider(
        LocalRaftContentColor provides colors.foreground,
        LocalRaftSurfaceColor provides colors.layerPopover,
    ) {
        Row(
            modifier =
                modifier
                    .testTag(AgentVoiceCallEdgePillTestTag)
                    .semantics { contentDescription = a11yLabel }
                    .shadow(elevation = if (dark) 10.dp else 6.dp, shape = pillShape)
                    .clip(pillShape)
                    .background(colors.layerPopover, pillShape)
                    .border(RaftStroke.Hairline, colors.lineSeam, pillShape)
                    .raftClickable(onClick = onExpand, shape = pillShape, tier = RaftHoverTier.Subtle)
                    .absolutePadding(
                        left = chromeSpec.leftPaddingDp,
                        right = chromeSpec.rightPaddingDp,
                        top = 8.dp,
                        bottom = 8.dp,
                    ),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AgentVoiceCallCollapsedAvatar(
                call = call,
                statusDotColor = statusDotColor,
                cutoutColor = colors.layerPopover,
            )
            if (showMutedBadge) {
                CompositionLocalProvider(LocalRaftContentColor provides colors.dangerStrong) {
                    RaftContentLucideIcon(
                        name = RaftLucideIconName.MicOff,
                        size = 14.dp,
                        modifier = Modifier.testTag(AgentVoiceCallPillMutedTestTag),
                    )
                }
            }
            if (liveClock != null) {
                RaftText(
                    text = liveClock,
                    modifier = Modifier.testTag(AgentVoiceCallPillClockTestTag),
                    style = typography.footnote.copy(fontFeatureSettings = AgentVoiceCallTabularFiguresFeature),
                    color = colors.foreground,
                    maxLines = 1,
                    softWrap = false,
                )
            } else {
                val phaseIconColor =
                    if (phase == AgentVoiceCallPhase.Reconnecting) {
                        colors.warningGraphic
                    } else {
                        colors.foregroundMuted
                    }
                val phaseIconName =
                    if (phase == AgentVoiceCallPhase.Reconnecting) {
                        RaftLucideIconName.WifiOff
                    } else {
                        RaftLucideIconName.Phone
                    }
                CompositionLocalProvider(LocalRaftContentColor provides phaseIconColor) {
                    RaftContentLucideIcon(
                        name = phaseIconName,
                        size = 14.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentVoiceCallCaptionsPane(
    captions: List<AgentVoiceCaption>,
    agentName: String,
    youLabel: String,
    listState: LazyListState,
    maxHeight: Dp,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val canScrollBackward by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val canScrollForward by remember(listState) { derivedStateOf { listState.canScrollForward } }

    LazyColumn(
        state = listState,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .testTag("agent-voice-call-captions")
                .raftScrollbar(
                    state = listState,
                    size = RaftScrollbarSize.Small,
                )
                .raftMaskFadeY(
                    top = canScrollBackward,
                    bottom = canScrollForward,
                ),
        contentPadding = PaddingValues(end = 8.dp),
    ) {
        itemsIndexed(
            items = captions,
            key = { _, line -> line.id },
        ) { index, line ->
            val who =
                stringResource(
                    Res.string.agent_voice_call_caption_who,
                    if (line.mine) youLabel else agentName,
                )
            val annotated =
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(who)
                    }
                    append(' ')
                    append(line.text)
                }
            RaftText(
                text = annotated,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = if (index < captions.lastIndex) 6.dp else 0.dp),
                style = typography.footnote,
                color = if (line.mine) colors.foregroundMuted else colors.foreground,
            )
        }
        item(key = AgentVoiceCallCaptionsBottomSentinelKey) {
            Spacer(modifier = Modifier.height(1.dp))
        }
    }
}

/**
 * Pure presentation for the floating Agent Voice call card (mirrors web `AgentVoiceCallPanel.tsx`,
 * `slock#19170` & `slock#19189`):
 * agent avatar (with a still `presence-online` ring while speaking), agent name + live phase / clock,
 * optional collapse control while active, bounded scrollable unclamped live captions with auto-follow
 * and Back-to-bottom cue, mid-call mic warning banner, typed failure/end notes, and Mute / Speaker /
 * Hang up (or Close once over).
 */
@Composable
internal fun AgentVoiceCallCard(
    call: AgentVoiceCallState,
    nowEpochMs: Long,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangUp: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    draggable: Boolean = false,
    isDragging: Boolean = false,
    onCollapseToPill: (() -> Unit)? = null,
    maxCaptionsHeight: Dp = AgentVoiceCallCaptionsDefaultMaxHeight,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val density = LocalDensity.current
    val agentName = call.agent.name
    val phase = call.phase
    val inCall = phase == AgentVoiceCallPhase.Live || phase == AgentVoiceCallPhase.Reconnecting
    val over = !call.isActive
    val visibleCaptions = if (!over && call.captions.isNotEmpty()) call.captions else emptyList()
    val captionListState = rememberLazyListState()
    var captionFollowState by remember(call.callId) { mutableStateOf(AgentVoiceCaptionFollowState()) }
    val programmaticCaptionScroll = remember(call.callId) { AgentVoiceCallMutableBooleanBox() }
    var captionJumpNonce by remember(call.callId) { mutableIntStateOf(0) }
    val endThresholdPx = with(density) { AgentVoiceCallCaptionsAtBottomThreshold.roundToPx() }

    LaunchedEffect(visibleCaptions.isEmpty()) {
        if (visibleCaptions.isEmpty()) {
            captionFollowState =
                reduceAgentVoiceCaptionFollowState(captionFollowState, AgentVoiceCaptionFollowEvent.Reset)
        }
    }

    LaunchedEffect(captionListState, endThresholdPx, programmaticCaptionScroll) {
        var userScrollActive = false
        snapshotFlow {
            val layoutInfo = captionListState.layoutInfo
            val lastItem = layoutInfo.visibleItemsInfo.lastOrNull()
            Triple(
                captionListState.isScrollInProgress,
                captionListState.canScrollForward,
                Triple(
                    layoutInfo.totalItemsCount,
                    lastItem?.let { it.index to (it.offset + it.size) },
                    layoutInfo.viewportEndOffset,
                ),
            )
        }.collect { (inProgress, canForward, layoutTriple) ->
            if (programmaticCaptionScroll.value) return@collect
            val (totalItemsCount, lastItem, viewportEndOffset) = layoutTriple
            val atBottom =
                isAgentVoiceCallCaptionListAtBottom(
                    totalItemsCount = totalItemsCount,
                    lastVisibleItemIndex = lastItem?.first,
                    lastVisibleItemEndPx = lastItem?.second,
                    viewportEndPx = viewportEndOffset,
                    canScrollForward = canForward,
                    thresholdPx = endThresholdPx,
                )
            if (inProgress) {
                userScrollActive = true
                captionFollowState =
                    reduceAgentVoiceCaptionFollowState(
                        captionFollowState,
                        if (atBottom) {
                            AgentVoiceCaptionFollowEvent.UserScrollToBottom
                        } else {
                            AgentVoiceCaptionFollowEvent.UserScrollAwayFromBottom
                        },
                    )
            } else if (userScrollActive) {
                userScrollActive = false
                captionFollowState =
                    reduceAgentVoiceCaptionFollowState(
                        captionFollowState,
                        if (atBottom) {
                            AgentVoiceCaptionFollowEvent.UserScrollToBottom
                        } else {
                            AgentVoiceCaptionFollowEvent.UserScrollAwayFromBottom
                        },
                    )
            } else if (!captionFollowState.following && atBottom) {
                captionFollowState =
                    reduceAgentVoiceCaptionFollowState(
                        captionFollowState,
                        AgentVoiceCaptionFollowEvent.UserScrollToBottom,
                    )
            }
        }
    }

    val captionTailKey =
        Triple(
            visibleCaptions.size,
            visibleCaptions.lastOrNull()?.id,
            visibleCaptions.sumOf { it.text.length },
        )
    LaunchedEffect(captionTailKey, captionFollowState.following, captionJumpNonce, programmaticCaptionScroll) {
        if (!captionFollowState.following || visibleCaptions.isEmpty()) return@LaunchedEffect
        programmaticCaptionScroll.value = true
        try {
            captionListState.scrollToItem(index = visibleCaptions.size)
        } finally {
            programmaticCaptionScroll.value = false
        }
    }

    val announcement =
        when (phase) {
            AgentVoiceCallPhase.Starting,
            AgentVoiceCallPhase.Connecting -> stringResource(Res.string.agent_voice_call_connecting)
            AgentVoiceCallPhase.Reconnecting -> stringResource(Res.string.agent_voice_call_reconnecting)
            AgentVoiceCallPhase.Live -> stringResource(Res.string.agent_voice_call_connected)
            AgentVoiceCallPhase.Ended ->
                stringResource(Res.string.agent_voice_call_ended, formatAgentVoiceCallClock(call.durationMs ?: 0L))
            AgentVoiceCallPhase.Failed -> stringResource(Res.string.agent_voice_call_not_connected)
        }
    val stateLine =
        if (phase == AgentVoiceCallPhase.Live) {
            val liveSince = call.liveSinceEpochMs ?: nowEpochMs
            formatAgentVoiceCallClock((nowEpochMs - liveSince).coerceAtLeast(0L))
        } else {
            announcement
        }

    val micWarningText =
        if (inCall && call.micLost) {
            stringResource(Res.string.agent_voice_call_mic_live_none, agentName)
        } else {
            null
        }

    val notes = buildCallNotes(call = call, agentName = agentName)
    val windowLabel = stringResource(Res.string.agent_voice_call_window, agentName)
    val muteLabel = stringResource(Res.string.agent_voice_call_mute)
    val speakerLabel = stringResource(Res.string.agent_voice_call_speaker)
    val micUnavailableLabel = stringResource(Res.string.agent_voice_call_mic_unavailable)
    val hangUpLabel = stringResource(Res.string.agent_voice_call_hang_up)
    val collapseLabel = stringResource(Res.string.agent_voice_call_collapse_to_pill)
    val backToBottomLabel = stringResource(Res.string.thread_action_back_to_bottom)
    val youLabel = stringResource(Res.string.agent_voice_call_you)
    val cardShape = RoundedCornerShape(RaftRadius.Container)
    val targetElevation =
        when {
            isDragging && RaftTheme.isDark -> AgentVoiceCallCardDragElevationDark
            isDragging -> AgentVoiceCallCardDragElevationLight
            RaftTheme.isDark -> AgentVoiceCallCardRestElevationDark
            else -> AgentVoiceCallCardRestElevationLight
        }
    val shadowElevation by animateDpAsState(
        targetValue = targetElevation,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
    )

    CompositionLocalProvider(
        LocalRaftContentColor provides colors.foreground,
        LocalRaftSurfaceColor provides colors.layerPopover,
    ) {
        Box(
            modifier =
                modifier
                    .testTag("agent-voice-call-window")
                    .semantics { contentDescription = windowLabel }
                    .shadow(elevation = shadowElevation, shape = cardShape)
                    .clip(cardShape)
                    .background(colors.layerPopover, cardShape)
                    .border(RaftStroke.Hairline, colors.lineSeam, cardShape),
        ) {
            if (draggable) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = AgentVoiceCallDragHandleTopInset)
                            .width(AgentVoiceCallDragHandleWidth)
                            .height(AgentVoiceCallDragHandleHeight)
                            .clip(RoundedCornerShape(AgentVoiceCallDragHandleRadius))
                            .background(colors.foregroundHint.copy(alpha = AgentVoiceCallDragHandleAlpha))
                            .testTag("agent-voice-call-drag-handle"),
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val ringShape = RoundedCornerShape(RaftRadius.Control)
                    val ringModifier =
                        if (call.agentSpeaking) {
                            Modifier
                                .testTag("agent-voice-call-speaking-ring")
                                .border(AgentVoiceCallSpeakingRingStroke, RaftUiPalette.presenceOnline, ringShape)
                                .padding(AgentVoiceCallSpeakingRingPadding)
                        } else {
                            Modifier.padding(AgentVoiceCallSpeakingRingPadding)
                        }
                    Box(modifier = ringModifier) {
                        RaftAppAvatarSticker(
                            kind = RaftAvatarKind.Agent,
                            avatarWireValue = call.agent.avatarWireValue,
                            label = agentName,
                            size = RaftAvatarSize.Md,
                            cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Agent, call.agent.id),
                            cacheServerId = call.serverId,
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        RaftText(
                            text = agentName,
                            modifier = Modifier.testTag("agent-voice-call-name"),
                            style = typography.cardTitle,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        RaftText(
                            text = stateLine,
                            modifier =
                                Modifier
                                    .testTag("agent-voice-call-state")
                                    .semantics {
                                        if (phase != AgentVoiceCallPhase.Live) {
                                            liveRegion = LiveRegionMode.Polite
                                        }
                                    },
                            style = typography.callout.copy(fontFeatureSettings = AgentVoiceCallTabularFiguresFeature),
                            color = colors.foregroundMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (onCollapseToPill != null && canCollapseAgentVoiceCallToPill(call)) {
                        RaftIconButton(
                            onClick = onCollapseToPill,
                            tooltip = collapseLabel,
                            variant = RaftButtonVariant.Ghost,
                            size = RaftIconButtonSize.Sm,
                            modifier = Modifier.testTag(AgentVoiceCallCollapseButtonTestTag),
                        ) {
                            RaftContentLucideIcon(
                                name = RaftLucideIconName.Minimize2,
                                size = 16.dp,
                            )
                        }
                    }
                }

                if (visibleCaptions.isNotEmpty()) {
                    AgentVoiceCallCaptionsPane(
                        captions = visibleCaptions,
                        agentName = agentName,
                        youLabel = youLabel,
                        listState = captionListState,
                        maxHeight = maxCaptionsHeight,
                    )
                }

                if (micWarningText != null) {
                    RaftBanner(
                        description = micWarningText,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        showIcon = true,
                        modifier = Modifier.testTag("agent-voice-call-mic"),
                    )
                }

                if (notes.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("agent-voice-call-notes"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        notes.forEach { note ->
                            RaftText(
                                text = note.text,
                                style = typography.footnote,
                                color = if (note.muted) colors.foregroundMuted else colors.foreground,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (visibleCaptions.isNotEmpty() && captionFollowState.showJumpToBottom) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            RaftButton(
                                text = backToBottomLabel,
                                onClick = {
                                    captionFollowState =
                                        reduceAgentVoiceCaptionFollowState(
                                            captionFollowState,
                                            AgentVoiceCaptionFollowEvent.JumpToBottom,
                                        )
                                    captionJumpNonce += 1
                                },
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Compact,
                                leadingIcon = {
                                    RaftGlyphIcon(
                                        glyph = RaftGlyph.ArrowDown,
                                        size = 12.dp,
                                    )
                                },
                                modifier = Modifier.testTag(AgentVoiceCallCaptionsJumpButtonTestTag),
                            )
                        }
                    }
                    if (over) {
                        RaftButton(
                            text = stringResource(Res.string.common_close),
                            onClick = onClose,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag("agent-voice-call-close"),
                        )
                    } else {
                        if (inCall) {
                            val micBlocked = call.micLost
                            RaftIconToggleButton(
                                checked = call.muted,
                                onCheckedChange = { onToggleMute() },
                                tooltip = if (micBlocked) micUnavailableLabel else muteLabel,
                                size = RaftIconButtonSize.Lg,
                                enabled = !micBlocked,
                                modifier = Modifier.testTag("agent-voice-call-mute"),
                            ) {
                                RaftContentLucideIcon(
                                    name = if (call.muted || micBlocked) RaftLucideIconName.MicOff else RaftLucideIconName.Mic,
                                    size = RaftTheme.controls.iconSize,
                                )
                            }
                            // Speaker is a route: on plays out loud, off goes back to the earpiece. A headset
                            // always wins, so the toggle waits while one is connected.
                            val headset = agentVoiceCallHeadsetRoute(call.audioRoute)
                            RaftIconToggleButton(
                                checked = call.speakerOn && !headset,
                                onCheckedChange = { onToggleSpeaker() },
                                tooltip = speakerLabel,
                                size = RaftIconButtonSize.Lg,
                                enabled = !headset,
                                modifier = Modifier.testTag("agent-voice-call-speaker"),
                            ) {
                                RaftContentLucideIcon(
                                    name = RaftLucideIconName.Volume2,
                                    size = RaftTheme.controls.iconSize,
                                )
                            }
                        }
                        RaftIconButton(
                            onClick = onHangUp,
                            tooltip = hangUpLabel,
                            variant = RaftButtonVariant.Warning,
                            size = RaftIconButtonSize.Lg,
                            modifier = Modifier.testTag("agent-voice-call-hang-up"),
                        ) {
                            RaftContentLucideIcon(
                                name = RaftLucideIconName.PhoneOff,
                                size = RaftTheme.controls.iconSize,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class AgentVoiceCallNoteLine(
    val text: String,
    val muted: Boolean,
)

@Composable
private fun buildCallNotes(
    call: AgentVoiceCallState,
    agentName: String,
): List<AgentVoiceCallNoteLine> =
    buildList {
        if (call.phase == AgentVoiceCallPhase.Failed) {
            val problem = call.problem ?: AgentVoiceCallProblem.Failed
            add(
                AgentVoiceCallNoteLine(
                    text = agentVoiceProblemText(problem, agentName),
                    muted = problem.recoverable,
                )
            )
            call.problemTraceId?.takeIf { it.isNotBlank() }?.let { traceId ->
                add(
                    AgentVoiceCallNoteLine(
                        text = stringResource(Res.string.error_trace_id_value, traceId),
                        muted = true,
                    )
                )
            }
        }
        if (call.phase == AgentVoiceCallPhase.Ended) {
            if (call.endReason == AgentVoiceCallEndReason.Interrupted) {
                add(
                    AgentVoiceCallNoteLine(
                        text = stringResource(Res.string.agent_voice_call_interrupted),
                        muted = false,
                    )
                )
            }
            if (call.endReason == AgentVoiceCallEndReason.Lost) {
                add(
                    AgentVoiceCallNoteLine(
                        text = stringResource(Res.string.agent_voice_call_connection_lost),
                        muted = false,
                    )
                )
            }
            if (call.limitReached) {
                add(
                    AgentVoiceCallNoteLine(
                        text = stringResource(Res.string.agent_voice_call_limit, CODEX_REALTIME_CALL_MAX_MINUTES),
                        muted = false,
                    )
                )
            }
        }
    }

@Composable
private fun agentVoiceProblemText(
    problem: AgentVoiceCallProblem,
    agentName: String,
): String =
    when (problem) {
        AgentVoiceCallProblem.NotAllowed -> stringResource(Res.string.agent_voice_call_problem_not_allowed)
        AgentVoiceCallProblem.AgentOffline -> stringResource(Res.string.agent_voice_call_problem_agent_offline, agentName)
        AgentVoiceCallProblem.Unavailable -> stringResource(Res.string.agent_voice_call_problem_unavailable)
        AgentVoiceCallProblem.UnsupportedRuntime -> stringResource(Res.string.agent_voice_call_problem_unsupported_runtime, agentName)
        AgentVoiceCallProblem.RateLimited -> stringResource(Res.string.agent_voice_call_problem_rate_limited)
        AgentVoiceCallProblem.Failed -> stringResource(Res.string.agent_voice_call_problem_failed)
        AgentVoiceCallProblem.MicPermission -> stringResource(Res.string.agent_voice_call_mic_permission)
        AgentVoiceCallProblem.MicBusy -> stringResource(Res.string.agent_voice_call_mic_busy)
        AgentVoiceCallProblem.MicNone -> stringResource(Res.string.agent_voice_call_mic_none)
        AgentVoiceCallProblem.ConnectFailed -> stringResource(Res.string.agent_voice_call_problem_connect_failed)
        AgentVoiceCallProblem.Interrupted -> stringResource(Res.string.agent_voice_call_interrupted)
    }

/** A wired or Bluetooth headset holds the route; Speaker waits until it goes. */
internal fun agentVoiceCallHeadsetRoute(route: CodexRealtimeAudioRoute?): Boolean =
    route == CodexRealtimeAudioRoute.WiredHeadset || route == CodexRealtimeAudioRoute.Bluetooth
