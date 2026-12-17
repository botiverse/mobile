package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/*
 * raft-design Shape › Dashed means an empty place › The add slot (raft-design #1679, #1691;
 * web `components/ui/AddSlot`, slock #19218 / #19313): at the end of a set people can add to,
 * the way to add one is the next empty place in the set, a dashed outline in the shape of an
 * item with the add icon and, where the items have names, the action's name.
 *
 * Every add slot is drawn alike: a 1.5dp dashed `line-strong` outline (it is a control), no fill
 * at rest, `fill-subtle` on hover and `fill-medium` on press (the press tier, as on everything:
 * [RaftHoverTier.Subtle]), the icon in `foreground-muted`, the name in the items' own type. It
 * takes the item's shape and size, is a button named by its action, last in its set, and shown
 * only to people who can add. raft-ui has no add slot part yet; these are the app's until it does.
 */

/** The dashes of an add slot's outline: 4dp dashes, 3dp gaps (as the web's CSS dashed border). */
private const val RaftAddSlotDashOn = 4f
private const val RaftAddSlotDashOff = 3f

/** The outline's ink: `line-strong`, `line-hairline` when the slot is disabled. */
@Composable
private fun raftAddSlotEdge(enabled: Boolean): Color = if (enabled) RaftTheme.colors.lineStrong else RaftTheme.colors.lineHairline

/** The icon's ink: `foreground-muted`, `foreground-disabled` when the slot is disabled. */
@Composable
private fun raftAddSlotInk(enabled: Boolean): Color = if (enabled) RaftTheme.colors.foregroundMuted else RaftTheme.colors.foregroundDisabled

/**
 * The add slot's outline: a [RaftStroke.Control] (1.5dp) dashed [color] edge drawn inside the
 * box at [radius]. [RaftAddSlot] and [RaftAddSlotTile] use it with `line-strong` (`line-hairline`
 * disabled); a dashed card (a list's add card) passes `RaftTheme.colors.lineStrong`.
 */
fun Modifier.raftAddSlotOutline(color: Color, radius: Dp): Modifier =
    drawBehind {
        val stroke = RaftStroke.Control.toPx()
        val inset = stroke / 2f
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius((radius.toPx() - inset).coerceAtLeast(0f)),
            style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(RaftAddSlotDashOn.dp.toPx(), RaftAddSlotDashOff.dp.toPx()))),
        )
    }

/** Sizes of an add slot's icon. */
object RaftAddSlotDefaults {
    /**
     * The icon of a slot in a row of avatars (web `size-5 md:pointer-fine:size-4`): 20dp by touch,
     * 16dp under a mouse or trackpad.
     */
    val iconSize: Dp
        @Composable get() = if (RaftTheme.pointerInput == RaftPointerInput.Fine) 16.dp else 20.dp

    /** A list row's leading tile: raft-ui Avatar `xs`, 19dp at sticker radius. */
    val TileSize: Dp = RaftIconTileSize.Xs.edge

    /** The icon in a row's tile (web `size-3`). */
    val TileIconSize: Dp = 12.dp
}

/**
 * An add slot in the shape of an item in a row of items, such as the members strip's last square
 * ("Add members", or a Guest's Connect your servers): a [size] square at [radius] (an avatar's
 * sticker corner) with the dashed outline and [icon] (`user-plus`, `plus`, or the kind's own)
 * drawn [iconSize] in the slot's ink ([LocalRaftContentColor]). It is a button named
 * [contentDescription]: `fill-subtle` on hover, `fill-medium` on press. Disabled ([enabled] =
 * false, such as while the set loads), the outline is `line-hairline` and the icon
 * `foreground-disabled`.
 */
@Composable
fun RaftAddSlot(
    contentDescription: String,
    onClick: () -> Unit,
    size: Dp,
    modifier: Modifier = Modifier,
    radius: Dp = RaftRadius.Sticker,
    enabled: Boolean = true,
    iconSize: Dp = RaftAddSlotDefaults.iconSize,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .raftClickable(
                onClick = onClick,
                enabled = enabled,
                shape = RoundedCornerShape(radius),
                tier = RaftHoverTier.Subtle,
            )
            .semantics { this.contentDescription = contentDescription }
            .raftAddSlotOutline(raftAddSlotEdge(enabled), radius),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalRaftContentColor provides raftAddSlotInk(enabled)) {
            Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) { icon() }
        }
    }
}

/**
 * The leading tile of an add row ([RaftAddSlotRow]): the dashed square in the size and corner of
 * the list's avatars ([size], 19dp raft-ui Avatar `xs` by default) holding [icon] at
 * [RaftAddSlotDefaults.TileIconSize] in the slot's ink. Decorative: the row is the button.
 */
@Composable
fun RaftAddSlotTile(
    modifier: Modifier = Modifier,
    size: Dp = RaftAddSlotDefaults.TileSize,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier.size(size).raftAddSlotOutline(raftAddSlotEdge(enabled), RaftRadius.Sticker),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalRaftContentColor provides raftAddSlotInk(enabled)) {
            Box(Modifier.size(RaftAddSlotDefaults.TileIconSize), contentAlignment = Alignment.Center) { icon() }
        }
    }
}

/**
 * A list row that adds one more to the list (web `ADD_SLOT_ROW`: Add agent and Invite people
 * from outside at the end of Add members): the whole row is the button, laid out as a
 * [RaftChoiceList] item — 44dp tall for one line, 10dp sides, the [RaftAddSlotTile] (of
 * [tileSize], the list's avatar size) centred on the first line, 10dp before [title] in `subhead`
 * semibold ink and an optional [description] under it in `footnote` `foreground-muted`, 2dp
 * apart. `fill-subtle` on hover and `fill-medium` on press at chip radius, laid over [tint] (a
 * promoted row's `brand-soft`) so the tint stays. Disabled, the title takes
 * `foreground-disabled` and the tile its disabled look. [trailing] (a spinner while it works)
 * sits at the row's end.
 */
@Composable
fun RaftAddSlotRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    tint: Color = Color.Transparent,
    tileSize: Dp = RaftAddSlotDefaults.TileSize,
    trailing: (@Composable () -> Unit)? = null,
    icon: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val titleStyle = typography.subhead.copy(fontWeight = FontWeight.SemiBold)
    val lineHeight = raftLineHeightDp(titleStyle.lineHeight, titleStyle.fontSize, LocalDensity.current)
    // (44 - 1lh) / 2: one line makes a 44dp row (`pointer-coarse:py-[calc((--spacing(11)-1lh)/2)]`).
    val inset = ((RaftChoiceListDefaults.RowMinHeight - lineHeight) / 2).coerceAtLeast(0.dp)
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Row(
        modifier
            .fillMaxWidth()
            .then(if (tint != Color.Transparent) Modifier.background(tint, shape) else Modifier)
            .raftClickable(onClick = onClick, enabled = enabled, shape = shape, tier = RaftHoverTier.Subtle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftFirstLineRow(
            lineHeight = lineHeight,
            gap = 10.dp,
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = RaftChoiceListDefaults.RowMinHeight)
                    .padding(start = 10.dp, end = if (trailing != null) 8.dp else 10.dp, top = inset, bottom = inset),
            control = { RaftAddSlotTile(size = tileSize, enabled = enabled, icon = icon) },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RaftText(
                    title,
                    style = titleStyle,
                    color = if (enabled) colors.foreground else colors.foregroundDisabled,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!description.isNullOrBlank()) {
                    RaftText(
                        description,
                        style = typography.footnote,
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (trailing != null) Box(Modifier.padding(end = 10.dp)) { trailing() }
    }
}
