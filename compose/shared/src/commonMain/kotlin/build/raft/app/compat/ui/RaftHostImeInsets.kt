package build.raft.app.compat.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import build.raft.designsystem.components.LocalRaftToastAvoidanceActive
import build.raft.designsystem.components.RaftToastBottomInsetProvider
import kotlin.math.roundToInt

/*
 * The keyboard as the host window last reported it (Hands 1af517cc, Android 16, Huawei: in a DM
 * the keyboard came up and the composer stayed behind it).
 *
 * Compose's `WindowInsets.ime` follows the platform's IME inset *animation*: once an animation is
 * prepared it ignores every plain inset dispatch until that animation ends. When the platform
 * shows or hides the keyboard without running an animation through this window (a keyboard that
 * opens "by itself": focus restored on return, an IME the system re-shows, a show that cancels a
 * running hide), `WindowInsets.ime` keeps the old value. The diagnostics show exactly that: the DM
 * behind the reply page took the new keyboard at once, the page in front kept a zero keyboard for
 * 356 ms and then jumped, and a one-frame keyboard blip never reached its layout. Everything
 * placed from `WindowInsets.ime` (the composer's bottom padding, the shell's bar hiding) then sits
 * behind the keyboard.
 *
 * The Android and iOS hosts therefore drive `imeBottomPx` directly as the single authoritative IME
 * height (`imeAnimationRunning` stays `false` permanently on both platforms so Compose never
 * switches between two inset sources mid-animation or at settlement):
 * - Android: settled heights from `onApplyWindowInsets`, per-frame interpolated heights from
 *   `WindowInsetsAnimation.Callback.onProgress`, and Choreographer vsync reconciliation if an OEM
 *   drops `onStart`/`onEnd`.
 * - iOS: curve-matched per-frame heights from `UIKeyboardWillChangeFrameNotification` and settled
 *   heights from `UIKeyboardDidChangeFrameNotification` / zero-duration changes (see
 *   [ProvideRaftPlatformImeInsets]).
 * Hosts that publish nothing (desktop, tests) keep reading `WindowInsets.ime` alone.
 */

/**
 * IME geometry reported by the native host for its window. Written on the main thread.
 *
 * When constructed with a [delegate] (per stack entry in `RaftMobilePageStackDisplay`), setting
 * [active] to `false` short-circuits [effectiveImeBottomPx] to `0` without reading [delegate]'s
 * snapshot state, so covered stack pages register zero snapshot subscriptions and never invalidate
 * during IME animation frames on the top page (`#proj-mobile:#460`). While [active] is `true`,
 * reads forward synchronously to [delegate] with zero coroutine frame lag.
 */
@Stable
class RaftHostImeInsets(
    private val delegate: RaftHostImeInsets? = null,
) {
    /** Bottom IME inset of the window in px, driven directly by the native host. */
    var imeBottomPx: Int by mutableIntStateOf(0)

    /**
     * Whether this instance forwards [delegate]'s live IME state. Inactive proxies return `0` /
     * `false` without reading [delegate].
     */
    var active: Boolean by mutableStateOf(true)

    /**
     * When `true`, `WindowInsets.ime` is used instead of [effectiveImeBottomPx]. Both Android and
     * iOS keep this `false` so the host remains the single authoritative inset source.
     */
    var imeAnimationRunning: Boolean by mutableStateOf(false)

    /** Synchronous effective IME bottom inset in px; reads [delegate] only while [active]. */
    val effectiveImeBottomPx: Int
        get() = if (!active) 0 else delegate?.effectiveImeBottomPx ?: imeBottomPx

    /** Synchronous effective IME animation flag; reads [delegate] only while [active]. */
    val effectiveImeAnimationRunning: Boolean
        get() = if (!active) false else delegate?.effectiveImeAnimationRunning ?: imeAnimationRunning
}

/** The host's IME report for this composition's window; null where the host reports none. */
val LocalRaftHostImeInsets = staticCompositionLocalOf<RaftHostImeInsets?> { null }

/**
 * Provides a stable per-page proxy [RaftHostImeInsets] scoped to [LocalRaftHostImeInsets].
 *
 * The proxy instance never changes across push/pop transitions (avoiding `staticCompositionLocalOf`
 * subtree recomposition); only [RaftHostImeInsets.active] toggles, disconnecting covered pages from
 * the window's live IME snapshot writes while keeping the top page synchronously wired.
 */
@Composable
internal fun RaftProvideStackPageHostImeInsets(
    active: Boolean,
    /** Page name for the dm:@artin:#236 `ime_diag stack_page_ime_proxy` lines; null logs nothing. */
    diagPage: String? = null,
    content: @Composable () -> Unit,
) {
    val parentHostIme = LocalRaftHostImeInsets.current
    if (parentHostIme == null) {
        content()
        return
    }
    val proxy =
        remember(parentHostIme) {
            RaftHostImeInsets(delegate = parentHostIme).apply { this.active = active }
        }
    SideEffect {
        if (proxy.active != active) {
            proxy.active = active
            if (diagPage != null) {
                RaftImeDiagnostics.log(
                    "stack_page_ime_proxy page=$diagPage active=$active windowImePx=${parentHostIme.effectiveImeBottomPx}",
                )
            }
        }
    }
    CompositionLocalProvider(LocalRaftHostImeInsets provides proxy, content = content)
}

/**
 * Wraps one page's content with the platform's own keyboard report, where the platform needs one.
 *
 * iOS: CMP 1.12 animates `WindowInsets.ime` with the wrong curve (it passes the keyboard's
 * `UIViewAnimationCurve` raw value as `UIViewAnimationOptions` without the `<< 16` shift, so the
 * keyboard's curve 7 becomes ease-in-out; CMP-10448, fixed upstream in 1.13). The composer then
 * trails the keyboard by up to a third of its height at the start of the slide and catches up at
 * the end, which reads as a low-frame-rate, unglued keyboard. The iOS actual follows the keyboard
 * with the real curve and keeps [RaftHostImeInsets.imeBottomPx] as the single authoritative IME
 * inset source even after settling (no handoff back to `WindowInsets.ime`).
 * Android's host provides [LocalRaftHostImeInsets] round its page stack itself and the desktop has
 * no software keyboard: both pass [content] through.
 */
@Composable
internal expect fun ProvideRaftPlatformImeInsets(content: @Composable () -> Unit)

/**
 * The keyboard's bottom inset to lay out against: the animated Compose value while a platform IME
 * animation drives it (or when the host reports nothing), the host's dispatched value otherwise.
 */
internal fun resolveRaftImeBottomPx(
    composeImeBottomPx: Int,
    hostImeBottomPx: Int?,
    hostImeAnimationRunning: Boolean,
): Int =
    if (hostImeBottomPx == null || hostImeAnimationRunning) {
        composeImeBottomPx
    } else {
        hostImeBottomPx
    }.coerceAtLeast(0)

/**
 * Reads the active keyboard bottom inset for [host] against [ime]. State reads happen in the
 * caller's phase, so call it from a layout block to keep keyboard frames out of composition.
 *
 * Short-circuits before reading [ime] when [host] owns the inset (`host != null &&
 * !host.effectiveImeAnimationRunning`) so callers do not subscribe to both `WindowInsets.ime` and
 * [RaftHostImeInsets] simultaneously (`#proj-mobile:#460`).
 */
internal fun raftImeBottomPx(ime: WindowInsets, host: RaftHostImeInsets?, density: Density): Int {
    if (host != null && !host.effectiveImeAnimationRunning) {
        return host.effectiveImeBottomPx.coerceAtLeast(0)
    }
    return ime.getBottom(density).coerceAtLeast(0)
}

/** The current keyboard bottom inset in px for this window (see [resolveRaftImeBottomPx]). */
@Composable
internal fun raftImeBottomPx(density: Density): Int =
    raftImeBottomPx(WindowInsets.ime, LocalRaftHostImeInsets.current, density)

/**
 * Whether the software keyboard is currently open (`raftImeBottomPx > 0`).
 *
 * Backed by [derivedStateOf] so callers recompose only on the open/closed boolean transition,
 * never on intermediate IME animation frames.
 */
@Composable
internal fun rememberRaftImeVisible(): Boolean {
    val ime = WindowInsets.ime
    val hostIme = LocalRaftHostImeInsets.current
    val density = LocalDensity.current
    val visible by remember(ime, hostIme, density) {
        derivedStateOf { raftImeBottomPx(ime, hostIme, density) > 0 }
    }
    return visible
}

/**
 * Shared compact-viewport IME space rule for list+footer pickers (`#proj-mobile:#584`): while the
 * software keyboard is open, secondary pinned chrome (auxiliary footer cards, stacked roster action
 * bars, redundant selected-chip trays) yields unless [keepSecondaryVisible] explicitly requires it
 * (e.g. a zero-match "Create agent" search action), preserving readable list height and preventing
 * primary CTA clipping on compact phones (360×640dp).
 */
internal fun shouldYieldSecondaryChromeForIme(
    imeVisible: Boolean,
    keepSecondaryVisible: Boolean = false,
): Boolean = imeVisible && !keepSecondaryVisible

/**
 * Feeds the host's live bottom safe-area + keyboard inset into the enclosing `RaftToastHost`
 * ([RaftToastBottomInsetProvider]), so toasts follow the exact same IME source as the composer
 * (Android's dispatched [LocalRaftHostImeInsets] and iOS's curve-matched keyboard tracker) instead
 * of fighting CMP's raw `WindowInsets.safeDrawing`.
 */
@Composable
fun RaftToastHostImeBottomInset() {
    if (!LocalRaftToastAvoidanceActive.current) return
    val nonImeBottom = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val ime = WindowInsets.ime
    val hostIme = LocalRaftHostImeInsets.current
    RaftToastBottomInsetProvider {
        maxOf(nonImeBottom.getBottom(this), raftImeBottomPx(ime, hostIme, this)).toFloat()
    }
}

/**
 * Resolves bottom padding for a bottom-pinned bar or full-screen panel so content stays clear of
 * both the system bottom safe area and an open software keyboard without double-counting the safe
 * area while the keyboard covers it (`dm:@artin:#13`).
 */
internal fun resolveRaftImeAwareBottomPaddingPx(
    basePaddingPx: Int,
    bottomSafeAreaPx: Int,
    imeBottomPx: Int,
): Int = basePaddingPx.coerceAtLeast(0) + maxOf(bottomSafeAreaPx.coerceAtLeast(0), imeBottomPx.coerceAtLeast(0))

/**
 * Layout-phase bottom padding following live [raftImeBottomPx] (iOS curve-matched host insets,
 * Android host insets, or Compose [WindowInsets.ime] in tests/desktop) with zero per-frame
 * recomposition and exact pixel parity when the keyboard is closed.
 */
@Composable
internal fun Modifier.raftImeAwareBottomPadding(
    baseBottomPadding: Dp = 0.dp,
    bottomSafeArea: Dp = 0.dp,
): Modifier {
    val ime = WindowInsets.ime
    val hostIme = LocalRaftHostImeInsets.current
    return this.then(
        remember(ime, hostIme, baseBottomPadding, bottomSafeArea) {
            Modifier.layout { measurable, constraints ->
                val bottomPx =
                    resolveRaftImeAwareBottomPaddingPx(
                        basePaddingPx = baseBottomPadding.roundToPx(),
                        bottomSafeAreaPx = bottomSafeArea.roundToPx(),
                        imeBottomPx = raftImeBottomPx(ime, hostIme, this),
                    )
                val childConstraints = constraints.offset(vertical = -bottomPx)
                val placeable = measurable.measure(childConstraints)
                val width = constraints.constrainWidth(placeable.width)
                val height = constraints.constrainHeight(placeable.height + bottomPx)
                layout(width, height) {
                    placeable.placeRelative(0, 0)
                }
            }
        },
    )
}

/**
 * Resolves only the keyboard height exceeding an already-applied [bottomSafeAreaPx] (e.g. a list
 * whose `contentPadding` already includes `bottomSafeArea`), preventing double-counted safe area
 * while keeping edge-to-edge scrolling untouched when the keyboard is closed.
 */
internal fun resolveRaftImeExtraAboveSafeAreaPx(
    bottomSafeAreaPx: Int,
    imeBottomPx: Int,
): Int = (imeBottomPx.coerceAtLeast(0) - bottomSafeAreaPx.coerceAtLeast(0)).coerceAtLeast(0)

@Composable
internal fun Modifier.raftImeExtraBottomPadding(bottomSafeArea: Dp = 0.dp): Modifier {
    val ime = WindowInsets.ime
    val hostIme = LocalRaftHostImeInsets.current
    return this.then(
        remember(ime, hostIme, bottomSafeArea) {
            Modifier.layout { measurable, constraints ->
                val bottomPx =
                    resolveRaftImeExtraAboveSafeAreaPx(
                        bottomSafeAreaPx = bottomSafeArea.roundToPx(),
                        imeBottomPx = raftImeBottomPx(ime, hostIme, this),
                    )
                val childConstraints = constraints.offset(vertical = -bottomPx)
                val placeable = measurable.measure(childConstraints)
                val width = constraints.constrainWidth(placeable.width)
                val height = constraints.constrainHeight(placeable.height + bottomPx)
                layout(width, height) {
                    placeable.placeRelative(0, 0)
                }
            }
        },
    )
}

/**
 * Resolves the total height of a bottom-split sheet (such as attachment comments under a file
 * preview) so it keeps [fraction] of the viewport when the keyboard is closed and expands upward
 * by [imeBottomPx] (clamped to [maxHeightPx]) while the keyboard is open, keeping the visible
 * sheet area above the keyboard unstarved. [raftImeAwareSheetHeight] passes the bottom safe area
 * the same way while the keyboard is closed.
 */
internal fun resolveRaftImeAwareSheetHeightPx(
    maxHeightPx: Int,
    fraction: Float,
    imeBottomPx: Int,
): Int {
    val boundedMax = maxHeightPx.coerceAtLeast(0)
    val baseHeight = (boundedMax * fraction.coerceIn(0f, 1f)).roundToInt().coerceAtLeast(0)
    return (baseHeight + imeBottomPx.coerceAtLeast(0)).coerceAtMost(boundedMax)
}

@Composable
internal fun Modifier.raftImeAwareSheetHeight(fraction: Float, bottomSafeArea: Dp = 0.dp): Modifier {
    val ime = WindowInsets.ime
    val hostIme = LocalRaftHostImeInsets.current
    return this.then(
        remember(ime, hostIme, fraction, bottomSafeArea) {
            Modifier.layout { measurable, constraints ->
                if (!constraints.hasBoundedHeight) {
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
                } else {
                    val targetHeight =
                        resolveRaftImeAwareSheetHeightPx(
                            maxHeightPx = constraints.maxHeight,
                            fraction = fraction,
                            imeBottomPx = maxOf(raftImeBottomPx(ime, hostIme, this), bottomSafeArea.roundToPx()),
                        ).coerceAtLeast(constraints.minHeight)
                    val placeable =
                        measurable.measure(
                            constraints.copy(minHeight = targetHeight, maxHeight = targetHeight),
                        )
                    layout(placeable.width, placeable.height) {
                        placeable.placeRelative(0, 0)
                    }
                }
            }
        },
    )
}

/**
 * Coordinates IME avoidance between an enclosing page shell (e.g. `SettingsDetailShell`) and a
 * descendant `LazyColumn` that supplies IME bottom clearance via `contentPadding`.
 *
 * Shrinking a `LazyColumn`'s layout height when the keyboard opens evicts off-viewport focused
 * items before `BringIntoView` can run (causing first-tap focus loss). When a `LazyColumn` claims
 * IME avoidance via [rememberRaftImeAwareContentPadding], the enclosing shell keeps the viewport
 * unshrunk, the `LazyColumn` expands `contentPadding.bottom` during its measure pass with zero
 * recompositions, and `raftAppEditorBehavior` includes the unshrunk IME height in its
 * `BringIntoViewRequester` rectangle so the focused field scrolls cleanly above the keyboard.
 */
@Stable
internal class RaftImeViewportCoordinator {
    private val claimants = mutableSetOf<Any>()
    var isContentPaddingClaimed: Boolean by mutableStateOf(false)
        private set

    fun claim(token: Any) {
        if (claimants.add(token)) {
            isContentPaddingClaimed = true
        }
    }

    fun release(token: Any) {
        if (claimants.remove(token)) {
            isContentPaddingClaimed = claimants.isNotEmpty()
        }
    }
}

internal val LocalRaftImeViewportCoordinator =
    compositionLocalOf<RaftImeViewportCoordinator?> { null }

@Composable
internal fun ProvideRaftImeViewportCoordinator(
    coordinator: RaftImeViewportCoordinator = remember { RaftImeViewportCoordinator() },
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalRaftImeViewportCoordinator provides coordinator) {
        content()
    }
}

/**
 * [PaddingValues] whose bottom padding reads live IME height during `LazyColumn` layout/measure
 * only (never in composition), keeping intermediate keyboard animation frames off the
 * recomposition path while preventing double-counting of [baseBottom].
 */
@Stable
internal class RaftImeAwarePaddingValues(
    private val start: Dp,
    private val top: Dp,
    private val end: Dp,
    private val baseBottom: Dp,
    private val ime: WindowInsets,
    private val hostIme: RaftHostImeInsets?,
    private val density: Density,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        if (layoutDirection == LayoutDirection.Ltr) start else end

    override fun calculateTopPadding(): Dp = top

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        if (layoutDirection == LayoutDirection.Ltr) end else start

    override fun calculateBottomPadding(): Dp {
        val imeBottomDp = with(density) { raftImeBottomPx(ime, hostIme, this).toDp() }
        return imeBottomDp.coerceAtLeast(baseBottom)
    }
}

/**
 * Returns IME-aware [PaddingValues] for a `LazyColumn` and claims IME content-padding ownership
 * from the nearest [LocalRaftImeViewportCoordinator] so enclosing shells keep the `LazyColumn`
 * viewport unshrunk (preventing focused-item eviction on IME open).
 */
@Composable
internal fun rememberRaftImeAwareContentPadding(
    start: Dp = 0.dp,
    top: Dp = 0.dp,
    end: Dp = 0.dp,
    bottom: Dp = 0.dp,
): PaddingValues {
    val coordinator = LocalRaftImeViewportCoordinator.current
    val claimToken = remember { Any() }
    DisposableEffect(coordinator, claimToken) {
        coordinator?.claim(claimToken)
        onDispose { coordinator?.release(claimToken) }
    }
    val ime = WindowInsets.ime
    val hostIme = LocalRaftHostImeInsets.current
    val density = LocalDensity.current
    return remember(start, top, end, bottom, ime, hostIme, density) {
        RaftImeAwarePaddingValues(
            start = start,
            top = top,
            end = end,
            baseBottom = bottom,
            ime = ime,
            hostIme = hostIme,
            density = density,
        )
    }
}
