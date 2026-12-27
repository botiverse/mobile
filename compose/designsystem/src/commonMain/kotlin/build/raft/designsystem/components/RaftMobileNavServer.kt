package build.raft.designsystem.components

import build.raft.designsystem.haptics.rememberRaftHaptics
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import build.raft.designsystem.theme.LocalRaftContentColor
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.designsystem.text.LocalRaftTextAutospace
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.text.RaftTextAutospace
import build.raft.designsystem.text.spacedForMeasure
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftOpacity
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiComponentTokens
import build.raft.designsystem.tokens.RaftUiPalette

// raft-ui MobileNav (raft-design #712, design D1a, #proj-raft-ui task #152): the phone bar's
// last tab is the current server and opens the server popover (the "server panel"), not a
// page. A popover (a dialog), not an ARIA menu. Mirrors the raft-ui parts:
// - MobileNavItem                 -> RaftMobileNavItem
// - MobileNavServerPopover        -> RaftMobileNavServerPopover (+ RaftMobileNavServerPopoverState)
// - MobileNavServerItem           -> RaftMobileNavServerPopoverItem
// - MobileNavServerPopoverContent -> RaftMobileNavServerPopoverContent
// - MobileNavServerPopoverList / Group / Row / Destinations / Destination -> Raft-prefixed, same names
// The parts carry no business logic: the server list, the rows and the dot come from the app.

/** raft-ui MobileNav metrics: the phone's edge-to-edge bottom bar (stdrc 2026-10-21). */
object RaftMobileNavDefaults {
    // raft-ui 0.57 MobileNav (artin 2026-11-02: the phone bar follows the web's metrics).
    /**
     * The bar above its bottom padding (`mobile-nav.height`): the 1dp seam, [TopPadding] and a
     * 45dp item (MobileNavItem `pt-1`, the 22dp icon, `gap-[7px]`, the 12dp label line).
     */
    val ContentHeight: Dp = RaftUiComponentTokens.Touch.mobileNavHeight

    /** The bar's bottom padding where nothing is under it (`mobile-nav.inset-bottom-min`). */
    val MinBottomPadding: Dp = RaftUiComponentTokens.Touch.mobileNavInsetBottomMin

    /**
     * The bar's bottom padding over [bottomSafeArea] (the home indicator, Android's navigation
     * bar): the safe area, at least [MinBottomPadding]. raft-ui mobile-nav.mjs pads
     * `max(8px,min(env(safe-area-inset-bottom,0px),34px))`; its 34px cap, which the web keeps
     * against bad PWA and browser reports, is not ported (README › Differences from raft-ui): an
     * iPhone's inset is never past 34, and on Android the app draws under the 3-button navigation
     * bar (48dp), which the tabs must clear.
     */
    fun bottomPadding(bottomSafeArea: Dp): Dp = maxOf(MinBottomPadding, bottomSafeArea)

    /**
     * The whole bar over [bottomSafeArea]: [ContentHeight] + [bottomPadding]. 60dp with nothing
     * under it, 76dp over Android's 24dp gesture handle, 86dp over an iPhone's 34pt home
     * indicator, as on the web.
     */
    fun height(bottomSafeArea: Dp = 0.dp): Dp = ContentHeight + bottomPadding(bottomSafeArea)

    /** From the bar's top seam to the tab pills (`pt-1.5`). */
    val TopPadding: Dp = 6.dp

    /** The bar's own side padding (`px-2`). */
    val SidePadding: Dp = 8.dp

    /** The slot every tab holds: the selected tab fills it with the `selected` sticker. */
    val PillWidth: Dp = 56.dp
    val PillHeight: Dp = 30.dp
    val PillRadius: Dp = 8.dp
    val PillBorder: Dp = 1.5.dp

    /**
     * The least room left each side of the pill in its cell: in a cell narrower than
     * [PillWidth] + 2 x [PillInset] (Android's 6-slot bar on a narrow phone) the pill narrows to
     * the cell less this each side, never under [IconSize]. 4 and 5 tabs on any phone keep 56dp.
     */
    val PillInset: Dp = 2.dp

    /** A tab's icon. */
    val IconSize: Dp = 22.dp

    /** The server tab's avatar: raft-ui draws it at 22px, level with the other tabs' icons. */
    val ServerAvatarSize: Dp = 22.dp

    /** Pill to label. */
    val LabelGap: Dp = 3.dp
    val LabelFontSize = 10.sp
    val LabelLineHeight = 12.sp

    /**
     * The smallest a label shrinks to before it truncates: a long one (ja 「アクティビティ」)
     * steps down from [LabelFontSize] to fit its cell, as raft-ui's 10px label fits it on the web.
     */
    val LabelMinFontSize = 9.sp

    /** The steps a label shrinks by, from [LabelFontSize] to [LabelMinFontSize]. */
    val LabelFontSizeStep = 0.5.sp

    /** A label's side padding in its cell. */
    val LabelPadding: Dp = 2.dp

    /**
     * The attention dot on the pill's top-right corner, from the slot's top-left: raft-ui `Status
     * sm` (8px), the dot on an icon's corner (raft-design #722), centred where the 9px one was.
     */
    val DotOffsetX: Dp = 44.5.dp
    val DotOffsetY: Dp = (-1.5).dp

    /** The wide rail's cell (touch target) and its visual tile. */
    val RailCellSize: Dp = 48.dp
    val RailTileSize: Dp = 40.dp
    val RailServerAvatarSize: Dp = 27.dp

    /** The server tab's hold: raft-ui's long-press menus open after 500ms… */
    const val LongPressMillis: Long = 500L

    /** …and a finger that moves more than 10px first is a scroll, not a hold. */
    val LongPressSlop: Dp = 10.dp

    /** The server popover: 8px from each side of the bar and 8px above it. */
    val ServerPopoverGap: Dp = 8.dp

    /** The server popover is at most this share of the screen tall. */
    const val ServerPopoverMaxHeightFraction: Float = 0.6f

    /**
     * Relaxed server popover height cap when `tab_bar_places_v0` adds the More grid and
     * in-popover Edit navigation bar mode on phone (`BottomBar` anchor; Kirby #415 §7).
     */
    const val ServerPopoverExpandedMaxHeightFraction: Float = 0.78f

    /** The server list while a switch is pending (`opacity-dimmed`). */
    const val ServerPopoverPendingAlpha: Float = RaftOpacity.Dimmed

    /** A server's avatar in a popover row (raft-ui `size-5`). */
    val ServerPopoverAvatarSize: Dp = 20.dp
}

/**
 * raft-ui `MobileNavServerPopover`'s root: whether the server popover is open, and, while a long
 * press that opened it is still held, which row the finger is over. The popover's rows mark
 * themselves with [raftMobileNavServerPopoverTarget]; keys are the app's (a server id, a page).
 */
@Stable
class RaftMobileNavServerPopoverState {
    private val targets = mutableStateMapOf<String, Rect>()

    var open: Boolean by mutableStateOf(false)
        private set

    /** The row under a held long press, or null. */
    var highlightedKey: String? by mutableStateOf(null)
        private set

    /** True from the long press that opened the popover until the finger lifts. */
    var holding: Boolean by mutableStateOf(false)
        private set

    fun show() {
        open = true
    }

    fun dismiss() {
        open = false
        holding = false
        highlightedKey = null
    }

    fun toggle() {
        if (open) dismiss() else show()
    }

    /** A long press opened the popover and is still held. */
    fun beginHold() {
        open = true
        holding = true
        highlightedKey = null
    }

    /** The held finger is at [rootPosition] (root coordinates, pixels). */
    fun moveHold(rootPosition: Offset) {
        if (!holding) return
        val hit = targets.entries.firstOrNull { (_, bounds) -> bounds.contains(rootPosition) }?.key
        if (hit != highlightedKey) highlightedKey = hit
    }

    /**
     * The held finger lifted: the row it was let go over, or null. Either way the popover stays
     * open (raft-ui `stickIfOpen`); picking the row is the caller's.
     */
    fun endHold(): String? {
        val key = highlightedKey.takeIf { holding }
        holding = false
        highlightedKey = null
        return key
    }

    fun register(key: String, boundsInRoot: Rect) {
        if (targets[key] != boundsInRoot) targets[key] = boundsInRoot
    }

    fun unregister(key: String) {
        targets.remove(key)
        if (highlightedKey == key) highlightedKey = null
    }
}

@Composable
fun rememberRaftMobileNavServerPopoverState(): RaftMobileNavServerPopoverState = remember { RaftMobileNavServerPopoverState() }

/**
 * Marks a row of the server popover as a place a held long press can be let go over, under
 * [key]. Use [RaftMobileNavServerPopoverState.highlightedKey] to draw the row highlighted.
 */
@Composable
fun Modifier.raftMobileNavServerPopoverTarget(state: RaftMobileNavServerPopoverState, key: String): Modifier {
    DisposableEffect(state, key) { onDispose { state.unregister(key) } }
    return onGloballyPositioned { state.register(key, it.boundsInRoot()) }
}

/**
 * raft-ui `MobileNavItem`: one tab of the phone bar, a 56x32 slot holding the [icon] and the
 * label 4dp under it. The selected tab fills the slot with the `selected` sticker (2dp ink
 * border, 9dp radius); a press washes it. [attention] puts the attention pixel on the slot's
 * top-right corner; the selected tab never wears it (nav spec §4). [badge] draws over the slot
 * (a count on its top-right corner, placed by the caller). A disabled tab draws its icon and
 * label in `foreground-disabled` and takes no press. Screen readers read the [label].
 *
 * - [showLabel] false: the pill alone, centred in the cell (the 6-slot bar's icon-only row);
 *   screen readers still read the [label] (with the attention and badge descriptions).
 * - [labelFontSize]: the label at this size, not shrunk to fit; one row passes the same size to
 *   every tab ([rememberRaftMobileNavLabelFit]). Unspecified: [RaftMobileNavDefaults.LabelFontSize],
 *   shrinking to [RaftMobileNavDefaults.LabelMinFontSize] when it is too long for the cell.
 *
 * The pill is 56dp wide, narrower only in a cell under 60dp ([RaftMobileNavDefaults.PillInset]);
 * the whole cell takes the press.
 */
@Composable
fun RaftMobileNavItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable (ink: Color) -> Unit,
    modifier: Modifier = Modifier,
    attention: Boolean = false,
    attentionDescription: String? = null,
    enabled: Boolean = true,
    badge: (@Composable BoxScope.() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    showLabel: Boolean = true,
    labelFontSize: TextUnit = TextUnit.Unspecified,
) {
    val source = remember { RaftDirectInteractionSource() }
    val pressed = raftIsPressed(source) && enabled
    val colors = RaftTheme.colors
    val clickModifier =
        if (onLongClick == null) {
            Modifier.clickable(source, indication = null, enabled = enabled, role = Role.Tab, onClick = onClick)
        } else {
            @OptIn(ExperimentalFoundationApi::class)
            Modifier
                .combinedClickable(
                    interactionSource = source,
                    indication = null,
                    enabled = enabled,
                    role = Role.Tab,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                    onClick = onClick,
                )
                .raftSecondaryClick(enabled = enabled, onSecondaryClick = onLongClick)
        }
    Column(
        modifier.raftSlot("mobile-nav-item")
            .then(clickModifier)
            .semantics {
                this.selected = selected
                // No label to read: the tab is named here (the attention and badge descriptions follow).
                if (!showLabel) contentDescription = label
            },
        verticalArrangement = if (showLabel) Arrangement.Top else Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.raftMobileNavPillSize()) {
            RaftMobileNavPill(selected = selected, washed = pressed, modifier = Modifier.fillMaxSize()) {
                icon(
                    when {
                        !enabled -> colors.foregroundDisabled
                        selected -> RaftUiPalette.stickerInk
                        else -> colors.foregroundHint
                    },
                )
            }
            badge?.invoke(this)
            if (attention && !selected) {
                RaftAttentionPixel(attentionDescription, Modifier.align(Alignment.TopStart).raftMobileNavDotOffset())
            }
        }
        if (showLabel) {
            Spacer(Modifier.height(RaftMobileNavDefaults.LabelGap))
            RaftMobileNavLabel(label, selected, enabled = enabled, readable = true, shrinkToFit = true, fontSize = labelFontSize)
        }
    }
}

/**
 * raft-ui `MobileNavServerItem`: the current-server tab. The server's [avatar] (22dp, level
 * with the other tabs' icons) and its [label], truncated. It opens the server popover, not a page, so it
 * is never selected; it shows the `fill-medium` fill while [state] is open. [attention]
 * lights the attention dot on the avatar's top-right corner: only "another server has
 * unread", as on Home's WorkspaceButton (a computer or a feedback reply dots its own
 * destination in the popover instead).
 *
 * - A press toggles the popover.
 * - Holding still for 500ms opens it (a haptic tick); moving more than 10dp first cancels the
 *   hold. Lifting the finger after the hold leaves the popover open, unless it was let go over
 *   a popover row ([raftMobileNavServerPopoverTarget]): then [onHoldRelease] gets that row's key,
 *   so one gesture can switch servers.
 * - [compact]: the wide rail's 48dp cell, the avatar (27dp) on a 40dp tile, no label.
 * - [showLabel] false: the pill alone, centred in the cell (the 6-slot bar's icon-only row).
 * - [labelFontSize]: the name at this size (still cut), so the row keeps one size
 *   ([rememberRaftMobileNavLabelFit]); unspecified: [RaftMobileNavDefaults.LabelFontSize].
 * The pill narrows in a narrow cell as [RaftMobileNavItem]'s does.
 *
 * Screen readers get one button named [contentDescription] ("Current server: Raft HQ"),
 * "collapsed"/"expanded" by [expandedDescription]/[collapsedDescription], and a long-press
 * action named [longPressLabel]. It is focusable, and Enter or Space from a hardware keyboard
 * toggles the popover like a tap; pass [focusRequester] to put focus back on it (returning
 * from a page the panel opened).
 */
@Composable
fun RaftMobileNavServerPopoverItem(
    label: String,
    state: RaftMobileNavServerPopoverState,
    avatar: @Composable (size: Dp) -> Unit,
    modifier: Modifier = Modifier,
    attention: Boolean = false,
    attentionDescription: String? = null,
    contentDescription: String = label,
    longPressLabel: String? = null,
    expandedDescription: String? = null,
    collapsedDescription: String? = null,
    onHoldRelease: (key: String) -> Unit = {},
    compact: Boolean = false,
    focusRequester: FocusRequester? = null,
    showLabel: Boolean = true,
    labelFontSize: TextUnit = TextUnit.Unspecified,
) {
    var pressed by remember { mutableStateOf(false) }
    val washed = pressed || LocalRaftPressedPreview.current
    val haptics = rememberRaftHaptics()
    val currentOnHoldRelease by rememberUpdatedState(onHoldRelease)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val clickSource = remember { RaftDirectInteractionSource() }
    val gesture =
        Modifier
            .onGloballyPositioned { coordinates = it }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            // The design system's click semantics: focusable, Enter / Space / D-pad centre from a
            // hardware keyboard and the screen reader's click all toggle the popover like a tap
            // (sindresorhus on #3509). Touches are the gesture's below: it runs first (it is the
            // inner pointer input) and consumes every touch it acts on or turns down, so this
            // never clicks a second time.
            .clickable(clickSource, indication = null, role = Role.Button) { state.toggle() }
            .pointerInput(state) {
                val slop = RaftMobileNavDefaults.LongPressSlop.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // Wait for the hold: a lift is a press, a move past the slop is not ours.
                    var outcome = HoldOutcome.Cancelled
                    pressed = true
                    // The press ends however the wait does, a cancelled gesture included (the
                    // tab leaving, the state changing): the tab never stays washed.
                    try {
                        withTimeout(RaftMobileNavDefaults.LongPressMillis) {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || change.isConsumed) {
                                    outcome = HoldOutcome.Cancelled
                                    break
                                }
                                if (!change.pressed) {
                                    change.consume()
                                    outcome = HoldOutcome.Tap
                                    break
                                }
                                if ((change.position - down.position).getDistance() > slop) {
                                    // Not a press: consumed so the click below doesn't take it on lift.
                                    change.consume()
                                    outcome = HoldOutcome.Cancelled
                                    break
                                }
                            }
                        }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        // AwaitPointerEventScope's own withTimeout (it shadows kotlinx's here)
                        // throws this, not kotlinx's TimeoutCancellationException.
                        outcome = HoldOutcome.Hold
                    } finally {
                        pressed = false
                    }
                    when (outcome) {
                        HoldOutcome.Tap -> {
                            state.toggle()
                            return@awaitEachGesture
                        }
                        HoldOutcome.Cancelled -> return@awaitEachGesture
                        // A hold while the panel is already open does nothing (Kirby 10-22): its
                        // lift is swallowed so the click below doesn't close the panel.
                        HoldOutcome.Hold ->
                            if (state.open) {
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                                return@awaitEachGesture
                            }
                    }
                    haptics.longPress()
                    state.beginHold()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        coordinates?.takeIf { it.isAttached }?.localToRoot(change.position)?.let(state::moveHold)
                        if (!change.pressed) {
                            state.endHold()?.let(currentOnHoldRelease)
                            return@awaitEachGesture
                        }
                    }
                    state.endHold()
                }
            }
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
                val stateWord = if (state.open) expandedDescription else collapsedDescription
                if (stateWord != null) stateDescription = stateWord
                onLongClick(label = longPressLabel) {
                    if (!state.open) state.show()
                    true
                }
            }
    if (compact) {
        Box(modifier.size(RaftMobileNavDefaults.RailCellSize).then(gesture), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(RaftMobileNavDefaults.RailTileSize)
                    .background(raftMobileNavServerWash(washed, state.open), RoundedCornerShape(RaftRadius.Control)),
                contentAlignment = Alignment.Center,
            ) {
                RaftMobileNavServerAvatar(RaftMobileNavDefaults.RailServerAvatarSize, attention, attentionDescription, RaftTheme.colors.layerFrame, avatar)
            }
        }
        return
    }
    Column(
        modifier.raftSlot("mobile-nav-server-item").then(gesture),
        verticalArrangement = if (showLabel) Arrangement.Top else Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RaftMobileNavPill(selected = false, washed = washed, open = state.open, modifier = Modifier.raftMobileNavPillSize()) {
            RaftMobileNavServerAvatar(
                RaftMobileNavDefaults.ServerAvatarSize,
                attention,
                attentionDescription,
                RaftTheme.colors.layerCard,
                avatar,
            )
        }
        if (showLabel) {
            Spacer(Modifier.height(RaftMobileNavDefaults.LabelGap))
            RaftMobileNavLabel(label, selected = false, fontSize = labelFontSize)
        }
    }
}

private enum class HoldOutcome { Tap, Hold, Cancelled }

/** The avatar with the attention dot on its top-right corner (AvatarBadge `position="top-right"`). */
@Composable
private fun RaftMobileNavServerAvatar(
    size: Dp,
    attention: Boolean,
    attentionDescription: String?,
    cutout: Color,
    avatar: @Composable (size: Dp) -> Unit,
) {
    Box(Modifier.size(size)) {
        Box(Modifier.size(size).clearAndSetSemantics { }, contentAlignment = Alignment.Center) { avatar(size) }
        if (attention) {
            val overhang = RaftAvatarSize.Sm.badgeOverhang
            Box(Modifier.align(Alignment.TopEnd).offset(x = overhang, y = -overhang)) {
                RaftAvatarAttentionLight(RaftAvatarSize.Sm, cutout = cutout, contentDescription = attentionDescription)
            }
        }
    }
}

/**
 * raft-ui `MobileNavServerPopover`: the layer the server popover opens on, over the page area
 * above the bar. While [state] is open it fills its parent and stands [content] (a
 * [RaftMobileNavServerPopoverContent]) 8dp from each side and 8dp above its bottom edge (the
 * bar's top, plus [bottomInset] when a host bar floats over that area). It is at most 60% of
 * [screenHeight] tall (past it only as far as one whole server row in the list needs; see
 * [RaftMobileNavServerPopoverContent]) and stops below [topInset] (the top safe area). Dismissing on a tap
 * outside and on Back is the host's (the app's overlay).
 */
@Composable
fun RaftMobileNavServerPopover(
    state: RaftMobileNavServerPopoverState,
    modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp,
    topInset: Dp = 0.dp,
    screenHeight: Dp? = null,
    alignment: Alignment = Alignment.BottomCenter,
    maxHeightFraction: Float = RaftMobileNavDefaults.ServerPopoverMaxHeightFraction,
    content: @Composable BoxScope.() -> Unit,
) {
    if (!state.open) return
    val gap = RaftMobileNavDefaults.ServerPopoverGap
    BoxWithConstraints(modifier.fillMaxSize()) {
        // raft-ui: max-h-[min(60dvh, available height - safe-area-inset-top)] (or ~78dvh when
        // expanded for `tab_bar_places_v0`).
        val available = maxHeight - topInset - bottomInset - gap * 2
        val cap = minOf((screenHeight ?: maxHeight) * maxHeightFraction.coerceIn(0.1f, 1f), available)
        Box(
            Modifier.fillMaxSize().padding(start = gap, end = gap, top = topInset + gap, bottom = bottomInset + gap),
            contentAlignment = alignment,
        ) {
            // 60% (or caller-provided cap) is the height it keeps to; RaftMobileNavServerPopoverContent
            // goes past it, up to the room there is, only as far as one whole server row needs.
            CompositionLocalProvider(LocalRaftMobileNavServerPopoverCap provides cap.coerceAtLeast(0.dp)) {
                Box(Modifier.heightIn(max = available.coerceAtLeast(0.dp)), content = content)
            }
        }
    }
}

/** The 60% height [RaftMobileNavServerPopover] keeps its content to (null: only the room there is). */
private val LocalRaftMobileNavServerPopoverCap = staticCompositionLocalOf<Dp?> { null }

/**
 * Opens the server list on the current server: once both are placed, scrolls the list at once
 * (no animation) just far enough that the current server's row is whole in view.
 */
private class RaftMobileNavServerListReveal(private val scroll: ScrollState, private val inset: Int) {
    private var viewport: LayoutCoordinates? = null
    private var row: LayoutCoordinates? = null
    private var done = false

    fun viewport(coordinates: LayoutCoordinates) {
        viewport = coordinates
        reveal()
    }

    fun current(coordinates: LayoutCoordinates) {
        row = coordinates
        reveal()
    }

    private fun reveal() {
        if (done) return
        val viewport = viewport?.takeIf { it.isAttached && it.size.height > 0 } ?: return
        val row = row?.takeIf { it.isAttached } ?: return
        done = true
        val top = viewport.localPositionOf(row, Offset.Zero).y
        val bottom = top + row.size.height
        val limit = (viewport.size.height - inset).toFloat()
        val delta =
            when {
                bottom > limit -> bottom - limit
                top < inset -> top - inset
                else -> 0f
            }
        if (delta != 0f) scroll.dispatchRawDelta(delta)
    }
}

private val LocalRaftMobileNavServerListReveal = staticCompositionLocalOf<RaftMobileNavServerListReveal?> { null }

/** Receiver of [RaftMobileNavServerPopoverContent]'s parts, top to bottom. */
@Stable
object RaftMobileNavServerPopoverContentScope

private object RaftMobileNavServerPopoverListId

/**
 * raft-ui `MobileNavServerPopoverContent`: the popover surface (the popover layer:
 * `layer-popover`, container radius, `line-seam` ring, `shadow-float`), as wide as the bar
 * less 8dp each side; a dialog named by [paneTitle] ("Server panel"), not a menu. A column:
 * put a [RaftMobileNavServerPopoverList] first (it takes the room left and scrolls), then,
 * between [RaftMobileNavServerPopoverSeparator]s, a [RaftMobileNavServerPopoverGroup] (the
 * footer actions) and, last and nearest the thumb (stdrc 10-22),
 * [RaftMobileNavServerPopoverDestinations]; those stay in view.
 *
 * By default ([preserveListNaturalHeight] = false), the list never gets less than one whole server
 * row (two lines, the name over the `/slug`): for that row the popover goes past its 60% up to the
 * room there is; when even that does not fit, the parts after the list give way and the whole
 * popover scrolls.
 *
 * When [preserveListNaturalHeight] is true, the list is never compressed by the popover height cap
 * (callers bound a scrollable list with a finite `heightIn(max = ...)` or pass `scrollable = false`
 * for short lists); if the combined popover exceeds the available height below the top safe area,
 * the whole popover scrolls as one piece.
 */
@Composable
fun RaftMobileNavServerPopoverContent(
    modifier: Modifier = Modifier,
    paneTitle: String? = null,
    preserveListNaturalHeight: Boolean = false,
    content: @Composable RaftMobileNavServerPopoverContentScope.() -> Unit,
) {
    val density = LocalDensity.current
    val name = RaftTheme.typography.callout
    val slug = RaftTheme.typography.monoMeta
    // One two-line row (RaftMobileNavServerPopoverRow with a description) plus the list's 4dp padding.
    val rowWithSlug = raftOptionInset(name) * 2 + with(density) { name.lineHeight.toDp() + slug.lineHeight.toDp() }
    val listMin = maxOf(RaftOptionHeight, rowWithSlug) + 8.dp
    val preferred = LocalRaftMobileNavServerPopoverCap.current
    RaftPopoverSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .then(if (paneTitle != null) Modifier.semantics { this.paneTitle = paneTitle } else Modifier),
        width = null,
        contentPadding = PaddingValues(0.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // The 60% the popover keeps to, else the room there is (Infinity: no limit).
            val cap = preferred?.let { minOf(with(density) { it.roundToPx() }, constraints.maxHeight) } ?: constraints.maxHeight
            val scroll = rememberScrollState()
            Layout(
                content = { RaftMobileNavServerPopoverContentScope.content() },
                modifier = Modifier.fillMaxWidth().verticalScroll(scroll),
            ) { measurables, constraints ->
                val width = constraints.maxWidth
                val loose = Constraints(maxWidth = width)
                val list = measurables.firstOrNull { it.layoutId == RaftMobileNavServerPopoverListId }
                val others = measurables.filter { it !== list }.associateWith { it.measure(loose) }
                val rest = others.values.sumOf { it.height }
                val listPlaceable =
                    list?.measure(
                        if (preserveListNaturalHeight || cap == Constraints.Infinity) {
                            loose
                        } else {
                            // The room left, but never less than one whole server row.
                            loose.copy(maxHeight = maxOf(cap - rest, listMin.roundToPx()))
                        },
                    )
                val height = rest + (listPlaceable?.height ?: 0)
                layout(width, height) {
                    var y = 0
                    measurables.forEach { measurable ->
                        val placeable = if (measurable === list) listPlaceable!! else others.getValue(measurable)
                        placeable.placeRelative(0, y)
                        y += placeable.height
                    }
                }
            }
        }
    }
}

/**
 * raft-ui `MobileNavServerPopoverList`: the server list; takes the room left and scrolls (4dp
 * padding), never less than one whole server row ([RaftMobileNavServerPopoverContent]). The
 * list opens on the current server: scrolled at once just far enough that its row is whole. With a [reorderState] its rows
 * can be held and dragged into a new order (give each server row [raftReorderableItem]); a
 * lifted row near the list's edge scrolls it. While [enabled] is false (a server switch is
 * pending; web ServerSwitcherMenu `hostedSwitchPending`) the list sits at 60% — pass
 * `enabled = false` to its rows too, so they take no tap or drag.
 *
 * Pass [scrollable] = false for short server lists (1–5 servers on phone) that follow their exact
 * natural row height without internal scrolling so the outer popover can scroll as one piece if
 * the viewport is tight.
 */
@Composable
fun RaftMobileNavServerPopoverContentScope.RaftMobileNavServerPopoverList(
    modifier: Modifier = Modifier,
    reorderState: RaftReorderState? = null,
    enabled: Boolean = true,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!scrollable) {
        Column(
            modifier
                .layoutId(RaftMobileNavServerPopoverListId)
                .fillMaxWidth()
                .alpha(if (enabled) 1f else RaftMobileNavDefaults.ServerPopoverPendingAlpha)
                .padding(4.dp),
            content = content,
        )
        return
    }
    val scroll = rememberScrollState()
    val inset = with(LocalDensity.current) { 4.dp.roundToPx() }
    val reveal = remember(scroll, inset) { RaftMobileNavServerListReveal(scroll, inset) }
    CompositionLocalProvider(LocalRaftMobileNavServerListReveal provides reveal) {
        Column(
            modifier
                .layoutId(RaftMobileNavServerPopoverListId)
                .fillMaxWidth()
                .alpha(if (enabled) 1f else RaftMobileNavDefaults.ServerPopoverPendingAlpha)
                .onGloballyPositioned(reveal::viewport)
                .then(if (reorderState != null) Modifier.raftReorderableViewport(reorderState, scroll) else Modifier)
                .verticalScroll(scroll)
                .padding(4.dp),
            content = content,
        )
    }
}

/** raft-ui `MobileNavServerPopoverGroup`: rows that always stay in view (the footer), 4dp padding. */
@Composable
fun RaftMobileNavServerPopoverGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(4.dp), content = content)
}

/** raft-ui `PopoverSeparator` between the popover's parts: a `line-hairline` rule across it. */
@Composable
fun RaftMobileNavServerPopoverSeparator() {
    Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(RaftTheme.colors.lineHairline))
}

/**
 * raft-ui `MobileNavServerPopoverRow`: one line at the option height of every popup list (the
 * token [RaftMenuItem] uses; 36dp today — it follows if the rule for touch options changes):
 * an optional [leading] (a 20dp avatar or a 16dp icon), the [label] (one line, cut), an
 * optional [description] under it (the server's `/slug`, small muted mono; artin / Kirby
 * 10-22; raft-ui `MobileNavServerPopoverRowDescription` — the second line adds its height), then [trailing] (a check, a count). [current] sets the label bold and marks the row selected.
 * `brand-soft` while pressed or hovered by a mouse / trackpad, or while a held long press from
 * the tab is over it ([key]).
 */
@Composable
fun RaftMobileNavServerPopoverRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    current: Boolean = false,
    state: RaftMobileNavServerPopoverState? = null,
    key: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    description: String? = null,
    enabled: Boolean = true,
) {
    val colors = RaftTheme.colors
    val source = remember { RaftDirectInteractionSource() }
    val held = enabled && state != null && key != null && state.highlightedKey == key
    // `hover:bg-brand-soft`, and while pressed or held over.
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Highlight, enabled = enabled, highlighted = held)
    val style = RaftTheme.typography.callout.copy(fontWeight = if (current) FontWeight.Bold else FontWeight.Medium)
    // In the server list, the current server's row is the one the list opens on.
    val reveal = if (current) LocalRaftMobileNavServerListReveal.current else null
    Row(
        modifier
            .then(if (reveal != null) Modifier.onGloballyPositioned(reveal::current) else Modifier)
            .fillMaxWidth()
            .heightIn(min = RaftOptionHeight)
            .then(if (state != null && key != null) Modifier.raftMobileNavServerPopoverTarget(state, key) else Modifier)
            .raftStateOverlay(overlay, RaftRadius.Chip)
            .raftPointerHover(source)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (current) this.selected = true }
            // raft-ui `py-option-inset`: a second line adds its own height and nothing else.
            .padding(horizontal = 10.dp, vertical = raftOptionInset(style)),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            CompositionLocalProvider(LocalRaftContentColor provides colors.foregroundMuted) {
                Box(Modifier.clearAndSetSemantics { }, contentAlignment = Alignment.Center) { leading() }
            }
        }
        Column(Modifier.weight(1f)) {
            RaftText(
                label,
                style = style,
                color = colors.foreground,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (description != null) {
                RaftText(
                    description,
                    style = RaftTheme.typography.monoMeta,
                    color = colors.foregroundHint,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Receiver of [RaftMobileNavServerPopoverDestinations]' content: the cells it lays out. */
@Stable
object RaftMobileNavServerPopoverDestinationsScope

/** raft-ui `DESTINATIONS_IN_ONE_ROW`: past this many pages, the row becomes 3 columns. */
const val RaftMobileNavServerPopoverDestinationsInOneRow = 4

/** raft-ui `data-layout="grid"`: the column count for [count] destinations (one row up to 4). */
fun raftMobileNavServerPopoverDestinationColumns(count: Int): Int =
    if (count > RaftMobileNavServerPopoverDestinationsInOneRow) 3 else count.coerceAtLeast(1)

/**
 * raft-ui `MobileNavServerPopoverDestinations` (raft-design #1037): the server's own pages in
 * equal cells (4dp gap and padding). Up to 4 sit side by side in one row; more than 4 take 3
 * columns, rows of 3 with the last row starting at the start edge, each cell as tall as in one
 * row, so every label keeps a third of the popover and stays whole ("Computadoras" at 360dp).
 */
@Composable
fun RaftMobileNavServerPopoverDestinations(
    modifier: Modifier = Modifier,
    columns: Int? = null,
    content: @Composable RaftMobileNavServerPopoverDestinationsScope.() -> Unit,
) {
    Layout(
        content = { RaftMobileNavServerPopoverDestinationsScope.content() },
        modifier = modifier.fillMaxWidth().padding(4.dp),
    ) { measurables, constraints ->
        if (measurables.isEmpty()) return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        val gap = 4.dp.roundToPx()
        val resolvedColumns = columns?.coerceAtLeast(1) ?: raftMobileNavServerPopoverDestinationColumns(measurables.size)
        val width = constraints.maxWidth
        val free = (width - gap * (resolvedColumns - 1)).coerceAtLeast(0)
        // Equal cells; a leftover pixel goes to the first columns, as a Row's weights give it.
        val widths = List(resolvedColumns) { free / resolvedColumns + if (it < free % resolvedColumns) 1 else 0 }
        val lefts = widths.runningFold(0) { left, cell -> left + cell + gap }
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(Constraints.fixedWidth(widths[index % resolvedColumns]))
        }
        val rows = placeables.chunked(resolvedColumns)
        val rowHeights = rows.map { row -> row.maxOf { it.height } }
        val height = (rowHeights.sum() + gap * (rows.size - 1)).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            var top = 0
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { c, placeable -> placeable.placeRelative(lefts[c], top) }
                top += rowHeights[r] + gap
            }
        }
    }
}

/**
 * raft-ui `MobileNavServerPopoverDestination`: one of the server's pages, a 20dp [icon] over
 * a short `text-footnote` [label] (cut), chip radius, `brand-soft` while pressed or while a
 * held long press is over it. [attention] puts the attention dot at the icon's top-right
 * (what needs the person on that page: a computer, a feedback reply; never on the tab's
 * avatar), read as [attentionDescription].
 */
@Composable
fun RaftMobileNavServerPopoverDestinationsScope.RaftMobileNavServerPopoverDestination(
    label: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    attention: Boolean = false,
    attentionDescription: String? = null,
    state: RaftMobileNavServerPopoverState? = null,
    key: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    val colors = RaftTheme.colors
    val source = remember { RaftDirectInteractionSource() }
    val held = state != null && key != null && state.highlightedKey == key
    // `hover:bg-brand-soft`, and while pressed or held over.
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Highlight, highlighted = held)
    val clickModifier =
        if (onLongClick == null) {
            Modifier.clickable(source, indication = null, role = Role.Button, onClick = onClick)
        } else {
            @OptIn(ExperimentalFoundationApi::class)
            Modifier
                .combinedClickable(
                    interactionSource = source,
                    indication = null,
                    role = Role.Button,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                    onClick = onClick,
                )
                .raftSecondaryClick(onSecondaryClick = onLongClick)
        }
    Box(
        modifier
            .then(if (state != null && key != null) Modifier.raftMobileNavServerPopoverTarget(state, key) else Modifier)
            .raftStateOverlay(overlay, RaftRadius.Chip)
            .raftPointerHover(source)
            .then(clickModifier)
            .semantics(mergeDescendants = true) {
                contentDescription = if (attention && attentionDescription != null) "$label, $attentionDescription" else label
            }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CompositionLocalProvider(LocalRaftContentColor provides colors.foregroundMuted) {
                Box(Modifier.size(20.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) { icon() }
            }
            Spacer(Modifier.height(4.dp))
            RaftText(
                label,
                Modifier.clearAndSetSemantics { },
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                color = colors.foreground,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (attention) {
            // raft-ui: the Status dot at top-1, left-[calc(50%+6px)].
            RaftAttentionPixel(null, Modifier.align(Alignment.TopCenter).offset(x = 6.dp + RaftStatusSize.Sm.edge / 2, y = (-4).dp))
        }
    }
}

/**
 * The tab's pill, [RaftMobileNavDefaults.PillWidth] x [RaftMobileNavDefaults.PillHeight]: in a
 * cell under 56dp + 2 x [RaftMobileNavDefaults.PillInset] it is the cell less the inset each side,
 * never under the icon. A layout modifier, not BoxWithConstraints: RaftMenu measures intrinsics.
 */
private fun Modifier.raftMobileNavPillSize(): Modifier =
    layout { measurable, constraints ->
        val full = RaftMobileNavDefaults.PillWidth.roundToPx()
        val width =
            if (constraints.hasBoundedWidth) {
                (constraints.maxWidth - RaftMobileNavDefaults.PillInset.roundToPx() * 2)
                    .coerceIn(RaftMobileNavDefaults.IconSize.roundToPx(), full)
            } else {
                full
            }
        val height = constraints.constrainHeight(RaftMobileNavDefaults.PillHeight.roundToPx())
        val placeable = measurable.measure(Constraints.fixed(width, height))
        layout(width, height) { placeable.placeRelative(0, 0) }
    }

/**
 * The attention dot at [RaftMobileNavDefaults.DotOffsetX]/[RaftMobileNavDefaults.DotOffsetY] on
 * a 56dp pill, kept as far from the pill's end when it narrows; in a 56dp pill exactly where
 * `offset(DotOffsetX, DotOffsetY)` puts it.
 */
private fun Modifier.raftMobileNavDotOffset(): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val narrowedBy = if (constraints.hasBoundedWidth) RaftMobileNavDefaults.PillWidth.roundToPx() - constraints.maxWidth else 0
        layout(placeable.width, placeable.height) {
            placeable.placeRelative(
                RaftMobileNavDefaults.DotOffsetX.roundToPx() - narrowedBy.coerceAtLeast(0),
                RaftMobileNavDefaults.DotOffsetY.roundToPx(),
            )
        }
    }

/** The tab's pill: the `selected` sticker when [selected], the press wash when [washed]. */
@Composable
private fun RaftMobileNavPill(
    selected: Boolean,
    washed: Boolean,
    open: Boolean = false,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftMobileNavDefaults.PillRadius)
    val edge = colors.stickerEdge
    Box(
        modifier
            .then(
                if (selected) {
                    Modifier
                        .drawBehind {
                            // The die-cut ring outside the sticker: transparent in light, paper in dark.
                            if (edge.alpha > 0f) {
                                val w = RaftStroke.Control.toPx()
                                drawRoundRect(
                                    color = edge,
                                    topLeft = Offset(-w / 2f, -w / 2f),
                                    size = Size(size.width + w, size.height + w),
                                    cornerRadius = CornerRadius(RaftMobileNavDefaults.PillRadius.toPx() + w / 2f),
                                    style = Stroke(w),
                                )
                            }
                        }
                        .background(RaftUiPalette.selected, shape)
                        .border(RaftMobileNavDefaults.PillBorder, RaftUiPalette.stickerInk, shape)
                } else {
                    Modifier
                },
            )
            .then(
                when {
                    washed -> Modifier.background(if (selected) RaftUiPalette.stickerMedium else colors.fillMedium, shape)
                    // raft-ui `data-popup-open:before:bg-fill-medium`: the tab keeps a fill while its popover is open.
                    open -> Modifier.background(colors.fillMedium, shape)
                    else -> Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun raftMobileNavServerWash(pressed: Boolean, open: Boolean): Color =
    when {
        pressed -> RaftTheme.colors.fillMedium
        open -> RaftTheme.colors.fillMedium
        else -> Color.Transparent
    }

/**
 * How a row of phone tabs shows its labels (Kirby, Android's 6-slot bar): every label at one
 * [Text.fontSize], or none ([IconOnly]). From [rememberRaftMobileNavLabelFit]; pass [showLabel]
 * and [labelFontSize] to every tab of the row.
 */
@Immutable
sealed interface RaftMobileNavLabelFit {
    /** The row's labels at [fontSize] (from [RaftMobileNavDefaults.LabelMinFontSize] to [RaftMobileNavDefaults.LabelFontSize]). */
    data class Text(val fontSize: TextUnit) : RaftMobileNavLabelFit

    /** Even at [RaftMobileNavDefaults.LabelMinFontSize] the longest label does not fit: no labels. */
    data object IconOnly : RaftMobileNavLabelFit

    /** The tabs' `showLabel`. */
    val showLabel: Boolean get() = this is Text

    /** The tabs' `labelFontSize` (unspecified when [IconOnly]). */
    val labelFontSize: TextUnit get() = (this as? Text)?.fontSize ?: TextUnit.Unspecified
}

/**
 * The one label size for a whole row of phone tabs whose cells are [cellWidth] wide (Kirby):
 * the largest of [RaftMobileNavDefaults.LabelFontSize] down to
 * [RaftMobileNavDefaults.LabelMinFontSize] in [RaftMobileNavDefaults.LabelFontSizeStep] steps (the
 * steps a lone label shrinks by) at which the longest of [labels] fits its cell, or
 * [RaftMobileNavLabelFit.IconOnly] when not even the smallest fits. Never one size per tab and
 * never one label dropped: pass the result to every tab of the row.
 *
 * Measured as the label draws (its style, one line, 2dp each side, the font-scale rule), each
 * label bold, as when selected, so that selecting a tab never changes the row. Pass the
 * places' names; the server tab's name is cut as it always is, so leave it out and give it the
 * row's size.
 */
@Composable
fun rememberRaftMobileNavLabelFit(labels: List<String>, cellWidth: Dp): RaftMobileNavLabelFit {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val base = RaftTheme.typography.label
    // The labels draw with RaftText, so they are measured with their CJK/Latin gaps too.
    val autospace = LocalRaftTextAutospace.current
    return remember(labels, cellWidth, density, base, measurer, autospace) {
        raftMobileNavLabelFit(measurer, labels, cellWidth, density, base, autospace)
    }
}

/** [rememberRaftMobileNavLabelFit]'s measure, for tests: [base] is `RaftTheme.typography.label`. */
internal fun raftMobileNavLabelFit(
    measurer: TextMeasurer,
    labels: List<String>,
    cellWidth: Dp,
    density: Density,
    base: TextStyle,
    autospace: RaftTextAutospace? = null,
): RaftMobileNavLabelFit {
    if (labels.isEmpty() || !cellWidth.isSpecified) return RaftMobileNavLabelFit.Text(RaftMobileNavDefaults.LabelFontSize)
    val available =
        with(density) { cellWidth.toPx().toInt() - RaftMobileNavDefaults.LabelPadding.roundToPx() * 2 }
    if (available <= 0) return RaftMobileNavLabelFit.IconOnly
    val fontScale = raftMobileNavLabelFontScale(density)
    val max = RaftMobileNavDefaults.LabelFontSize.value
    val min = RaftMobileNavDefaults.LabelMinFontSize.value
    val step = RaftMobileNavDefaults.LabelFontSizeStep.value
    val steps = ((max - min) / step).toInt()
    for (i in 0..steps) {
        val size = (max - step * i).sp
        val style = raftMobileNavLabelStyle(base, selected = true, fontSize = size, fontScale = fontScale)
        val fits =
            labels.all { label ->
                measurer
                    .measure(autospace.spacedForMeasure(label, style), style, overflow = TextOverflow.Clip, softWrap = false, maxLines = 1, density = density)
                    .size.width <= available
            }
        if (fits) return RaftMobileNavLabelFit.Text(size)
    }
    return RaftMobileNavLabelFit.IconOnly
}

/**
 * The label's font scale: sized to the bar's fixed geometry, like a native tab bar it does not
 * grow with the system font size (it would run out of the bar); the sizes are divided by this.
 */
private fun raftMobileNavLabelFontScale(density: Density): Float = density.fontScale.coerceAtLeast(1f)

/** `text-label` at [fontSize] on the 12sp line, both divided by [fontScale]; bold when [selected]. */
private fun raftMobileNavLabelStyle(base: TextStyle, selected: Boolean, fontSize: TextUnit, fontScale: Float): TextStyle =
    base.copy(
        fontSize = fontSize / fontScale,
        lineHeight = RaftMobileNavDefaults.LabelLineHeight / fontScale,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
    )

/**
 * A tab label: `text-label` at 10/12, bold when selected; it keeps its size at any font scale.
 * At a given [fontSize] (the row's, [rememberRaftMobileNavLabelFit]) it stays at that size and
 * truncates. Otherwise at [RaftMobileNavDefaults.LabelFontSize]: with [shrinkToFit] (a tab's own
 * name, not a server's) a label too long for its cell shrinks in 0.5sp steps down to 9sp, then
 * truncates; without it, it truncates.
 */
@Composable
private fun RaftMobileNavLabel(
    text: String,
    selected: Boolean,
    enabled: Boolean = true,
    readable: Boolean = false,
    shrinkToFit: Boolean = false,
    fontSize: TextUnit = TextUnit.Unspecified,
) {
    // Sized to the bar's fixed 58dp geometry: like a native tab bar it does not grow with the
    // system font size (it would run out of the bar).
    val density = LocalDensity.current
    val fontScale = raftMobileNavLabelFontScale(density)
    val fixed = fontSize.isSpecified
    val lineBox = with(density) { (RaftMobileNavDefaults.LabelLineHeight / fontScale).toDp() }
    RaftText(
        text = text,
        // The server tab names itself (its contentDescription); a plain tab is read by its label.
        // The label takes the spec's 14dp line in the bar and centres its own text box on it,
        // overflowing it like a CSS line box (artin 10-29). A CJK label's line is taller than
        // 14sp whatever lineHeight says: Android sizes it from the CJK fallback font's
        // ascent/descent (~1.45em, 16.7dp at 11.5sp). Squeezed into 14dp the text node clips to
        // its bounds and cut the strokes under the baseline (主页 动态 任务 搜索).
        modifier =
            Modifier
                .raftSlot("mobile-nav-item-label")
                .then(if (readable) Modifier else Modifier.clearAndSetSemantics { })
                .height(lineBox)
                .wrapContentHeight(Alignment.CenterVertically, unbounded = true)
                .padding(horizontal = RaftMobileNavDefaults.LabelPadding),
        style =
            raftMobileNavLabelStyle(
                RaftTheme.typography.label,
                selected = selected,
                fontSize = if (fixed) fontSize else RaftMobileNavDefaults.LabelFontSize,
                fontScale = fontScale,
            ),
        color =
            when {
                !enabled -> RaftTheme.colors.foregroundDisabled
                selected -> RaftTheme.colors.foreground
                else -> RaftTheme.colors.foregroundHint
            },
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        autoSize =
            if (!shrinkToFit || fixed) {
                null
            } else {
                TextAutoSize.StepBased(
                    minFontSize = RaftMobileNavDefaults.LabelMinFontSize / fontScale,
                    maxFontSize = RaftMobileNavDefaults.LabelFontSize / fontScale,
                    stepSize = RaftMobileNavDefaults.LabelFontSizeStep / fontScale,
                )
            },
    )
}

/** The attention dot on an icon's corner (raft-ui `Status sm`): an 8dp `attention` square with the ink edge. */
@Composable
private fun RaftAttentionPixel(contentDescription: String?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(RaftRadius.Xs)
    Box(
        modifier
            .size(RaftStatusSize.Sm.edge)
            .background(RaftUiPalette.attention, shape)
            .border(RaftStroke.Control, RaftUiPalette.stickerInk, shape)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics {
                        this.contentDescription = contentDescription
                        role = Role.Image
                    }
                } else {
                    Modifier
                },
            ),
    )
}
