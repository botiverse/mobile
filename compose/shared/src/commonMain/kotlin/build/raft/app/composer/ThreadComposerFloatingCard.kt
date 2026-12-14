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
 * What else floats on the composer's top edge, over the end of the message list (artin,
 * #proj-mobile:7ebe2479, slock#19076 / raft-design#1671: prompts above the composer float, they
 * take no layout). From bottom to top: composer → bottom status line → floating mention card →
 * bottom jump controls ("Back to bottom") / toasts.
 *
 * One per conversation page, shared by the list and its composer ([LocalThreadComposerFloatStack],
 * provided by ThreadRouteScaffold). Whatever bottom status line floats at the list's end
 * (status chips, failed turn, typing, or worker line) sets [occupiedAboveComposer] to how far
 * above the composer frame's top edge it reaches, and back to 0 when it goes; the mention prompt
 * card ([ThreadComposerFloatingCard]) stacks [ThreadComposerFloatingCardGap] above it and records
 * [mentionCardHeight], so bottom jump controls clear the whole stack via [jumpControlsBottomInset].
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
     * bottom", "Select to here", "Next unread thread") stay above the entire float stack
     * (bottom status line + floating mention card).
     */
    val jumpControlsBottomInset: Dp
        get() =
            if (mentionCardHeight > 0.dp) {
                (occupiedAboveComposer + ThreadComposerFloatingCardGap + mentionCardHeight - dockTopPadding)
                    .coerceAtLeast(0.dp)
            } else {
                (occupiedAboveComposer - dockTopPadding).coerceAtLeast(0.dp)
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
 * no height of its own, pinned [ThreadComposerFloatingCardGap] above the composer's top edge (and
 * above anything else floating there, [ThreadComposerFloatStack]), so it rides the composer when the
 * keyboard opens or closes. A soft shadow on its top separates it from the messages under it.
 * [onHeightChanged] reports its height (px), so the otter can lie on it.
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
                        (ThreadComposerFloatingCardGap + (floatStack?.occupiedAboveComposer ?: 0.dp)).roundToPx()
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
