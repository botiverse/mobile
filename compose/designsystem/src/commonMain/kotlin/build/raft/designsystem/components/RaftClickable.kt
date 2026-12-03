package build.raft.designsystem.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.debugInspectorInfo
import androidx.compose.ui.semantics.Role
import build.raft.designsystem.haptics.RaftHapticRole
import build.raft.designsystem.haptics.play
import build.raft.designsystem.haptics.rememberRaftHaptics
import build.raft.designsystem.theme.RaftTheme

/**
 * The app's one tappable primitive, for app parts no component covers (a disclosure row, a card
 * that opens, a chip, a small text action, a round key over a video). It is
 * [rememberRaftStateOverlay] + [raftStateOverlay] + [raftPointerHover] + `clickable` on one
 * interaction source, with no ambient indication. Don't write a bare `clickable` with an
 * `indication`, or play `LocalHapticFeedback` yourself: CI's `scripts/ci/check_ds_bypass.py`
 * refuses both outside the design system.
 *
 * [shape] is the element's outline, and drives all three of its looks together:
 * - **Press and hover.** Press lays the [surface]'s medium tier (`fill-medium` on paper, at once
 *   and for at least 120ms) in [shape], behind the content and over any fill chained before it;
 *   a mouse or trackpad hover lays [tier]'s hover overlay ([RaftHoverTier.Subtle] for rows and
 *   readable cards, [RaftHoverTier.Medium] for buttons and chips, [RaftHoverTier.Highlight] for
 *   menu and select rows, [RaftHoverTier.None] for no hover). [selected] and [enabled] = false
 *   follow [rememberRaftStateOverlay].
 * - **Clip.** Any shape but [RectangleShape] clips what follows (the overlay, the content), so a
 *   round or rounded element never shows square corners: `raftClickable(shape = CircleShape)`
 *   is a round button. [clipToShape] = false keeps content that must overhang the outline (a
 *   badge over a chip's corner); the press still follows [shape].
 * - **Focus ring.** With the keyboard, `shadow-focus` follows [shape] outside the element; a
 *   [RectangleShape] element (a row touching its container's edges, where an outer ring would
 *   be cut off) gets the 2dp inset outline instead.
 *
 * [surface] = [RaftPressSurface.OnMedia] is for a control over a photo or video, or on a dark
 * media HUD: the press lightens (10% white) instead of laying an ink tier that would vanish.
 *
 * [haptic] plays through [build.raft.designsystem.haptics.RaftHaptics] after [onClick] runs, and
 * [longClickHaptic] after [onLongClick]: both [RaftHapticRole.None] by default, since a plain tap
 * is silent. Give one only where the haptics foundation names the moment (a long press that
 * opens a menu: [RaftHapticRole.LongPress]; Copy: [RaftHapticRole.Success]), and only when the
 * buzz is not already played elsewhere for the same act.
 *
 * Screen readers get [role] (a button by default; `null` leaves the role to a `semantics`
 * block of the caller) and [onClickLabel].
 *
 * Chain it after the fill (`background`, a control surface) and before the padding, where a
 * bare `clickable` would go: it takes no layout room and changes nothing at rest. Its touch
 * target is the element's own box (no widening: use [RaftIconButton], which has a
 * [RaftIconButtonShape.Circle] too, for small icon actions that need the 44dp target).
 *
 * [onLongClick], when set, is the control's long press (a finger's context menu, as a right
 * click is on the web); without it the element takes taps only.
 *
 * Not for gestures that are not a tap on a control: scrims, tap sinks that keep taps off what
 * is under a popup, drags, message rows (their own tap, long press and selection) or hidden
 * shortcuts that show no press (a title's scroll to top). Pass [interactionSource] when the
 * caller reads the same presses (a pressed ink). [pressing] shows the press without a touch on
 * this element: a press the caller tracks itself (a hold gesture on the same control) or a
 * pressed state in a screenshot.
 */
fun Modifier.raftClickable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    shape: Shape = RectangleShape,
    tier: RaftHoverTier = RaftHoverTier.Medium,
    surface: RaftPressSurface = RaftPressSurface.Paper,
    selected: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    onLongClick: (() -> Unit)? = null,
    clipToShape: Boolean = true,
    haptic: RaftHapticRole = RaftHapticRole.None,
    longClickHaptic: RaftHapticRole = RaftHapticRole.None,
    pressing: Boolean = false,
): Modifier =
    composed(
        inspectorInfo =
            debugInspectorInfo {
                name = "raftClickable"
                properties["enabled"] = enabled
                properties["role"] = role
                properties["onClickLabel"] = onClickLabel
                properties["shape"] = shape
                properties["tier"] = tier
                properties["surface"] = surface
                properties["haptic"] = haptic
                properties["pressing"] = pressing
                properties["onClick"] = onClick
            },
    ) {
        val ownSource = remember { MutableInteractionSource() }
        val source = interactionSource ?: ownSource
        val overlay =
            rememberRaftStateOverlay(
                source,
                tier,
                surface = surface,
                enabled = enabled,
                selected = selected,
                pressing = pressing,
            )
        val focused = enabled && raftIsFocusVisible(source)
        val colors = RaftTheme.colors
        val haptics = rememberRaftHaptics()
        val click: () -> Unit = {
            onClick()
            haptics.play(haptic)
        }
        Modifier
            .then(
                when {
                    !focused -> Modifier
                    shape == RectangleShape -> Modifier.raftInsetFocusOutline(true, colors.foreground)
                    else -> Modifier.raftShapeFocusRing(shape, gap = colors.layerCanvas, ink = colors.lineStrong)
                },
            )
            .then(if (clipToShape && shape != RectangleShape) Modifier.clip(shape) else Modifier)
            .raftStateOverlay(overlay, shape)
            .raftPointerHover(source, enabled = enabled)
            .then(
                if (onLongClick == null) {
                    Modifier.clickable(
                        interactionSource = source,
                        indication = null,
                        enabled = enabled,
                        onClickLabel = onClickLabel,
                        role = role,
                        onClick = click,
                    )
                } else {
                    @OptIn(ExperimentalFoundationApi::class)
                    Modifier.combinedClickable(
                        interactionSource = source,
                        indication = null,
                        enabled = enabled,
                        onClickLabel = onClickLabel,
                        role = role,
                        onLongClick = {
                            onLongClick()
                            haptics.play(longClickHaptic)
                        },
                        onClick = click,
                    )
                },
            )
    }

/**
 * `shadow-focus` round any [shape]: a [RaftFocusRing.Gap] band of [gap] then [RaftFocusRing.Width]
 * of [ink], outside the element, each the shape's outline grown by its distance. The radius-based
 * [raftFocusRing] stays for the components that know their radius.
 */
private fun Modifier.raftShapeFocusRing(shape: Shape, gap: Color, ink: Color): Modifier =
    drawBehind {
        val gapPx = RaftFocusRing.Gap.toPx()
        val widthPx = RaftFocusRing.Width.toPx()
        drawShapeBand(shape, outset = gapPx / 2f, width = gapPx, color = gap)
        drawShapeBand(shape, outset = gapPx + widthPx / 2f, width = widthPx, color = ink)
    }

private fun DrawScope.drawShapeBand(shape: Shape, outset: Float, width: Float, color: Color) {
    val grown = Size(size.width + 2 * outset, size.height + 2 * outset)
    val outline = shape.createOutline(grown, layoutDirection, this)
    translate(-outset, -outset) { drawOutline(outline, color, style = Stroke(width)) }
}
