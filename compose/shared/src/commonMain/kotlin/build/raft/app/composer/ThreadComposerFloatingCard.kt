package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.designsystem.components.raftToastAvoid

/**
 * What floats on the composer's top edge, over the end of the message list (artin,
 * #proj-mobile:7ebe2479, #proj-mobile:#665, slock#19076 / raft-design#1671):
 * - The bottom status row (status chips, failed turn, typing, or worker line) floats at the list's
 *   end and reserves Option A list bottom clearance via [build.raft.app.thread.threadListEndLine].
 * - The floating mention prompt card ([ThreadComposerFloatingCard]) is a pure floating overlay
 *   pinned directly [ThreadComposerFloatingCardGap] above the composer frame. When shown, it covers
 *   the bottom status row (which is suppressed so only the mention card is visible) and floats over
 *   the last message without adding any list bottom clearance; dismissing it restores the status row
 *   immediately in its Option A slot.
 * - Bottom jump controls ("Back to bottom", etc.) and toasts stay above whichever is taller
 *   (status row or floating mention card) via [jumpControlsBottomInset].
 *
 * One per conversation page, shared by the list and its composer ([LocalThreadComposerFloatStack],
 * provided by ThreadRouteScaffold).
 */
@Stable
internal class ThreadComposerFloatStack {
    var occupiedAboveComposer: Dp by mutableStateOf(0.dp)
    internal var bottomLineOwner: Any? = null

    /** Height of the floating mention prompt card above the composer (`0.dp` when absent). */
    var mentionCardHeight: Dp by mutableStateOf(0.dp)
    internal var mentionCardOwner: Any? = null

    /**
     * Top padding inside [build.raft.app.thread.ThreadComposerDock] between the message list's
     * bottom edge and the composer frame's top edge (`8.dp` at rest, `12.dp` when expanded).
     */
    var dockTopPadding: Dp by mutableStateOf(0.dp)

    /**
     * Live keyboard lift reader supplied by [build.raft.app.thread.ThreadComposerDock] so
     * [ThreadComposerFloatingCard]'s [raftToastAvoid] stays in first-frame keyboard lockstep with
     * the composer dock.
     */
    internal var composerKeyboardLiftPx: () -> Float = { 0f }

    /**
     * Bottom clearance above the message list's bottom edge so bottom jump controls ("Back to
     * bottom", "Select to here", "Next unread thread") stay above whichever floats taller above
     * the composer (the bottom status row or the floating mention card, since the mention card
     * starts directly above the composer and covers the status row rather than stacking on it).
     */
    val jumpControlsBottomInset: Dp
        get() {
            val statusClearance = (occupiedAboveComposer - dockTopPadding).coerceAtLeast(0.dp)
            val cardClearance =
                if (mentionCardHeight > 0.dp) {
                    (ThreadComposerFloatingCardGap + mentionCardHeight - dockTopPadding).coerceAtLeast(0.dp)
                } else {
                    0.dp
                }
            return maxOf(statusClearance, cardClearance)
        }
}

internal val LocalThreadComposerFloatStack = staticCompositionLocalOf<ThreadComposerFloatStack?> { null }

/**
 * Whether the mention prompt card floats above the composer (default) or is stacked above the
 * frame inside it, taking room. The standalone composer page (visual fixtures, no list above it)
 * keeps it inside.
 */
internal val LocalThreadComposerMentionCardFloats = staticCompositionLocalOf { true }

/** The gap between the floating card and the composer under it (as when it was stacked inside). */
internal val ThreadComposerFloatingCardGap = 6.dp

internal const val ThreadComposerFloatingMentionCardTestTag = "thread-composer-floating-mention-card"

/**
 * Lays [content] out at its own height but takes none: it is placed with its bottom [liftPx] above
 * this element's top, so it lies over whatever is above (the message list) and never moves it.
 * Nothing on the way up clips, so it is drawn, hit and read by screen readers there (as the
 * assistant's otter on the frame's edge).
 */
internal fun Modifier.threadComposerFloatAbove(liftPx: () -> Int): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        layout(constraints.constrainWidth(placeable.width), constraints.constrainHeight(0)) {
            placeable.place(0, -placeable.height - liftPx())
        }
    }

/**
 * A prompt card above the composer (the "@X isn't in #channel · Add / Ignore" card): floating, with
 * no height of its own, pinned directly [ThreadComposerFloatingCardGap] above the composer's top
 * edge (covering any active bottom status row rather than stacking on top of it), so it rides the
 * composer when the keyboard opens or closes without shifting the list. A soft shadow on its top
 * separates it from the messages under it. [onHeightChanged] reports its height (px), so the otter
 * can lie on it.
 */
@Composable
internal fun ThreadComposerFloatingCard(
    onHeightChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val floatStack = LocalThreadComposerFloatStack.current
    val owner = remember { Any() }
    DisposableEffect(floatStack, owner) {
        onDispose {
            if (floatStack != null && floatStack.mentionCardOwner === owner) {
                floatStack.mentionCardOwner = null
                floatStack.mentionCardHeight = 0.dp
            }
        }
    }
    val shape = RoundedCornerShape(RaftAppRadius.Container)
    val shadowColor = RaftColor.OverlayShadow.let { it.copy(alpha = it.alpha * 0.5f) }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .zIndex(1f)
                .threadComposerFloatAbove {
                    with(density) {
                        ThreadComposerFloatingCardGap.roundToPx()
                    }
                }
                // Taps on it belong to the composer: they keep its focus and keyboard.
                .retainInputFocusForInteractions()
                .testTag(ThreadComposerFloatingMentionCardTestTag)
                // Keep window toasts above the floating mention card (slock#19076, raft-design#1671).
                .raftToastAvoid(
                    keyboardPx = { floatStack?.composerKeyboardLiftPx?.invoke() ?: 0f },
                )
                .onSizeChanged { size ->
                    onHeightChanged(size.height)
                    if (floatStack != null) {
                        floatStack.mentionCardOwner = owner
                        floatStack.mentionCardHeight = with(density) { size.height.toDp() }
                    }
                }
                .dropShadow(
                    shape = shape,
                    shadow =
                        Shadow(
                            radius = 16.dp,
                            color = shadowColor,
                            spread = (-2).dp,
                            offset = DpOffset(0.dp, (-4).dp),
                        ),
                )
    ) {
        content()
    }
}
