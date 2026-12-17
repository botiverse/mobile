package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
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
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import kotlin.math.ceil

internal const val SettingsLazySectionHeaderContentType = "settings-collapsible-section-header"
internal const val SettingsLazySectionPreambleContentType = "settings-collapsible-section-preamble"
internal const val SettingsLazySectionSpacerContentType = "settings-section-spacer"

internal enum class SettingsLazyListRowPosition {
    Single,
    First,
    Middle,
    Last,
}

internal fun settingsLazyListRowPosition(index: Int, count: Int): SettingsLazyListRowPosition =
    when {
        count <= 1 -> SettingsLazyListRowPosition.Single
        index <= 0 -> SettingsLazyListRowPosition.First
        index >= count - 1 -> SettingsLazyListRowPosition.Last
        else -> SettingsLazyListRowPosition.Middle
    }

/**
 * Preserves expanded/collapsed state for a virtualized collapsible Settings section outside the
 * `LazyColumn` items so scrolling the header off-screen never resets the toggle, while waiting to
 * evaluate the default threshold until the section actually becomes [visible] (so async lists with
 * more than [SettingsArchiveDefaultCollapsedThreshold] rows still start collapsed once loaded).
 */
@Composable
internal fun rememberSettingsCollapsibleSectionExpanded(
    visible: Boolean,
    sectionKey: String,
    scopeKey: String?,
    itemCount: Int,
    forceExpanded: Boolean,
): MutableState<Boolean>? =
    if (visible) {
        rememberSaveable(sectionKey, scopeKey.orEmpty(), forceExpanded) {
            mutableStateOf(forceExpanded || itemCount <= SettingsArchiveDefaultCollapsedThreshold)
        }
    } else {
        null
    }

private val LazyGroupOuterSingleShape = RoundedCornerShape(RaftRadius.Container)
private val LazyGroupOuterFirstShape =
    RoundedCornerShape(
        topStart = RaftRadius.Container,
        topEnd = RaftRadius.Container,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )
private val LazyGroupOuterLastShape =
    RoundedCornerShape(
        topStart = 0.dp,
        topEnd = 0.dp,
        bottomStart = RaftRadius.Container,
        bottomEnd = RaftRadius.Container,
    )

private val LazyGroupInnerRadius = RaftRadius.Container - RaftStroke.Hairline
private val LazyGroupInnerSingleShape = RoundedCornerShape(LazyGroupInnerRadius)
private val LazyGroupInnerFirstShape =
    RoundedCornerShape(
        topStart = LazyGroupInnerRadius,
        topEnd = LazyGroupInnerRadius,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
    )
private val LazyGroupInnerLastShape =
    RoundedCornerShape(
        topStart = 0.dp,
        topEnd = 0.dp,
        bottomStart = LazyGroupInnerRadius,
        bottomEnd = LazyGroupInnerRadius,
    )

/**
 * Lazy-virtualized equivalent of [build.raft.designsystem.components.RaftListRowGroup] for a single
 * `LazyColumn` item at [index] out of [count] rows. Preserves `layerCard` fill, 1dp `lineHairline`
 * outer perimeter border, `RaftRadius.Container` outer/inner corner clipping on the first and last
 * rows, and [LocalRaftSurfaceColor] so consecutive lazy items render pixel-for-pixel as one card
 * without composing the full list eagerly.
 */
@Composable
internal fun SettingsLazyListRowGroupItem(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val position = settingsLazyListRowPosition(index, count)
    val colors = RaftTheme.colors
    val outerShape =
        when (position) {
            SettingsLazyListRowPosition.Single -> LazyGroupOuterSingleShape
            SettingsLazyListRowPosition.First -> LazyGroupOuterFirstShape
            SettingsLazyListRowPosition.Middle -> RectangleShape
            SettingsLazyListRowPosition.Last -> LazyGroupOuterLastShape
        }
    val innerClipShape =
        when (position) {
            SettingsLazyListRowPosition.Single -> LazyGroupInnerSingleShape
            SettingsLazyListRowPosition.First -> LazyGroupInnerFirstShape
            SettingsLazyListRowPosition.Middle -> null
            SettingsLazyListRowPosition.Last -> LazyGroupInnerLastShape
        }
    val borderModifier =
        if (position == SettingsLazyListRowPosition.Single) {
            Modifier.border(RaftStroke.Hairline, colors.lineHairline, outerShape)
        } else {
            Modifier.drawWithContent {
                drawContent()
                drawSettingsLazyListRowGroupBorder(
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
                            if (position == SettingsLazyListRowPosition.Single || position == SettingsLazyListRowPosition.First) {
                                RaftStroke.Hairline
                            } else {
                                0.dp
                            },
                        end = RaftStroke.Hairline,
                        bottom =
                            if (position == SettingsLazyListRowPosition.Single || position == SettingsLazyListRowPosition.Last) {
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

private fun DrawScope.drawSettingsLazyListRowGroupBorder(
    position: SettingsLazyListRowPosition,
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
        SettingsLazyListRowPosition.Single -> {
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(halfStroke, halfStroke),
                size = Size(size.width - strokePx, size.height - strokePx),
                cornerRadius = shrunkCorner,
                style = Stroke(width = strokePx),
            )
        }
        SettingsLazyListRowPosition.First -> {
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(halfStroke, halfStroke),
                size = Size(size.width - strokePx, size.height + extend),
                cornerRadius = shrunkCorner,
                style = Stroke(width = strokePx),
            )
        }
        SettingsLazyListRowPosition.Middle -> {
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
        SettingsLazyListRowPosition.Last -> {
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
