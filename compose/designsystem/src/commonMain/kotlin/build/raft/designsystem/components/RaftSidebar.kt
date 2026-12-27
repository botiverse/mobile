package build.raft.designsystem.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftCarriedBaseline
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.text.raftCarryFirstBaseline
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import kotlin.math.min
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import kotlin.math.roundToInt

// raft-ui Sidebar (sidebar-item.recipe.ts, sidebar-section.recipe.ts) at its phone size:
// below `md` a SidebarItem is at least 44px in `text-body` at 600 (raft-ui 0.8.1+), which is
// how the web draws Home's Search / Activity / Saved rows, the channel and DM rows and the
// group headers on a phone. Since raft-ui 0.49 (#815, lib/list-cell.ts) a row is a list
// cell: its shape sits 8dp in from the list's sides (the page owns that padding), its content
// 12dp inside the shape (20dp from the list's edges), and the list spaces the rows 2dp apart.
// Group labels and section headers start their words on the same 20dp edge (`px-5`).

/** The hint ink of the enclosing [RaftSidebarItem] (`sticker-ink` when it is selected). */
private val LocalRaftSidebarItemHint = staticCompositionLocalOf<Color?> { null }

/** The name's font size in the enclosing [RaftSidebarItem] (`text-body`, `text-subhead` at `md`). */
private val LocalRaftSidebarItemNameSize = staticCompositionLocalOf { TextUnit.Unspecified }

/**
 * Puts quiet meta text (`SidebarItemMeta`: [RaftSidebarItemMeta], or a row-built meta such as an
 * icon and a number) on the row's name baseline (raft-ui 0.109.2, raft-design #1545 #1546). The
 * meta stays centred on the row like the rest of the aside, then moves down by the difference
 * between the two fonts' baselines: `translate-y-[calc((0.692*name-0.759*1em)/2)]`, where 0.692
 * and 0.759 are (ascent - descent) / em of the sans name and the mono meta. A 16sp name and a
 * 12sp meta: 0.98dp; a 14sp name: 0.29dp. Outside a sidebar row it does nothing.
 */
@Composable
fun Modifier.raftSidebarItemMetaBaseline(): Modifier {
    val name = LocalRaftSidebarItemNameSize.current
    if (!name.isSp) return this
    val meta = RaftTheme.typography.monoMeta.fontSize
    val drop = with(LocalDensity.current) { (0.692f * name.toPx() - 0.759f * meta.toPx()) / 2f }
    return offset { IntOffset(0, drop.roundToInt()) }
}

/** Phone metrics of a sidebar row (raft-ui `SidebarItem` below `md`). */
internal object RaftSidebarItemMetrics {
    /** `max-md:min-h-11`. */
    val MinHeight = 44.dp

    /** `max-md:py-[8.5px]`, inside the 1.5dp border. */
    val PaddingVertical = 8.5.dp

    /**
     * Under a fine pointer (sizing v12, raft-ui 0.65 desktop density) the row takes the shared
     * 34dp row height ([build.raft.designsystem.theme.RaftControlMetrics.rowHeight]) in place of
     * [MinHeight], and this padding in place of [PaddingVertical]: (34 - 24) / 2 less the 1.5dp
     * border, so one 24dp line fills it exactly.
     */
    val PointerPaddingVertical = 3.5.dp

    /** `--cell-pad-x` (12dp from the shape's edge), inside the 1.5dp border. */
    val PaddingStart = 10.5.dp

    /** `--cell-pad-x` (12dp from the shape's edge), inside the 1.5dp border. */
    val PaddingEnd = 10.5.dp

    /**
     * Under a fine pointer `--cell-pad-x` is the 16dp page inset less the list's 8dp
     * (`--cell-inset-x`): 8dp from the shape's edge, inside the 1.5dp border, at both ends.
     */
    val PointerPaddingX = 6.5.dp

    /** Under a fine pointer a row's avatar pulls the name 3dp closer (`mr-[-3px]`). */
    val PointerAvatarPull = 3.dp

    /** `gap-2` between icon, text and aside. */
    val Gap = 8.dp

    /** `SidebarItemAside` `gap-1` between its parts. */
    val AsideGap = 4.dp

    /**
     * The list's `gap-0.5` (lib/list-cell.ts: `SidebarList` and every list of cells space their
     * rows 2dp apart). The app's lists hold headers and rows in one column, so each row keeps
     * half of the gap above and below: 2dp between rows. A list that also spaces its rows
     * itself would add up to more than the web's 46dp pitch.
     */
    val MarginVertical = 1.dp

    /** `SidebarItemIcon` / `SidebarItemChannelIcon`: a 19dp box with a 16dp icon. */
    val IconBox = 19.dp
    val Icon = 16.dp

    /** `md:pointer-fine:size-4`: with a mouse or trackpad the icon slot is the 16dp icon. */
    val PointerIconBox = 16.dp
}

/** The icon size [RaftSidebarItemIcon] draws at: the enclosing row's [RaftSidebarItemVariant]. */
private val LocalRaftSidebarItemIconSize = staticCompositionLocalOf { RaftSidebarItemMetrics.Icon }

/** Which kind of sidebar row: it sets the leading slot, the gap after it and the aside's gap. */
enum class RaftSidebarItemVariant(
    internal val leadingBox: Dp,
    internal val icon: Dp,
    internal val leadingGap: Dp,
    internal val asideGap: Dp,
) {
    /**
     * A place in a group (a channel, a pinned row, a custom group's row):
     * `SidebarItemIcon` / `SidebarItemChannelIcon`, a 19dp slot with a 16dp icon or a 19dp
     * avatar, `gap-2` (8dp) to the name; the aside's parts `gap-1` (4dp) apart.
     */
    Default(RaftSidebarItemMetrics.IconBox, RaftSidebarItemMetrics.Icon, RaftSidebarItemMetrics.Gap, RaftSidebarItemMetrics.AsideGap),

    /**
     * An entry row at the top of the phone Home (Search, Activity, Saved; web
     * `SIDEBAR_ENTRY_ROW_CLASS` / `SIDEBAR_ENTRY_ICON_CLASS`, raft-ui ListRow `entry` +
     * `ListRowIcon`): a 20dp icon, `gap-3` (12dp) to the name. Never selected (Home rules).
     */
    Entry(20.dp, 20.dp, 12.dp, RaftSidebarItemMetrics.AsideGap),

    /**
     * A direct message (web `SidebarPeerRowBody`): the 19dp avatar 8dp from the name, and
     * the aside's parts (the draft mark, the agent's activity or runtime, the count)
     * `gap-1.5` (6dp) apart (web `SIDEBAR_ROW_TRAILING_CLASS`).
     */
    Peer(RaftSidebarItemMetrics.IconBox, RaftSidebarItemMetrics.Icon, RaftSidebarItemMetrics.Gap, 6.dp),
}

/**
 * raft-ui SidebarItem at its phone size: one place in the Home list (Search, Activity,
 * Saved, a channel, a DM). The whole row is the target.
 *
 * - Box: at least 44dp tall (it grows with the font scale), the content 12dp inside the
 *   shape at both ends (10.5dp inside a 1.5dp edge that is always there, transparent at
 *   rest), control radius, gap 8, 1dp above and below, so rows stand 2dp apart (raft-ui
 *   0.49 list cells, `gap-0.5`). The row fills the width it is given. With a mouse or
 *   trackpad the content is 8dp inside the shape, on the sidebar's 16dp glyph axis, and a
 *   [RaftSidebarItemVariant.Peer] row's avatar pulls the name 3dp in, onto the 40dp text axis.
 * - [leading]: a 19dp slot for a 16dp icon ([RaftSidebarItemIcon]) or a 19dp avatar, drawn
 *   in `foreground-hint` ([LocalRaftContentColor]), 8dp from the name. [variant]
 *   [RaftSidebarItemVariant.Entry] (Home's Search / Activity / Saved) makes it a 20dp icon
 *   12dp from the name.
 * - Wide window ([build.raft.designsystem.theme.RaftControlMetrics.sidebarRowHeight]): the
 *   row is 38dp with a finger and 34dp with a mouse or trackpad, the title in `text-subhead`
 *   at 500, and an [RaftSidebarItemVariant.Entry] row is drawn as a Default one (raft-ui
 *   SidebarItem at `md`). With a mouse or trackpad a Default row's icon slot is 16dp.
 * - [title]: `text-body` (16/24) at 600, one line with an ellipsis; 700 when
 *   [RaftRowTone.Unread] or [selected]. [RaftRowTone.Muted] writes it in
 *   `foreground-muted`, [RaftRowTone.Away] in `foreground-hint`.
 * - [titleTrailing]: what goes right after the name, 4dp from it (`SidebarItemMetaIcon` in
 *   `SidebarItemContent`: an activity-muted bell, a bridge badge), centred on it in the
 *   icon ink. The name truncates before it; the slot never does.
 * - [subtitle]: `text-footnote` `foreground-muted` on the title's baseline, 4dp after it.
 *   It gives up its room before the title does.
 * - [trailing]: the aside (`gap-1`; `gap-1.5` in a [RaftSidebarItemVariant.Peer] row):
 *   [RaftSidebarItemMarks], [RaftSidebarItemMeta], a status pixel.
 *
 * States (States: navigation selection): [selected] is "you are here", the yellow sticker:
 * `brand` fill, 1.5dp `sticker-ink` edge, die-cut edge in dark, `sticker-ink` for every
 * part, and `selected` in semantics; it takes no hover or press overlay. An unselected row
 * is a list cell (raft-ui lib/list-cell.ts): a mouse or trackpad hover lays
 * `fill-cell-hover` on its rounded shape and press `fill-cell-press`;
 * keyboard focus draws the focus ring outside the box. [onClick] = null is a
 * display-only row (`interactive={false}`): no press, no focus, not a button.
 *
 * Touch (raft-design ContextMenu): [onLongClick] is the press and hold that opens the row's
 * menu, the same menu as its ⋯ button and a right-click, named [onLongClickLabel] for
 * screen readers ("Channel Options"); a long press does not also click. While that menu is
 * open pass [menuOpen] = true: the row keeps the hover fill, `fill-cell-hover` (raft-ui
 * `not-data-active:data-popup-open:before:bg-fill-cell-hover`, so not on the selected row).
 * Hover and press need [onClick].
 */
@Composable
fun RaftSidebarItem(
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    tone: RaftRowTone = RaftRowTone.Default,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    menuOpen: Boolean = false,
    titleTrailing: (@Composable () -> Unit)? = null,
    variant: RaftSidebarItemVariant = RaftSidebarItemVariant.Default,
) {
    RaftSidebarItemLayout(
        titleText = { textModifier, style, ink ->
            RaftText(title, modifier = textModifier, style = style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        modifier = modifier.raftSlot("sidebar-item"),
        onClick = onClick,
        selected = selected,
        tone = tone,
        subtitle = subtitle,
        leading = leading,
        trailing = trailing,
        interactionSource = interactionSource,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        menuOpen = menuOpen,
        titleTrailing = titleTrailing,
        variant = variant,
    )
}

/**
 * [RaftSidebarItem] with a styled [title]: its spans and their `localeList`
 * (`SpanStyle(localeList = LocaleList("ja"))`) are kept, so a CJK name keeps the glyph forms
 * of its language. The row's type, weight and ink sit under the spans.
 */
@Composable
fun RaftSidebarItem(
    title: AnnotatedString,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    tone: RaftRowTone = RaftRowTone.Default,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    menuOpen: Boolean = false,
    titleTrailing: (@Composable () -> Unit)? = null,
    variant: RaftSidebarItemVariant = RaftSidebarItemVariant.Default,
) {
    RaftSidebarItemLayout(
        titleText = { textModifier, style, ink ->
            RaftText(title, modifier = textModifier, style = style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        modifier = modifier.raftSlot("sidebar-item"),
        onClick = onClick,
        selected = selected,
        tone = tone,
        subtitle = subtitle,
        leading = leading,
        trailing = trailing,
        interactionSource = interactionSource,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        menuOpen = menuOpen,
        titleTrailing = titleTrailing,
        variant = variant,
    )
}

/**
 * raft-ui SidebarItem `wrap` with `SidebarItemContent stacked` (a Settings search result): the
 * name over a second line, both drawn by the caller in the given style and ink ([title] in body
 * semibold, [subtitle] in footnote `foreground-muted`; `sticker-ink` on the selected sticker), so
 * a result can mark the words it matched. Otherwise [RaftSidebarItem]: the same shape, states,
 * padding and minimum height; the second line makes it about 56dp with a finger.
 */
@Composable
fun RaftSidebarItemStacked(
    title: @Composable (modifier: Modifier, style: TextStyle, ink: Color) -> Unit,
    subtitle: @Composable (modifier: Modifier, style: TextStyle, ink: Color) -> Unit,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
) {
    RaftSidebarItemLayout(
        titleText = title,
        modifier = modifier,
        onClick = onClick,
        selected = selected,
        tone = RaftRowTone.Default,
        subtitle = null,
        leading = null,
        trailing = null,
        interactionSource = interactionSource,
        onLongClick = null,
        onLongClickLabel = null,
        menuOpen = false,
        titleTrailing = null,
        variant = RaftSidebarItemVariant.Default,
        stackedSubtitle = subtitle,
    )
}

/** [RaftSidebarItem]'s layout; [titleText] draws the one-line name in the given style and ink. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RaftSidebarItemLayout(
    titleText: @Composable (modifier: Modifier, style: TextStyle, ink: Color) -> Unit,
    modifier: Modifier,
    onClick: (() -> Unit)?,
    selected: Boolean,
    tone: RaftRowTone,
    subtitle: String?,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable RowScope.() -> Unit)?,
    interactionSource: MutableInteractionSource?,
    onLongClick: (() -> Unit)?,
    onLongClickLabel: String?,
    menuOpen: Boolean,
    titleTrailing: (@Composable () -> Unit)?,
    variant: RaftSidebarItemVariant,
    stackedSubtitle: (@Composable (modifier: Modifier, style: TextStyle, ink: Color) -> Unit)? = null,
    leadingSlot: String = "sidebar-item-icon",
) {
    // raft-ui's slot names on the row's parts, for the visual-testing component comparison.
    val namedTitle: @Composable (modifier: Modifier, style: TextStyle, ink: Color) -> Unit = { textModifier, style, ink ->
        titleText(Modifier.raftSlot("sidebar-item-title").then(textModifier), style, ink)
    }
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val interactive = onClick != null
    // A list cell (raft-ui lib/list-cell.ts): hover lays `fill-cell-hover` on the row's
    // shape; press `fill-cell-press`; an open menu keeps the hover
    // fill. A selected (sticker) row answers neither.
    val overlay =
        rememberRaftStateOverlay(
            source,
            RaftHoverTier.Cell,
            enabled = interactive,
            selected = selected,
            highlighted = menuOpen,
        )
    val isFocused = raftIsFocused(source)
    val focused = interactive && isFocused
    val titleInk =
        when (tone) {
            RaftRowTone.Muted -> colors.foregroundMuted
            RaftRowTone.Away -> colors.foregroundHint
            RaftRowTone.Default, RaftRowTone.Unread -> colors.foreground
        }
    val look = raftActiveStickerLook(active = selected, colors = colors, restingInk = titleInk)
    val hintInk = if (selected) RaftUiPalette.stickerInk else colors.foregroundHint
    val subtitleInk = if (selected) RaftUiPalette.stickerInk else colors.foregroundMuted
    // In a wide window (raft-ui SidebarItem at `md`) a row is `h-(--row-height)` in
    // `text-subhead` at 500: 38dp with a finger, 34dp with a mouse or trackpad. On a phone it is
    // at least 44dp in `text-body` at 600.
    val wideRow = RaftTheme.controls.sidebarRowHeight
    // At `md` the web draws Saved and Drafts as plain rows (`SidebarItemIcon`, gap 8); the entry
    // look (a 20dp icon 12dp from the name) is the phone Home's (`mobileInline`).
    val shape = if (wideRow != null && variant == RaftSidebarItemVariant.Entry) RaftSidebarItemVariant.Default else variant
    val restingWeight = if (wideRow != null) FontWeight.Medium else FontWeight.SemiBold
    val titleWeight = if (selected || tone == RaftRowTone.Unread) FontWeight.Bold else restingWeight
    val rowStyle = if (wideRow != null) typography.subhead else typography.body
    val surface = if (selected) RaftUiPalette.selected else RaftTheme.surfaceColor
    val edge = RaftStroke.Control
    val pointerRow = wideRow
    val padY = if (pointerRow != null) RaftSidebarItemMetrics.PointerPaddingVertical else RaftSidebarItemMetrics.PaddingVertical
    // With a mouse or trackpad the content sits on the sidebar's axes (raft-ui list-cell
    // `md:pointer-fine:[--cell-pad-x:calc(var(--page-inset)-var(--cell-inset-x))]`): 8dp inside
    // the shape, so a glyph starts on the 16dp glyph axis and, after a 16dp icon (or a 19dp
    // avatar pulled 3dp in) and the 8dp gap, the name on the 40dp text axis. The app keeps the
    // 19dp icon slot, so a channel's name lands 3dp past it (43dp).
    val fine = RaftTheme.pointerInput == RaftPointerInput.Fine
    val padX = if (fine) RaftSidebarItemMetrics.PointerPaddingX else RaftSidebarItemMetrics.PaddingStart
    val padXEnd = if (fine) RaftSidebarItemMetrics.PointerPaddingX else RaftSidebarItemMetrics.PaddingEnd
    CompositionLocalProvider(
        LocalRaftContentColor provides hintInk,
        LocalRaftSidebarItemHint provides hintInk,
        LocalRaftSidebarItemNameSize provides rowStyle.fontSize,
        LocalRaftSurfaceColor provides surface,
        LocalRaftSidebarItemIconSize provides shape.icon,
    ) {
        Row(
            modifier
                // The row is a rounded sticker (an inset pill), not a full-width wash: it stays
                // out of the horizontal safe area as a whole.
                .raftSafeAreaHorizontalPadding()
                .padding(vertical = RaftSidebarItemMetrics.MarginVertical)
                .fillMaxWidth()
                .heightIn(min = pointerRow ?: RaftSidebarItemMetrics.MinHeight)
                .raftSticker(look, RaftRadius.Control, focused = focused, colors = colors)
                // Over the sticker's fill (transparent unless selected, and a selected row
                // lays nothing), under its edge.
                .raftStateOverlay(overlay, RaftRadius.Control)
                .then(if (interactive) Modifier.raftPointerHover(source) else Modifier)
                .then(
                    when {
                        onClick == null -> Modifier
                        onLongClick != null ->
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
                        else ->
                            Modifier.clickable(
                                interactionSource = source,
                                indication = null,
                                role = Role.Button,
                                onClick = onClick,
                            )
                    },
                )
                .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
                .padding(
                    start = padX + edge,
                    end = padXEnd + edge,
                    top = padY + edge,
                    bottom = padY + edge,
                ),
            horizontalArrangement = Arrangement.spacedBy(RaftSidebarItemMetrics.Gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                Box(
                    Modifier
                        .raftSlot(leadingSlot)
                        .padding(end = shape.leadingGap - RaftSidebarItemMetrics.Gap)
                        // `md:pointer-fine:*:data-[slot=avatar]:mr-[-3px]`: a DM's avatar pulls
                        // the name onto the text axis. (raft-ui's icon slot also drops to 16dp
                        // there; the app keeps the 19dp slot, as a Default row can hold an
                        // avatar the slot would squeeze.)
                        .then(if (fine && shape == RaftSidebarItemVariant.Peer) Modifier.hangEnd(RaftSidebarItemMetrics.PointerAvatarPull) else Modifier)
                        .then(
                            // `md:pointer-fine:size-4`: with a mouse or trackpad the icon slot
                            // narrows to the 16dp icon, so a channel's name lands on the 40dp text
                            // axis. Something wider in it (an avatar) overhangs the slot evenly.
                            if (fine && wideRow != null && shape == RaftSidebarItemVariant.Default) {
                                Modifier.size(RaftSidebarItemMetrics.PointerIconBox, shape.leadingBox)
                            } else {
                                Modifier.size(shape.leadingBox)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (fine && wideRow != null && shape == RaftSidebarItemVariant.Default) {
                        Box(Modifier.wrapContentSize(unbounded = true), contentAlignment = Alignment.Center) { leading() }
                    } else {
                        leading()
                    }
                }
            }
            if (stackedSubtitle != null) {
                // SidebarItemContent `stacked`: the name over its second line.
                Column(Modifier.raftSlot("sidebar-item-content").weight(1f)) {
                    namedTitle(Modifier, rowStyle.copy(fontWeight = titleWeight), look.ink)
                    stackedSubtitle(Modifier, typography.footnote, subtitleInk)
                }
            } else Row(
                Modifier.raftSlot("sidebar-item-content").weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The title is measured first, so it keeps its width while the subtitle
                // (weighted) takes what is left: the subtitle gives way first.
                val titleStyle = rowStyle.copy(fontWeight = titleWeight)
                if (titleTrailing == null) {
                    // A single text: reading its own baseline lays out no children.
                    namedTitle(if (subtitle == null) Modifier.weight(1f) else Modifier.alignByBaseline(), titleStyle, look.ink)
                } else if (subtitle == null) {
                    RaftSidebarItemTitleGroup(Modifier.weight(1f), namedTitle, titleStyle, look.ink, titleTrailing, lines = null)
                } else {
                    // The subtitle sits on the group's first baseline, but this row never reads
                    // the group's line while it measures: that lays out the slot's badges before
                    // a reused list row is placed, which Compose 1.12 mishandles (Android crash
                    // 52b93946, "LayoutNode … not found in RectList" on the Members page; see
                    // [build.raft.designsystem.text.RaftCarriedBaseline]). The line is put
                    // together from the name's carried baseline and the slot's line as read once
                    // it was placed ([RaftSidebarItemTitleLines]).
                    val lines = remember { RaftSidebarItemTitleLines() }
                    RaftSidebarItemTitleGroup(Modifier.alignBy { lines.firstBaseline(it.measuredHeight) }, namedTitle, titleStyle, look.ink, titleTrailing, lines)
                }
                if (subtitle != null) {
                    RaftText(
                        subtitle,
                        modifier = Modifier.weight(1f).alignByBaseline(),
                        style = typography.footnote,
                        color = subtitleInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(shape.asideGap),
                    verticalAlignment = Alignment.CenterVertically,
                    content = trailing,
                )
            }
        }
    }
}

/**
 * The name and its slot ([RaftSidebarItem]'s `titleTrailing`) as one piece, centred on each other:
 * the slot is measured first, so only the name truncates. With [lines] it keeps what the row needs
 * to put the subtitle on the piece's first baseline without reading it while measuring.
 */
@Composable
private fun RaftSidebarItemTitleGroup(
    modifier: Modifier,
    titleText: @Composable (modifier: Modifier, style: TextStyle, ink: Color) -> Unit,
    style: TextStyle,
    ink: Color,
    titleTrailing: @Composable () -> Unit,
    lines: RaftSidebarItemTitleLines?,
) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        titleText(
            Modifier.weight(1f, fill = false).then(if (lines != null) Modifier.raftCarryFirstBaseline(lines.name) else Modifier),
            style,
            ink,
        )
        Box(if (lines != null) Modifier.raftSidebarSlotLine(lines) else Modifier, contentAlignment = Alignment.Center) { titleTrailing() }
    }
}

/**
 * The first baseline of a sidebar row's name-and-slot piece, as `Row` would merge it (the highest
 * of its parts' first baselines, each part centred in the piece), but from values that need no
 * layout while the row measures:
 *  - the name's own baseline and height, carried up as the name text measures (same pass);
 *  - the slot's first baseline (a badge's text), read when the slot is placed, never while it is
 *    measured; before that, and for a slot without text (an icon), the name's alone. A slot whose
 *    line moved from the one the row used lays the row out again.
 * Same pixels as reading the piece's line: a text badge's baseline sits about 1.5dp above the
 * name's (caption 12/16 centred beside body 16/24), so the subtitle keeps sitting on the badge's.
 */
@Stable
private class RaftSidebarItemTitleLines {
    val name = RaftCarriedBaseline()
    val slotBaseline = mutableIntStateOf(AlignmentLine.Unspecified)
    val slotHeight = mutableIntStateOf(0)

    fun firstBaseline(groupHeight: Int): Int {
        val nameLine =
            name.px.takeIf { it != AlignmentLine.Unspecified }?.let { Alignment.CenterVertically.align(name.heightPx, groupHeight) + it }
        val slotLine =
            slotBaseline.intValue.takeIf { it != AlignmentLine.Unspecified }?.let { Alignment.CenterVertically.align(slotHeight.intValue, groupHeight) + it }
        return when {
            nameLine == null -> slotLine ?: AlignmentLine.Unspecified
            slotLine == null -> nameLine
            else -> min(nameLine, slotLine)
        }
    }
}

/** Keeps the slot's height as it measures and its first baseline once it is placed (safe then). */
private fun Modifier.raftSidebarSlotLine(lines: RaftSidebarItemTitleLines): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        if (lines.slotHeight.intValue != placeable.height) lines.slotHeight.intValue = placeable.height
        layout(placeable.width, placeable.height) {
            placeable.place(0, 0)
            // Placed: its content is laid out as part of this placement, not ahead of it.
            val baseline = placeable[FirstBaseline]
            if (lines.slotBaseline.intValue != baseline) lines.slotBaseline.intValue = baseline
        }
    }

/**
 * A [glyph] for a sidebar row's leading slot (`SidebarItemIcon`), in the row's icon ink
 * (`foreground-hint`, `sticker-ink` when selected), at the row's icon size: 16dp, 20dp in
 * a [RaftSidebarItemVariant.Entry] row. Decorative. An app icon in that slot reads the
 * size the same way: [raftSidebarItemIconSize].
 */
@Composable
fun RaftSidebarItemIcon(glyph: RaftGlyph, modifier: Modifier = Modifier) {
    RaftGlyphIcon(glyph, modifier = modifier, size = raftSidebarItemIconSize())
}

/** The icon size of the enclosing sidebar row's leading slot (16dp; 20dp in an entry row). */
@Composable
@ReadOnlyComposable
fun raftSidebarItemIconSize(): Dp = LocalRaftSidebarItemIconSize.current

/**
 * A channel row: [RaftSidebarItem] led by the bare `hash` (the solid private lock, [RaftGlyph.Private], when [isPrivate]) in
 * `foreground-hint` (`SidebarItemChannelIcon`), then the name and its marks
 * ([RaftSidebarItemMarks]). Something unread or a mention turns a [RaftRowTone.Default]
 * row [RaftRowTone.Unread] (a 700 name); a muted or away tone stays. [trailing] goes
 * before the marks (a draft pencil, a status pixel); [titleTrailing] right after the name
 * (the activity-muted bell, a bridge badge). [onLongClick], [onLongClickLabel] and
 * [menuOpen] are [RaftSidebarItem]'s: press and hold opens the channel's menu.
 */
@Composable
fun RaftSidebarChannelItem(
    name: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    tone: RaftRowTone = RaftRowTone.Default,
    isPrivate: Boolean = false,
    unreadCount: Int = 0,
    threadCount: Int = 0,
    mentioned: Boolean = false,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    menuOpen: Boolean = false,
    titleTrailing: (@Composable () -> Unit)? = null,
) {
    RaftSidebarChannelItemLayout(
        titleText = { textModifier, style, ink ->
            RaftText(name, modifier = textModifier, style = style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        modifier = modifier.raftSlot("sidebar-item"),
        onClick = onClick,
        selected = selected,
        tone = tone,
        isPrivate = isPrivate,
        unreadCount = unreadCount,
        threadCount = threadCount,
        mentioned = mentioned,
        subtitle = subtitle,
        trailing = trailing,
        interactionSource = interactionSource,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        menuOpen = menuOpen,
        titleTrailing = titleTrailing,
    )
}

/** [RaftSidebarChannelItem] with a styled [name] (spans and their `localeList` kept). */
@Composable
fun RaftSidebarChannelItem(
    name: AnnotatedString,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    tone: RaftRowTone = RaftRowTone.Default,
    isPrivate: Boolean = false,
    unreadCount: Int = 0,
    threadCount: Int = 0,
    mentioned: Boolean = false,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    menuOpen: Boolean = false,
    titleTrailing: (@Composable () -> Unit)? = null,
) {
    RaftSidebarChannelItemLayout(
        titleText = { textModifier, style, ink ->
            RaftText(name, modifier = textModifier, style = style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        modifier = modifier.raftSlot("sidebar-item"),
        onClick = onClick,
        selected = selected,
        tone = tone,
        isPrivate = isPrivate,
        unreadCount = unreadCount,
        threadCount = threadCount,
        mentioned = mentioned,
        subtitle = subtitle,
        trailing = trailing,
        interactionSource = interactionSource,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        menuOpen = menuOpen,
        titleTrailing = titleTrailing,
    )
}

@Composable
private fun RaftSidebarChannelItemLayout(
    titleText: @Composable (modifier: Modifier, style: TextStyle, ink: Color) -> Unit,
    modifier: Modifier,
    onClick: (() -> Unit)?,
    selected: Boolean,
    tone: RaftRowTone,
    isPrivate: Boolean,
    unreadCount: Int,
    threadCount: Int,
    mentioned: Boolean,
    subtitle: String?,
    trailing: (@Composable RowScope.() -> Unit)?,
    interactionSource: MutableInteractionSource?,
    onLongClick: (() -> Unit)?,
    onLongClickLabel: String?,
    menuOpen: Boolean,
    titleTrailing: (@Composable () -> Unit)?,
) {
    val waiting = unreadCount > 0 || threadCount > 0 || mentioned
    val resolvedTone = if (tone == RaftRowTone.Default && waiting) RaftRowTone.Unread else tone
    val aside: @Composable RowScope.() -> Unit = {
        trailing?.invoke(this)
        RaftSidebarItemMarks(
            unreadCount = unreadCount,
            threadCount = threadCount,
            mentioned = mentioned,
            muted = tone == RaftRowTone.Muted,
        )
    }
    RaftSidebarItemLayout(
        titleText = titleText,
        modifier = modifier,
        onClick = onClick,
        selected = selected,
        tone = resolvedTone,
        subtitle = subtitle,
        leading = { RaftSidebarItemIcon(if (isPrivate) RaftGlyph.Private else RaftGlyph.Hash) },
        trailing = if (trailing != null || waiting) aside else null,
        interactionSource = interactionSource,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        menuOpen = menuOpen,
        titleTrailing = titleTrailing,
        variant = RaftSidebarItemVariant.Default,
        leadingSlot = "sidebar-item-channel-icon",
    )
}

/**
 * What waits in a place, at the end of a sidebar row (`SidebarItemAside`, `gap-1`):
 *
 * - [mentioned]: the yellow @ sticker ([RaftMentionMarker]) in place of the unread count;
 *   followed threads with new replies still show as a pink `[thread] N` count after it.
 * - Otherwise the pink unread count ([RaftUnreadCount]): `N`, `N · [thread] M`, or
 *   `[thread] M`.
 * - [muted]: no sticker. Something unread in a muted place is the gray status pixel the
 *   web Home draws, named [mutedUnreadDescription] for screen readers (raft-ui's quiet
 *   number is [RaftSidebarItemMeta]).
 *
 * Draws nothing when nothing waits. Pass localized [contentDescription]s from the app.
 */
@Composable
fun RaftSidebarItemMarks(
    unreadCount: Int,
    modifier: Modifier = Modifier,
    threadCount: Int = 0,
    mentioned: Boolean = false,
    muted: Boolean = false,
    mentionDescription: String? = "Mentions you",
    countDescription: String? =
        raftUnreadCountDescription(if (mentioned) 0 else unreadCount, threadCount),
    mutedUnreadDescription: String? = "Unread",
) {
    val hasUnread = unreadCount > 0 || threadCount > 0
    if (!hasUnread && !mentioned) return
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            muted && !mentioned ->
                RaftStatusDot(
                    variant = RaftStatusVariant.Default,
                    size = RaftStatusSize.Sm,
                    contentDescription = mutedUnreadDescription,
                )
            mentioned -> {
                RaftMentionMarker(contentDescription = mentionDescription)
                if (threadCount > 0) RaftUnreadCount(count = 0, threadCount = threadCount, contentDescription = countDescription)
            }
            else -> RaftUnreadCount(count = unreadCount, threadCount = threadCount, contentDescription = countDescription)
        }
    }
}

/**
 * Unread with no number (web `QuietUnreadDot`, botiverse/slock #11795): a conversation marked
 * unread with nothing countable, at the end of a sidebar row or among an Activity row's marks.
 * A square pixel, never a round dot: 6dp (`size-1.5`) with 2dp corners (`rounded-[2px]`) in
 * `foreground-hint` (`sticker-ink` on a selected sidebar row), and no ink edge (unlike
 * [RaftStatusDot]). An image to assistive technology, named by [contentDescription].
 */
@Composable
fun RaftQuietUnreadDot(contentDescription: String?, modifier: Modifier = Modifier) {
    val color = LocalRaftSidebarItemHint.current ?: RaftTheme.colors.foregroundHint
    Box(
        modifier
            .size(RaftQuietUnreadDotMetrics.Edge)
            .background(color, RoundedCornerShape(RaftQuietUnreadDotMetrics.Radius))
            .clearAndSetSemantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                    role = Role.Image
                }
            },
    )
}

/** [RaftQuietUnreadDot]'s pixel: `size-1.5 rounded-[2px]`. */
internal object RaftQuietUnreadDotMetrics {
    val Edge = 6.dp
    val Radius = 2.dp
}

/**
 * Quiet text at the end of a sidebar row (`SidebarItemMeta` / `SidebarMenuCount`): Space
 * Mono 12 tabular in `foreground-hint` (`sticker-ink` on a selected row), on the name's
 * baseline ([raftSidebarItemMetaBaseline]). Saved's count,
 * the unread number of a muted place, an agent's status word. [overflow]: how text wider than
 * the [modifier] allows ends (a status word that gives way to the name ends in an ellipsis).
 */
@Composable
fun RaftSidebarItemMeta(text: String, modifier: Modifier = Modifier, overflow: TextOverflow = TextOverflow.Clip) {
    RaftText(
        text,
        // Outermost, as a CSS translate moves the whole element (its bounds too).
        modifier = Modifier.raftSidebarItemMetaBaseline().then(modifier).raftSlot("sidebar-item-meta"),
        style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum"),
        color = LocalRaftSidebarItemHint.current ?: RaftTheme.colors.foregroundHint,
        maxLines = 1,
        overflow = overflow,
    )
}

/**
 * The grey count of a muted or not-joined channel (web ChannelRow `SidebarItemMeta` holding
 * `ChannelUnreadSegments`): the same segments as the pink [RaftUnreadCount], `5 · [thread] 1`, or
 * `[thread] 1` when only followed threads have new replies, in [RaftSidebarItemMeta]'s hint ink.
 * With no [threadCount] it is exactly [RaftSidebarItemMeta] with the bare count. Draws nothing for
 * 0 and 0. [contentDescription]: what a screen reader says (null reads the numbers as drawn).
 */
@Composable
fun RaftSidebarItemMetaCount(
    count: Int,
    threadCount: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val described =
        if (contentDescription != null) modifier.clearAndSetSemantics { this.contentDescription = contentDescription } else modifier
    if (threadCount <= 0) {
        if (count > 0) RaftSidebarItemMeta(raftUnreadCountText(count), described)
        return
    }
    val ink = LocalRaftSidebarItemHint.current ?: RaftTheme.colors.foregroundHint
    val style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    Row(
        // Outermost, as a CSS translate moves the whole element (its bounds too).
        modifier = Modifier.raftSidebarItemMetaBaseline().then(described).raftSlot("sidebar-item-meta"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (count > 0) {
            RaftText(raftUnreadCountText(count), style = style, color = ink, maxLines = 1)
            // `SidebarItemCountSeparator`: `mx-0.5 opacity-60`, decorative.
            RaftText(
                "\u00B7",
                modifier = Modifier.padding(horizontal = 2.dp).clearAndSetSemantics {},
                style = style,
                color = ink.copy(alpha = 0.6f),
                maxLines = 1,
            )
        }
        RaftConversationKindIcon(RaftConversationKindGlyph.Thread, size = 12.dp, color = ink, strokeWidth = 1.75f)
        Spacer(Modifier.width(2.dp))
        RaftText(raftUnreadCountText(threadCount), style = style, color = ink, maxLines = 1)
    }
}

/**
 * raft-ui SidebarGroupLabel: a plain group heading that doesn't collapse (the web settings
 * hub's Personal / Workspace / Resources, `SettingsSidebarList`). `px-5 pt-4 pb-0` (20dp from the
 * list's edges with the page's 8dp; nothing under it, the group's `py-2` list is the gap to its
 * first row), the
 * [title] in `text-footnote` 700 `foreground-hint`, sentence case as written; a heading in
 * semantics. It is [RaftSectionEyebrow] with the sidebar's padding.
 */
@Composable
fun RaftSidebarGroupLabel(title: String, modifier: Modifier = Modifier) {
    // With a mouse or trackpad on the glyph axis (`md:pointer-fine:px-(--sidebar-glyph-axis)`).
    // `md:pointer-fine:pt-2`: 8dp above the words, 26dp in all, where a finger gets `pt-4`.
    val fine = RaftTheme.pointerInput == RaftPointerInput.Fine
    val inset = if (fine) RaftSidebarPointerGlyphInset else 12.dp
    val top = if (fine) 8.dp else 16.dp
    RaftSectionEyebrow(title, modifier.raftSlot("sidebar-group-label").fillMaxWidth().raftSafeAreaHorizontalPadding().padding(start = inset, end = inset, top = top))
}

/**
 * raft-ui SidebarSectionHeader with its SidebarSectionDisclosure: the heading of a
 * collapsible group of rows (Pinned, Channels, a custom group).
 *
 * - `px-5 pt-4` (20dp from the list's edges with the page's 8dp), gap 8: 40dp tall at the
 *   default font scale; 26dp with a mouse or trackpad (`md:pointer-fine:pt-2`, no `pb-1.5`). With a mouse or trackpad it starts on the sidebar's glyph axis (16dp
 *   from the edge with the page's 8dp) and ends 18dp from it (raft-ui
 *   `md:pointer-fine:pl-(--sidebar-glyph-axis)`).
 * - The disclosure: a 14dp `chevron-right` (turned down when [expanded]; `size-3.5`),
 *   an optional [icon] (a custom group's emoji), the [title] in `text-footnote` 700 and
 *   [count] in Space Mono 12 tabular, all `foreground-hint`, 6dp apart. The whole header is
 *   one button (so a finger can hit it anywhere on it), with the expand / collapse action
 *   and state in semantics; the controls are buttons of their own on top of it.
 * - [countSeparator]: printed inside the count, straight after the title with no gap
 *   (web members page: `<SidebarSectionCount>{" · "}{count}</SidebarSectionCount>`, so
 *   "Humans · 11"). Null (the sidebar): the count stands 6dp after the title.
 * - [attention]: the pink status pixel (`SidebarSectionAttention`) of a collapsed group
 *   holding something unread, before the controls; hidden only while [expanded] (raft-ui
 *   0.57.1, #942: hiding it while a menu is open moved the controls sideways).
 * - [actions]: the group's controls (`SidebarSectionControls`): [RaftSidebarSectionAction]s,
 *   4dp apart with every input (raft-ui 0.57, #935). They overhang the 18dp line instead of
 *   growing the header (`-my-1`), and the last one's icon box, not its button, ends on the
 *   header's line: the row of them hangs 5dp past it (`-mr-icon-inset`, 0.56 #922), as the
 *   chevron starts on the other end. Pass only [RaftSidebarSectionAction]s.
 *   With a finger they always show, after the attention pixel. With a mouse or trackpad
 *   ([RaftPointerInput.Fine]) they show only while the header is hovered, holds keyboard
 *   focus (its own or a control's) or a control's menu is open (its `menuOpen`) or the
 *   header's [menuOpen] (web SidebarSectionControls on raft-ui 0.95: "show on section hover,
 *   keyboard focus or an open menu, always on touch"). Hidden they are transparent but keep
 *   their room, so a long title truncates before them either way and nothing moves as the
 *   pointer passes; they stay in the focus order and the accessibility tree.
 * - Press: the header lights up the whole row with the attention pixel and the controls,
 *   with `fill-medium` on the control radius (States: a text button lights up its hit
 *   area when pressed): its line with 6dp above and below, so the words sit in the middle
 *   of the fill (30dp at the default font scale). The 10dp above that is the gap between
 *   sections: still part of the target, never painted. Keyboard focus rings the same shape.
 * - Touch: [onLongClick] is the press and hold that opens the group's menu (the web's
 *   right-click menu on the header), named [onLongClickLabel]; it does not also toggle.
 *   While that menu is open pass [menuOpen] = true: the header stays pressed. Both need
 *   [onExpandedChange].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RaftSidebarSectionHeader(
    title: String,
    expanded: Boolean,
    onExpandedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    count: Int? = null,
    attention: Boolean = false,
    icon: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    menuOpen: Boolean = false,
    countSeparator: String? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val interactive = onExpandedChange != null
    val isFocused = raftIsFocused(source)
    val focused = interactive && isFocused
    val isPressed = raftIsPressed(source)
    val pressed = interactive && (isPressed || menuOpen)
    val showAttention = attention && !expanded
    // The controls with a mouse or trackpad show only while the header is hovered, holds
    // keyboard focus or one of them has its menu open; with a finger always (web
    // SidebarSectionControls, raft-ui 0.95). Hidden, they keep their room and stay in the
    // accessibility tree and the focus order: focus on one shows them.
    val fine = RaftTheme.pointerInput == RaftPointerInput.Fine
    val hoverSource = remember { RaftDirectInteractionSource() }
    val hovered = raftIsHovered(hoverSource)
    var focusWithin by remember { mutableStateOf(false) }
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val openMenus = remember { RaftSidebarSectionOpenMenus() }
    val actionsShown = !fine || hovered || (focusWithin && keyboard) || menuOpen || openMenus.count > 0
    val hint = colors.foregroundHint
    val lineHeight = 18.dp
    // The whole header is the disclosure's target, and its press fill and focus ring cover it
    // all, the attention pixel and the controls included, on the rows' rounded shape: lit only
    // up to the trailing box, the fill stopped short of the controls (artin, 2026-11-04). The
    // controls are buttons of their own on top, so a tap on one never toggles the section.
    // The fill and the ring paint only the header's line with `pb-1.5` (6dp) on both sides of
    // it, so the words sit in the middle; the rest of `pt-4` above (10dp) is the gap between
    // sections, still part of the target but never painted (artin, 2026-11-04: lit from the
    // top of the gap, the words sat low in the fill).
    Row(
        modifier.raftSlot("sidebar-section-header")
            .fillMaxWidth()
            .raftSafeAreaHorizontalPadding()
            .raftPointerHover(hoverSource)
            // Focus on the header's button or on any control in it (`:focus-within`).
            .onFocusChanged { focusWithin = it.hasFocus }
            .then(
                if (onExpandedChange != null) {
                    val toggle = { onExpandedChange(!expanded) }
                    Modifier
                        .then(
                            if (onLongClick != null) {
                                Modifier
                                    .combinedClickable(
                                        interactionSource = source,
                                        indication = null,
                                        role = Role.Button,
                                        onLongClickLabel = onLongClickLabel,
                                        onLongClick = onLongClick,
                                        onClick = toggle,
                                    )
                                    .raftSecondaryClick(onSecondaryClick = onLongClick)
                            } else {
                                Modifier.clickable(
                                    interactionSource = source,
                                    indication = null,
                                    role = Role.Button,
                                    onClick = toggle,
                                )
                            },
                        )
                        .semantics {
                            if (expanded) {
                                collapse { onExpandedChange(false); true }
                            } else {
                                expand { onExpandedChange(true); true }
                            }
                        }
                } else {
                    Modifier
                },
            )
            // Below the gap: the ring and the fill paint only the line and its 6dp.
            .padding(top = if (fine) RaftSidebarSectionHeaderPointerGap else RaftSidebarSectionHeaderGap)
            .raftFocusRing(focused, RaftRadius.Control, colors)
            .raftPressOverlay(pressed, colors.fillMedium, RaftRadius.Control)
            // `px-5` (raft-ui 0.49, #815): the words 12dp inside the fill, 20dp from the list's
            // edges with the page's 8dp, on the rows' content edge. With a mouse or trackpad
            // the start is the sidebar's glyph axis (`pl-(--sidebar-glyph-axis)`: the 16dp page
            // inset, 8dp inside the page's 8dp), and the end 18dp from the edge (`pr-[...+10px]`
            // with no classic scrollbar).
            .padding(
                start = if (fine) RaftSidebarPointerGlyphInset else 12.dp,
                end = if (fine) RaftSidebarSectionHeaderPointerEnd else 12.dp,
                top = if (fine) RaftSidebarSectionHeaderPointerInset else RaftSidebarSectionHeaderInset,
                bottom = if (fine) RaftSidebarSectionHeaderPointerInset else RaftSidebarSectionHeaderInset,
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalRaftContentColor provides hint) {
                    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                        RaftGlyphIcon(
                            RaftGlyph.ChevronRight,
                            modifier = Modifier.rotate(if (expanded) 90f else 0f),
                            size = 14.dp,
                        )
                    }
                    if (icon != null) Box(contentAlignment = Alignment.Center) { icon() }
                }
                val countText = count?.let { (countSeparator ?: "") + it }
                val countStyle = typography.monoMeta.copy(fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
                val titleText: @Composable (Modifier) -> Unit = { titleModifier ->
                    RaftText(
                        title,
                        modifier = titleModifier,
                        style = typography.footnote.copy(fontWeight = FontWeight.Bold),
                        color = hint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // raft-ui slot names, for the visual-testing component comparison.
                val countModifier = Modifier.raftSlot("sidebar-section-count")
                if (countSeparator != null) {
                    Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
                        titleText(Modifier.raftSlot("sidebar-section-title").weight(1f, fill = false))
                        if (countText != null) RaftText(countText, modifier = countModifier, style = countStyle, color = hint, maxLines = 1)
                    }
                } else {
                    titleText(Modifier.raftSlot("sidebar-section-title").weight(1f, fill = false))
                    if (countText != null) RaftText(countText, modifier = countModifier, style = countStyle, color = hint, maxLines = 1)
                }
            }
        }
        // The trailing box (`min-w-4.5`): the attention pixel, then the controls.
        if ((attention && !expanded) || actions != null) {
            Row(
                Modifier.raftSlot("sidebar-section-trailing").widthIn(min = 18.dp).overhang(lineHeight),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showAttention) RaftStatusDot(variant = RaftStatusVariant.Accent, size = RaftStatusSize.Md)
                if (actions != null) {
                    CompositionLocalProvider(LocalRaftSidebarSectionOpenMenus provides openMenus) {
                        Row(
                            Modifier
                                .raftSlot("sidebar-section-controls")
                                .hangEnd(RaftSidebarSectionActionIconInset)
                                .alpha(if (actionsShown) 1f else 0f)
                                .semantics { this[RaftSidebarSectionActionsShown] = actionsShown },
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = actions,
                        )
                    }
                }
            }
        }
    }
}

/** `pb-1.5`: the header's fill reaches this far below and above its line. */
private val RaftSidebarSectionHeaderInset = 6.dp

/** The rest of `pt-4` (16dp) above the fill: the gap between sections, tappable but unpainted. */
private val RaftSidebarSectionHeaderGap = 16.dp - RaftSidebarSectionHeaderInset

/**
 * With a mouse or trackpad the header is 26dp (raft-ui `md:pointer-fine:pt-2` with no `pb-1.5`:
 * 8dp over the 18dp line). The app keeps its fill even around the words (artin, 2026-11-04):
 * 3dp above and below the line, under a 2dp gap, so the words sit 3dp higher than on the web
 * and the header is as tall.
 */
private val RaftSidebarSectionHeaderPointerInset = 3.dp

/** With a mouse or trackpad, the gap above the fill: 26dp in all with the 18dp line. */
private val RaftSidebarSectionHeaderPointerGap = 2.dp

/**
 * With a mouse or trackpad, from the page's 8dp to the sidebar's glyph axis
 * (`--sidebar-glyph-axis`: the 16dp `--page-inset` from the sidebar's edge, styles.css).
 */
private val RaftSidebarPointerGlyphInset = 8.dp

/**
 * With a mouse or trackpad, from the page's 8dp to a header's end: raft-ui
 * `md:pointer-fine:pr-[calc(max(0px,calc(8px-var(--scrollbar-size,0px)))+10px)]`, 18dp from the
 * sidebar's edge with no classic scrollbar.
 */
private val RaftSidebarSectionHeaderPointerEnd = 10.dp

/** How many of a header's controls have their menu open: the header keeps them shown meanwhile. */
private class RaftSidebarSectionOpenMenus {
    var count by mutableStateOf(0)
}

/** The [RaftSidebarSectionOpenMenus] of the header around a [RaftSidebarSectionAction]. */
private val LocalRaftSidebarSectionOpenMenus = staticCompositionLocalOf<RaftSidebarSectionOpenMenus?> { null }

/** Whether a header's controls are shown (tests); hidden they keep their room and their semantics. */
internal val RaftSidebarSectionActionsShown = SemanticsPropertyKey<Boolean>("RaftSidebarSectionActionsShown")

/**
 * A group header's control (`SidebarSectionControl`: ghost, `h-6 min-w-6`, raft-ui 0.55 #916):
 * a 24dp [RaftIconButton] [RaftButtonVariant.Ghost] with a 14dp [glyph], named by [tooltip]
 * (Title Case: "Sort Channels", "Create Channel"). Sort is [RaftGlyph.ArrowUpDown] (or
 * [RaftGlyph.ArrowDownUp]), create [RaftGlyph.Plus].
 *
 * - Ink (0.56 #922): at rest the title's `foreground-hint`, so the header reads as one label;
 *   `foreground` under the pointer, pressed, in keyboard focus or with [menuOpen].
 * - [menuOpen]: what it opens is open (`data-popup-open`): the ghost fill stays
 *   (`fill-medium`).
 * - Touch target: 44dp high and 10dp past its edges; between two controls 4dp apart the
 *   nearer one takes a tap in the gap, so the areas meet in its middle (0.57 #935).
 */
@Composable
fun RaftSidebarSectionAction(
    glyph: RaftGlyph,
    tooltip: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    menuOpen: Boolean = false,
) {
    RaftSidebarSectionAction(tooltip = tooltip, onClick = onClick, modifier = modifier, enabled = enabled, menuOpen = menuOpen) {
        RaftGlyphIcon(glyph, size = RaftSidebarSectionActionIconSize)
    }
}

/**
 * [RaftSidebarSectionAction] with any [icon] (an app icon the module has no [RaftGlyph]
 * for), drawn in a 14dp box in the control's ink ([LocalRaftContentColor]: `foreground-hint`
 * at rest, `foreground` when active, `foreground-disabled` when not [enabled]). Size the icon
 * 14dp or let it fill the box.
 */
@Composable
fun RaftSidebarSectionAction(
    tooltip: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    menuOpen: Boolean = false,
    icon: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val source = remember { RaftDirectInteractionSource() }
    val hovered = raftIsHovered(source)
    val pressed = raftIsPressed(source)
    val focused = raftIsFocused(source)
    val active = hovered || pressed || focused || menuOpen
    // An open menu keeps the header's controls shown with a mouse, after the pointer has left.
    val openMenus = LocalRaftSidebarSectionOpenMenus.current
    if (menuOpen && openMenus != null) {
        DisposableEffect(openMenus) {
            openMenus.count += 1
            onDispose { openMenus.count -= 1 }
        }
    }
    RaftSizedIconButton(
        onClick = onClick,
        tooltip = tooltip,
        box = 24.dp,
        glyph = RaftSidebarSectionActionIconSize,
        modifier = modifier,
        variant = RaftButtonVariant.Ghost,
        enabled = enabled,
        interactionSource = source,
        open = menuOpen,
    ) {
        val ink = if (!enabled) LocalRaftContentColor.current else if (active) colors.foreground else colors.foregroundHint
        CompositionLocalProvider(LocalRaftContentColor provides ink) {
            Box(Modifier.size(RaftSidebarSectionActionIconSize), contentAlignment = Alignment.Center) { icon() }
        }
    }
}

/** `SidebarSectionControl` `[&_svg:not([class*='size-'])]:size-3.5`. */
private val RaftSidebarSectionActionIconSize = 14.dp

/** `--icon-inset`: (24 - 14) / 2, the empty part of the control past its icon. */
private val RaftSidebarSectionActionIconInset = 5.dp

/**
 * Lays the content out at its own width but reports [hang] less, so it overhangs the end of
 * its slot by [hang] (CSS negative end margin; mirrored in RTL).
 */
private fun Modifier.hangEnd(hang: Dp): Modifier =
    layout { measurable, constraints ->
        val extra = hang.roundToPx()
        val placeable = measurable.measure(constraints.copy(maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + extra else constraints.maxWidth))
        layout((placeable.width - extra).coerceAtLeast(0), placeable.height) {
            placeable.placeRelative(0, 0)
        }
    }

/**
 * Lays the content out at its own height but reports [height] (padding included in the
 * modifiers before it), centring the content on it: CSS negative block margins, so a
 * 28dp control sits on an 18dp line without growing the row.
 */
private fun Modifier.overhang(height: Dp): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val reported = height.roundToPx()
        layout(placeable.width, reported) {
            placeable.place(0, (reported - placeable.height) / 2)
        }
    }
