package build.raft.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme

/**
 * The few Lucide icons (ISC licence, lucide.dev; the same SVGs the app ships) that the
 * components themselves draw: the banner intents, the list and select chevrons, the @ marker,
 * the check of a checkbox and of a menu's current value, the dialog's close, a menu's search,
 * the top bar's Back arrow, the jump pills' arrows, a sidebar channel's `hash` / private lock, a group header's sort
 * arrows and an action card's default `zap`, a thread
 * summary's draft `pencil`, a saved message's `bookmark`, a forwarded bundle's `forward` and `file`,
 * and a pane grid column head's ⋯, Expand / Restore and
 * Move Left / Move Right. Each is the 24x24 outline drawn with Lucide's
 * 2-unit round stroke; [Thread] and [Comment] are `@botiverse/ricons` art scaled to the same grid,
 * and [Private] is ricons' filled `PrivateIcon`.
 * App icons are not this module's business: pass them through the components' icon slots.
 */
enum class RaftGlyph(internal vararg val paths: String) {
    ArrowLeft("m12 19-7-7 7-7", "M19 12H5"),
    ArrowRight("M5 12h14", "m12 5 7 7-7 7"),

    /** Lucide `arrow-down`: the jump pills that go down the list. */
    ArrowDown("M12 5v14", "m19 12-7 7-7-7"),

    /** Lucide `arrow-up`: the jump pill that goes up the list. */
    ArrowUp("m5 12 7-7 7 7", "M12 19V5"),

    /** Lucide `arrow-up-right`: the leaving mark (↗) after a link that leaves Raft (an item card's link button or menu item). */
    ArrowUpRight("M7 7h10v10", "M7 17 17 7"),
    ChevronLeft("m15 18-6-6 6-6"),
    ChevronRight("m9 18 6-6-6-6"),
    ChevronDown("m6 9 6 6 6-6"),
    Check("M20 6 9 17l-5-5"),
    Minus("M5 12h14"),
    X("M18 6 6 18", "m6 6 12 12"),
    Search("m21 21-4.34-4.34", circle(11f, 11f, 8f)),

    /** Lucide `corner-down-left`: the Return key in a [RaftKbd] ([RaftKeyGlyph.Return]). */
    CornerDownLeft("M20 4v7a4 4 0 0 1-4 4H4", "m9 10-5 5 5 5"),

    /** Lucide `clock`: the search panel's Recent conversations heading. */
    Clock(circle(12f, 12f, 10f), "M12 6v6l4 2"),

    /** Lucide `ellipsis`: a "More Actions" overflow ([RaftSideActionColumn], an item card's More menu). */
    Ellipsis(circle(12f, 12f, 1f), circle(19f, 12f, 1f), circle(5f, 12f, 1f)),
    Info(circle(12f, 12f, 10f), "M12 16v-4", "M12 8h.01"),

    /** Lucide `ellipsis-vertical`: a pane grid column head's ⋯ ([RaftPaneGridColumnHead], web ColumnOverflowMenu). */
    EllipsisVertical(circle(12f, 12f, 1f), circle(12f, 5f, 1f), circle(12f, 19f, 1f)),

    /** Lucide `maximize-2`: a column head's Expand (#189 rule 5, web RowExpandAction). */
    Maximize2("M15 3h6v6", "m21 3-7 7", "m3 21 7-7", "M9 21H3v-6"),

    /** Lucide `minimize-2`: a column head's Restore, Expand pressed. */
    Minimize2("m14 10 7-7", "M20 10h-6V4", "m3 21 7-7", "M4 14h6v6"),

    /** Lucide `move-left`: a column head's ⋯ > Move Left (#189 rule 7, web columnMoves). */
    MoveLeft("M6 8L2 12L6 16", "M2 12H22"),

    /** Lucide `move-right`: a column head's ⋯ > Move Right. */
    MoveRight("M18 8L22 12L18 16", "M2 12H22"),
    TriangleAlert(
        "m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3",
        "M12 9v4",
        "M12 17h.01",
    ),
    OctagonAlert(
        "M12 16h.01",
        "M12 8v4",
        "M15.312 2a2 2 0 0 1 1.414.586l4.688 4.688A2 2 0 0 1 22 8.688v6.624a2 2 0 0 1-.586 1.414" +
            "l-4.688 4.688a2 2 0 0 1-1.414.586H8.688a2 2 0 0 1-1.414-.586l-4.688-4.688" +
            "A2 2 0 0 1 2 15.312V8.688a2 2 0 0 1 .586-1.414l4.688-4.688A2 2 0 0 1 8.688 2z",
    ),
    CircleCheck(circle(12f, 12f, 10f), "m9 12 2 2 4-4"),
    AtSign(circle(12f, 12f, 4f), "M16 8v5a3 3 0 0 0 6 0v-1a10 10 0 1 0-4 8"),
    Plus("M5 12h14", "M12 5v14"),

    /** Lucide `trash-2`: remove a row of a [RaftKeyValueList] (web KeyValueInputRow). */
    Trash2(
        "M10 11v6",
        "M14 11v6",
        "M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6",
        "M3 6h18",
        "M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2",
    ),
    Hash("M4 9h16", "M4 15h16", "M10 3 8 21", "M16 3l-2 18"),
    /** Lucide `lock`: something locked (no access, a setting you can't change). Private is [Private]. */
    Lock("M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z", "M7 11V7a5 5 0 0 1 10 0v4"),

    /**
     * `@botiverse/ricons` `PrivateIcon` (0.3.1): a solid lock with a classic keyhole cut through it,
     * the one filled glyph. Every lock that means private draws it (a private channel's row). One
     * filled path: the keyhole runs the other way round, so the nonzero fill leaves it open.
     */
    Private(
        "M6 9V7a6 6 0 0 1 12 0v2h-2V7a4 4 0 0 0-8 0v2ZM5 9h14a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H5a3 3 0 0 1-3-3v-8" +
            "a3 3 0 0 1 3-3ZM11 16.73V19a1 1 0 0 0 2 0v-2.27A2 2 0 1 0 11 16.73Z",
    ),
    Copy(
        "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z",
        "M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2",
    ),

    /** Lucide `arrow-down-up` (sort): the down arrow on the left, the up arrow on the right. */
    ArrowDownUp("m3 16 4 4 4-4", "M7 20V4", "m21 8-4-4-4 4", "M17 4v16"),

    /** Lucide `arrow-up-down` (sort): the up arrow on the left; the app's sort controls draw this one. */
    ArrowUpDown("m21 16-4 4-4-4", "M17 20V4", "m3 8 4-4 4 4", "M7 4v16"),

    /** Lucide `zap`: an action card's default header icon (raft-ui MessageActionCardHeaderIcon). */
    Zap(
        "M4 14a1 1 0 0 1-.78-1.63l9.9-10.2a.5.5 0 0 1 .86.46l-1.92 6.02A1 1 0 0 0 13 10h7" +
            "a1 1 0 0 1 .78 1.63l-9.9 10.2a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14z",
    ),

    /** Lucide `pencil`: the draft marker of a thread summary (raft-ui MessageReplies). */
    Pencil(
        "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622" +
            "l4.353-1.32a2 2 0 0 0 .83-.497z",
        "m15 5 4 4",
    ),

    /** Lucide `bookmark`: a saved message's footer marker, drawn filled (raft-ui MessageItemSavedIndicator). */
    Bookmark(
        "M17 3a2 2 0 0 1 2 2v15a1 1 0 0 1-1.496.868l-4.512-2.578a2 2 0 0 0-1.984 0l-4.512 2.578A1 1 0 0 1 5 20V5" +
            "a2 2 0 0 1 2-2z",
    ),

    /** Lucide `forward`: a forwarded bundle's header label (raft-ui MessageForwardedBundleHeaderLabel). */
    Forward("m15 17 5-5-5-5", "M4 18v-2a4 4 0 0 1 4-4h12"),

    /**
     * `@botiverse/ricons` `ThreadIcon` (two overlapping bubbles): the thread marker of a quoted message
     * and the reply count of a task row (web TaskChipList). Its 18 x 18 art (1.5 stroke) scaled to this
     * 24 grid (2 stroke).
     */
    Thread(
        "M4.6667 15.3333L2.3333 17.6667V5.6667A2.6667 2.6667 0 0 1 5 3H15",
        "M11 6.6667H19.3333C20.8 6.6667 22 7.8667 22 9.3333V15.6667C22 17.1333 20.8 18.3333 19.3333 18.3333H17.3333V21.6667L13 18.3333H11C9.5333 18.3333 8.3333 17.1333 8.3333 15.6667V9.3333C8.3333 7.8667 9.5333 6.6667 11 6.6667Z",
    ),

    /**
     * `@botiverse/ricons` `CommentIcon` (a bubble with quote marks): the comment count of an attachment
     * card (web AttachmentChip). Its 18 x 18 art (1.5 stroke) scaled to this 24 grid (2 stroke).
     */
    Comment(
        "M19 3H5C3.5333 3 2.3333 4.2 2.3333 5.6667V15C2.3333 16.4667 3.5333 17.6667 5 17.6667H7.6667V21.6667" +
            "L12.6667 17.6667H19C20.4667 17.6667 21.6667 16.4667 21.6667 15V5.6667C21.6667 4.2 20.4667 3 19 3Z",
        "M8.5 13a2 2 0 0 0 2-2V7h-2",
        "M13.5 13a2 2 0 0 0 2-2V7h-2",
    ),

    /** Lucide `cpu`: the agent profile's runtime chip ([RaftRuntimeChip]). */
    /** Lucide `square-terminal`: the agent profile hero's runtime chip (web `agent-profile-runtime-chip`). */
    SquareTerminal(
        "m7 11 2-2-2-2",
        "M11 13h4",
        "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
    ),
    Cpu(
        "M12 20v2", "M12 2v2", "M17 20v2", "M17 2v2", "M2 12h2", "M2 17h2", "M2 7h2",
        "M20 12h2", "M20 17h2", "M20 7h2", "M7 20v2", "M7 2v2",
        "M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z",
        "M9 8h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z",
    ),

    /** Lucide `file`: a forwarded file's attachment chip (raft-ui MessageForwardedBundleAttachment). */
    File(
        "M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.706.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12" +
            "a2 2 0 0 1-2 2z",
        "M14 2v5a1 1 0 0 0 1 1h5",
    ),
    ;

    /**
     * Every stroke in one path, drawn in one go: the grays are translucent, so strokes drawn one
     * by one would show a dark spot wherever two of them cross (raft-design #1740).
     */
    internal val outline: Path by lazy { raftIconOutline(*paths) }

    /** Drawn filled rather than stroked: only [Private] (ricons' one filled icon). */
    internal val filled: Boolean get() = this == Private
}

/** SVG path data joined into one path, so a translucent ink covers crossing strokes once. */
internal fun raftIconOutline(vararg data: String): Path =
    Path().apply { data.forEach { addPath(PathParser().parsePathString(it).toPath()) } }

/** An SVG `<circle>` as path data (two arcs). */
private fun circle(cx: Float, cy: Float, r: Float): String =
    "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

/**
 * Draws a [RaftGlyph] at [size] in [color], else the current ink
 * ([LocalRaftContentColor], CSS `currentColor`). [strokeWidth] is in the 24 grid (Lucide default 2; a filled glyph, [RaftGlyph.Private], ignores it). Decorative: it has no semantics.
 */
@Composable
fun RaftGlyphIcon(
    glyph: RaftGlyph,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
    color: Color = Color.Unspecified,
    strokeWidth: Float = 2f,
) {
    val ink =
        when {
            color.isSpecified -> color
            else -> LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
        }
    Canvas(modifier.size(size)) {
        val unit = this.size.minDimension / 24f
        scale(unit, unit, pivot = Offset.Zero) {
            val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(glyph.outline, ink, style = if (glyph.filled) Fill else stroke)
        }
    }
}
