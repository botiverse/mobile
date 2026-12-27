package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import kotlin.math.ceil

/** Where a [RaftListRowGroupItem] sits in its group: which corners and edges it draws. */
internal enum class RaftListRowPosition {
    Single,
    First,
    Middle,
    Last,
}

internal fun raftListRowPosition(index: Int, count: Int): RaftListRowPosition =
    when {
        count <= 1 -> RaftListRowPosition.Single
        index <= 0 -> RaftListRowPosition.First
        index >= count - 1 -> RaftListRowPosition.Last
        else -> RaftListRowPosition.Middle
    }

private val GroupItemOuterSingleShape = RoundedCornerShape(RaftRadius.Container)
private val GroupItemOuterFirstShape =
    RoundedCornerShape(
        topStart = RaftRadius.Container,
        topEnd = RaftRadius.Container,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )
private val GroupItemOuterLastShape =
    RoundedCornerShape(
        topStart = 0.dp,
        topEnd = 0.dp,
        bottomStart = RaftRadius.Container,
        bottomEnd = RaftRadius.Container,
    )

private val GroupItemInnerRadius = RaftRadius.Container - RaftStroke.Hairline
private val GroupItemInnerSingleShape = RoundedCornerShape(GroupItemInnerRadius)
private val GroupItemInnerFirstShape =
    RoundedCornerShape(
        topStart = GroupItemInnerRadius,
        topEnd = GroupItemInnerRadius,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )
private val GroupItemInnerLastShape =
    RoundedCornerShape(
        topStart = 0.dp,
        topEnd = 0.dp,
        bottomStart = GroupItemInnerRadius,
        bottomEnd = GroupItemInnerRadius,
    )

/**
 * One row of a [RaftListRowGroup] in a `LazyColumn`: the item at [index] of [count] draws its part
 * of the group's card (`layer-card` fill, 1dp `line-hairline` border, container corners on the
 * first and last items), so consecutive items read as one card and a long list is never composed
 * whole. Put a [RaftListRow] in it, with `divider = index > 0`, and no space between the items.
 * Provides `layer-card` as [LocalRaftSurfaceColor], as the group does.
 */
@Composable
fun RaftListRowGroupItem(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val position = raftListRowPosition(index, count)
    val colors = RaftTheme.colors
    val outerShape =
        when (position) {
            RaftListRowPosition.Single -> GroupItemOuterSingleShape
            RaftListRowPosition.First -> GroupItemOuterFirstShape
            RaftListRowPosition.Middle -> RectangleShape
            RaftListRowPosition.Last -> GroupItemOuterLastShape
        }
    val innerClipShape =
        when (position) {
            RaftListRowPosition.Single -> GroupItemInnerSingleShape
            RaftListRowPosition.First -> GroupItemInnerFirstShape
            RaftListRowPosition.Middle -> null
            RaftListRowPosition.Last -> GroupItemInnerLastShape
        }
    val borderModifier =
        if (position == RaftListRowPosition.Single) {
            Modifier.border(RaftStroke.Hairline, colors.lineHairline, outerShape)
        } else {
            Modifier.drawWithContent {
                drawContent()
                drawRaftListRowGroupItemBorder(
                    position = position,
                    borderColor = colors.lineHairline,
                    strokeWidth = RaftStroke.Hairline,
                    cornerRadius = RaftRadius.Container,
                )
            }
        }
    CompositionLocalProvider(LocalRaftSurfaceColor provides colors.layerCard) {
        Box(
            modifier =
                modifier
                    .fillMaxWidth()
                    .raftSafeAreaHorizontalPadding()
                    .clip(outerShape)
                    .background(colors.layerCard, outerShape)
                    .then(borderModifier)
                    .padding(
                        start = RaftStroke.Hairline,
                        top =
                            if (position == RaftListRowPosition.Single || position == RaftListRowPosition.First) {
                                RaftStroke.Hairline
                            } else {
                                0.dp
                            },
                        end = RaftStroke.Hairline,
                        bottom =
                            if (position == RaftListRowPosition.Single || position == RaftListRowPosition.Last) {
                                RaftStroke.Hairline
                            } else {
                                0.dp
                            },
                    )
                    .then(if (innerClipShape != null) Modifier.clip(innerClipShape) else Modifier),
        ) {
            content()
        }
    }
}

private fun DrawScope.drawRaftListRowGroupItemBorder(
    position: RaftListRowPosition,
    borderColor: Color,
    strokeWidth: Dp,
    cornerRadius: Dp,
) {
    val strokePx = ceil(strokeWidth.toPx())
    if (strokePx <= 0f || size.width <= 0f || size.height <= 0f) return
    val halfStroke = strokePx / 2f
    val radiusPx = cornerRadius.toPx()
    val shrunkCorner = CornerRadius((radiusPx - halfStroke).coerceAtLeast(0f))
    val extend = radiusPx + strokePx
    when (position) {
        RaftListRowPosition.Single -> {
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(halfStroke, halfStroke),
                size = Size(size.width - strokePx, size.height - strokePx),
                cornerRadius = shrunkCorner,
                style = Stroke(width = strokePx),
            )
        }
        RaftListRowPosition.First -> {
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(halfStroke, halfStroke),
                size = Size(size.width - strokePx, size.height + extend),
                cornerRadius = shrunkCorner,
                style = Stroke(width = strokePx),
            )
        }
        RaftListRowPosition.Middle -> {
            drawRect(
                color = borderColor,
                topLeft = Offset(0f, 0f),
                size = Size(strokePx, size.height),
            )
            drawRect(
                color = borderColor,
                topLeft = Offset(size.width - strokePx, 0f),
                size = Size(strokePx, size.height),
            )
        }
        RaftListRowPosition.Last -> {
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(halfStroke, -extend),
                size = Size(size.width - strokePx, size.height + extend - halfStroke),
                cornerRadius = shrunkCorner,
                style = Stroke(width = strokePx),
            )
        }
    }
}
