package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiComponentTokens
import build.raft.designsystem.tokens.RaftUiThemeColors

/** raft-ui ListRow `variant`. */
enum class RaftListRowVariant(
    /** Where the hairline above a row starts (`--list-row-rule-start`); null: no lines. */
    internal val ruleStart: Dp?,
    /** The least height under a fine pointer (a mouse or trackpad). */
    internal val minHeight: Dp,
    /** The least height with a finger (raft-ui `list-row.min-height`). */
    internal val touchMinHeight: Dp = minHeight,
    /** The padding above and below the content under a mouse or trackpad (`py-list-row-inset` on Default, `py-3` otherwise). */
    internal val paddingY: Dp = RaftListRowPaddingY,
    /** The padding above and below the content with a finger (`py-list-row-inset` on Default, `py-3` otherwise). */
    internal val touchPaddingY: Dp = RaftListRowPaddingY,
) {
    /**
     * A conversation, a person or an agent: a 35dp leading block. raft-ui 0.117.0 (raft-design #1658)
     * `min-h-list-row py-list-row-inset`: at least 56dp with a finger, no minimum height under a
     * mouse or trackpad, 8dp above and below its content with every pointer.
     */
    Default(
        ruleStart = 63.dp,
        minHeight = RaftUiComponentTokens.Fine.listRowMinHeight,
        touchMinHeight = RaftUiComponentTokens.Touch.listRowMinHeight,
        paddingY = RaftUiComponentTokens.Fine.listRowInset,
        touchPaddingY = RaftUiComponentTokens.Touch.listRowInset,
    ),

    /** A setting: title (and its consequence), then a value and a chevron, or a switch. */
    Plain(16.dp, 0.dp),

    /** A shortcut into another page (Search, Activity): a 20dp icon and a name. No lines. */
    Entry(null, 0.dp),
}

/**
 * The type of a [RaftListRow]'s title and subtitle.
 */
enum class RaftListRowText {
    /** raft-ui ListRow: title `text-body` 16/24 semibold, subtitle Space Mono 12/16 ink-3. */
    Default,

    /**
     * The web members page row (`ChannelMemberRow`: `MEMBER_ROW_TITLE_CLASS` /
     * `MEMBER_ROW_SUB_CLASS`): title `text-subhead` 15/20 semibold, subtitle `text-caption`
     * 12/16 ink-3 in the sans face (a role, a description or an agent's activity, not a
     * machine label).
     */
    Member,
}

/** What the place is to the person (raft-ui `RowTone`). */
enum class RaftRowTone {
    Default,

    /** Something waits: bold title, the preview in `foreground`, a pink count. */
    Unread,

    /** The person muted it: the title in `foreground-muted`, a gray count in the meta. */
    Muted,

    /** The person hasn't joined yet: title and preview in `foreground-hint`. */
    Away,
}

/**
 * An action's risk (raft-ui 0.87.0 `RiskTone`): an action row in a danger zone (Archive, Leave,
 * Delete at the end of a channel's details) colors its title and its leading icon. Nothing else
 * changes: the description, the value, the chevron and the hover and press fills stay as on any row.
 */
enum class RaftRiskTone {
    /** It interrupts but can be undone: `warning-strong`. */
    Warning,

    /** It cannot be undone: `danger-strong`. */
    Danger,
}

/** The row's three inks (`--list-row-ink*`), decided once on the row and read by its parts. */
@Immutable
data class RaftListRowInks(
    /** Title. */
    val ink: Color,
    /** Description / preview. */
    val ink2: Color,
    /** Meta, subtitle, value, icons, chevron. */
    val ink3: Color,
    val titleWeight: FontWeight,
    /** An action's risk ink ([RaftRiskTone]): the title and the leading icon; null on a row without one. */
    val riskInk: Color? = null,
)

/**
 * A disabled row ignores its tone and risk: everything is `foreground-disabled`. Only an
 * [interactive] row takes a [risk] (a display-only row has no action, so no risk).
 */
internal fun raftListRowInks(
    tone: RaftRowTone,
    enabled: Boolean,
    colors: RaftUiThemeColors,
    risk: RaftRiskTone? = null,
    interactive: Boolean = true,
): RaftListRowInks {
    if (!enabled) {
        val d = colors.foregroundDisabled
        return RaftListRowInks(d, d, d, FontWeight.SemiBold)
    }
    val base = RaftListRowInks(colors.foreground, colors.foregroundMuted, colors.foregroundHint, FontWeight.SemiBold)
    val toned = when (tone) {
        RaftRowTone.Default -> base
        RaftRowTone.Unread -> base.copy(ink2 = colors.foreground, titleWeight = FontWeight.Bold)
        RaftRowTone.Muted -> base.copy(ink = colors.foregroundMuted)
        RaftRowTone.Away -> base.copy(ink = colors.foregroundHint, ink2 = colors.foregroundHint)
    }
    val riskInk =
        when (risk.takeIf { interactive }) {
            RaftRiskTone.Warning -> colors.warningStrong
            RaftRiskTone.Danger -> colors.dangerStrong
            null -> null
        }
    return if (riskInk == null) toned else toned.copy(ink = riskInk, riskInk = riskInk)
}

/** The inks of the enclosing [RaftListRow], for parts placed in its slots. */
val LocalRaftListRowInks = staticCompositionLocalOf<RaftListRowInks?> { null }

/** raft-ui `ListRowIcon` sizes. */
object RaftListRowIconSize {
    /** A list row's leading icon (`[&>svg]:size-5`). */
    val Default: Dp = 20.dp

    /**
     * An action row's leading icon: an interactive row that is one action ([RaftListRow]'s
     * `action`, raft-ui 0.102.21 `data-action`) or has a risk (raft-design #1296, `size-4.5`). A
     * row that does one thing is a labelled `lg` button, so it takes that button's 18px icon, not
     * a list row's 20px.
     */
    val Action: Dp = 18.dp
}

/**
 * The leading icon size of a [RaftListRow] (raft-design #1296): [RaftListRowIconSize.Action] on an
 * interactive row with a [risk], disabled or not (so the row doesn't shift when it greys);
 * [RaftListRowIconSize.Default] on every other row, a display-only one with a risk included.
 */
internal fun raftListRowIconSize(risk: RaftRiskTone?, interactive: Boolean, action: Boolean = false): Dp =
    if (interactive && (action || risk != null)) RaftListRowIconSize.Action else RaftListRowIconSize.Default

/**
 * The size to draw a [RaftListRow]'s leading icon at, read inside its `leading` slot (web
 * `ListRowIcon` sizes its svg from the row). Outside a row: [RaftListRowIconSize.Default].
 */
val LocalRaftListRowIconSize = staticCompositionLocalOf { RaftListRowIconSize.Default }

/**
 * raft-ui ListRowGroup, the inset list: rows flush inside one card (`layer-card`, 1dp
 * `line-hairline` border the rows sit inside, container radius, clipped, no padding of
 * its own), so a selected row's wash follows the corners. Give every row after the first `divider = true`.
 * Provides `layer-card` as [LocalRaftSurfaceColor].
 */
@Composable
fun RaftListRowGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    CompositionLocalProvider(LocalRaftSurfaceColor provides colors.layerCard) {
        Column(
            modifier
                // raft-ui's slot name, for the visual-testing component comparison.
                .raftSlot("list-row-group")
                // An inset card is content: it stays out of the horizontal safe area, and its
                // rows (which consume it here) do not pad it again.
                .raftSafeAreaHorizontalPadding()
                .clip(shape)
                .background(colors.layerCard, shape)
                .border(RaftStroke.Hairline, colors.lineHairline, shape)
                // CSS `border` takes its own 1px: the rows sit inside it, so a selected row's
                // wash never runs under the (translucent) hairline and tints it info-blue.
                .padding(RaftStroke.Hairline)
                // ...and are clipped to the padding box's inner radius, as CSS clips them.
                .clip(RoundedCornerShape(RaftRadius.Container - RaftStroke.Hairline)),
            content = content,
        )
    }
}

/**
 * raft-ui 0.8.0 ListRow (and the AvatarListRow of the web pages): one row of a list, the
 * whole row the target. `px-4 py-3`, gap 12, items centred ([alignTop] puts the leading
 * and trailing parts on the first line, raft `align=start`). A [RaftListRowVariant.Plain] row
 * centres them on the whole row too, description or not (raft-ui 0.21.1).
 *
 * - [leading]: a 35dp avatar or tile, or an icon (drawn in ink-3) at [LocalRaftListRowIconSize]:
 *   20dp, 18dp on an action row with a [risk].
 * - Text column: [title] 16/24 semibold on one line (bold when [RaftRowTone.Unread]) with
 *   [titleTrailing] right after the name (6dp; a Bot badge; the name truncates first) and
 *   [meta] (the time, Space Mono 12 ink-3) at the end; [subtitle] on its own line in Space
 *   Mono 12 ink-3, 2dp under the title (4dp with [alignTop]); [description] (the preview,
 *   or a setting's consequence with [wrapDescription], up to [descriptionMaxLines]) in 14/20 ink-2, then at most one
 *   [badge] at the end of that line.
 * - [trailing]: a value and chevron ([RaftListRowValue], [RaftListRowChevron]), a switch,
 *   or a 32dp button, centred, 6dp apart.
 * - [saveStatus]: a settings row whose switch applies at once shows a failure ([RaftSaveStatus])
 *   4dp under the description; while [RaftSaveStatusState.Idle] it takes no room, so the row is
 *   as tall as one without it, and a failure grows the row by its line (raft-ui 0.84.0).
 * - [divider] draws the hairline above the row, from where the text starts (63dp) in the
 *   default variant and from the edge (16dp) in [RaftListRowVariant.Plain]; entry rows
 *   never have one.
 * - [attached] (raft-ui 0.84.0): the row belongs to the setting in the row above it, in the same
 *   [RaftListRowGroup] (quiet hours' times under Quiet hours, a font size's preview under it). It
 *   draws no hairline above it whatever [divider] says (a hairline says "another setting"), and a
 *   [RaftListRowVariant.Plain] one has no top padding, so only the row above's 12dp bottom inset
 *   sits between them. An interactive one keeps the control height as its least, so it stays a
 *   44dp target. The row above keeps its height; the row after draws its hairline as usual.
 *
 * [risk] (raft-ui 0.87.0): an action row's risk colors its title and its [leading] icon
 * `warning-strong` (it can be undone) or `danger-strong` (it cannot); only an interactive row
 * takes it, and a disabled row greys it as every tone. Its leading icon is 18dp, not 20dp
 * (raft-ui 0.102.2, raft-design #1296), disabled too: draw it at [LocalRaftListRowIconSize].
 *
 * [text]: [RaftListRowText.Member] sets the title and subtitle as the web members page does.
 *
 * [titleMaxLines]: a setting's title wraps to this many lines before it truncates (a long
 * label, or its zh / ja translation, as the web's `ListRowTitle` wraps); conversation rows keep 1.
 *
 * [titleCopyText] / [subtitleCopyText]: a long press on the title / subtitle copies that text
 * ([raftCopyable]; a member's name, an `@handle`); the row's tap still opens. Null (default):
 * not copyable.
 *
 * States (States, ListRow): [onClick] = null is a display-only row (no hover, press or
 * focus; its controls are the targets). A mouse or trackpad hover lays `fill-subtle` over the
 * whole row, press `fill-medium`; keyboard
 * focus draws a 2dp inset `foreground` outline (rows touch their group's edge).
 * [selected] is the item open beside the list: an `info-soft` wash, no border, no press
 * overlay, and `selected` in semantics; the wash (over the surface under it) becomes
 * [LocalRaftSurfaceColor] for the row's parts. [menuOpen]: the row's menu (long press, ⋯) is open:
 * `fill-row-open` (raft-ui 0.13), under a selection. [enabled] = false greys every part and drops the tone, and the fill stays.
 * A selected or disabled row never shows its [badge] (no count or @).
 */
@Composable
fun RaftListRow(
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    variant: RaftListRowVariant = RaftListRowVariant.Default,
    tone: RaftRowTone = RaftRowTone.Default,
    risk: RaftRiskTone? = null,
    /**
     * The row is one action (raft-ui 0.102.21 ListRow `action`): its leading icon is 18dp, a
     * labelled `lg` button's, whatever its [risk]. Pass it on every row of an actions card (Stop
     * agent, Restart, Archive, Leave, Delete) so their icons match.
     */
    action: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
    divider: Boolean = false,
    meta: String? = null,
    subtitle: String? = null,
    description: String? = null,
    wrapDescription: Boolean = false,
    descriptionMaxLines: Int = Int.MAX_VALUE,
    alignTop: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    badge: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    menuOpen: Boolean = false,
    text: RaftListRowText = RaftListRowText.Default,
    titleCopyText: String? = null,
    subtitleCopyText: String? = null,
    titleTrailing: (@Composable () -> Unit)? = null,
    saveStatus: RaftSaveStatusState? = null,
    titleMaxLines: Int = 1,
    attached: Boolean = false,
    /**
     * A description with marks of its own (an [appendRaftTextLink] at its end, web
     * `ListRowDescription` children); wins over [description] and wraps like it under [wrapDescription].
     */
    richDescription: AnnotatedString? = null,
    /**
     * A mark before the title on its line, 8dp before it (an Artifact's type chip, web
     * `ArtifactTitleLine` in the Artifacts home page's list row); centred on the title row.
     */
    titleLeading: (@Composable () -> Unit)? = null,
    /**
     * Custom subtitle slot (e.g. a single-line row where only one segment truncates while a
     * trailing timestamp stays whole); wins over [subtitle], ignores [subtitleCopyText], and owns
     * its own text style and color (read [LocalRaftListRowInks] if matching the row inks).
     */
    subtitleContent: (@Composable () -> Unit)? = null,
    /**
     * Hold the press fill after the finger lifts (raft-ui 0.112.1 ListRow `pressed`): the row's
     * action was chosen and the surface it sits in closes a moment later, so the tap shows on the
     * row it landed on.
     */
    pressed: Boolean = false,
    /**
     * Web `@max-lg:flex-wrap` + `@max-lg:basis-full` on plain settings rows (`512.dp` = `32rem`):
     * when the row's width inside its group is narrower than this threshold, [trailing] wraps onto
     * its own full-width line `12.dp` (`gap-3`) below the body instead of squeezing beside it.
     */
    wrapTrailingBelowWidth: Dp? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val interactive = onClick != null
    // raft-ui 0.112.1 (#1588): a finger's press shows on touch-down, not after the tap timeout.
    var touchPressed by remember { mutableStateOf(false) }
    val inks = raftListRowInks(tone, enabled, colors, risk, interactive)
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    // Hover lays the subtle tier, press the medium tier; a selected, disabled or display-only
    // row takes neither. An open menu keeps the hover fill (`fill-row-open` = `fill-subtle`), also
    // while the finger that opened it is still down (`not-data-popup-open:data-pressing`).
    val overlay =
        rememberRaftStateOverlay(
            source,
            RaftHoverTier.Subtle,
            enabled = enabled && (interactive || menuOpen),
            selected = selected,
            highlighted = menuOpen,
            pressing = interactive && !menuOpen && (pressed || touchPressed),
        )
    val isFocused = raftIsFocused(source)
    val focused = interactive && enabled && isFocused
    val ruleStart = variant.ruleStart
    val pointer = RaftTheme.pointerInput
    val showBadge = badge != null && enabled && !selected
    // raft-ui 0.21.1 (#703, a control and its label): a plain row's ends centre on the whole row,
    // with or without a description, as every other row's do; [alignTop] alone puts them on top.
    val align = if (alignTop) Alignment.Top else Alignment.CenterVertically
    val surface = if (selected) colors.infoSoft.compositeOver(RaftTheme.surfaceColor) else RaftTheme.surfaceColor
    CompositionLocalProvider(
        LocalRaftListRowInks provides inks,
        LocalRaftContentColor provides inks.ink3,
        LocalRaftSurfaceColor provides surface,
    ) {
        val outerRowModifier =
            modifier.raftSlot("list-row")
                .fillMaxWidth()
                .heightIn(min = raftListRowMinHeight(variant, attached, interactive, RaftTheme.controls.height, pointer))
                .then(if (selected) Modifier.background(colors.infoSoft).semantics { this.selected = true } else Modifier)
                .raftStateOverlay(overlay, 0.dp)
                .raftInsetFocusOutline(focused, colors.foreground)
                .then(
                    if (onClick != null) {
                        Modifier.raftPointerHover(source).raftTouchPress(enabled) { touchPressed = it }.clickable(
                            interactionSource = source,
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    },
                )
                // The washes above run edge to edge; the content (and the divider, which starts
                // where the text starts) stays out of the horizontal safe area.
                .raftSafeAreaHorizontalPadding()
                .then(if (divider && !attached && ruleStart != null) Modifier.topHairline(colors.lineHairline, ruleStart) else Modifier)
        val innerPaddingModifier =
            Modifier.padding(
                start = 16.dp,
                end = 16.dp,
                top = raftListRowTopPadding(variant, attached, pointer),
                bottom = raftListRowPaddingY(variant, pointer),
            )
        val leadingAndBody: @Composable RowScope.() -> Unit = {
            if (leading != null) {
                Box(Modifier.raftSlot("list-row-icon"), contentAlignment = Alignment.Center) {
                    // A risk colors the leading icon too (`--list-row-risk-ink`) and makes it 18dp
                    // (raft-design #1296); an avatar ignores both.
                    CompositionLocalProvider(
                        LocalRaftContentColor provides (inks.riskInk ?: inks.ink3),
                        LocalRaftListRowIconSize provides raftListRowIconSize(risk, interactive, action),
                    ) { leading() }
                }
            }
            Column(Modifier.raftSlot("list-row-body").weight(1f), verticalArrangement = Arrangement.spacedBy(if (alignTop) 4.dp else 2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val titleStyle = (if (text == RaftListRowText.Member) typography.subhead else typography.body).copy(fontWeight = inks.titleWeight)
                    titleLeading?.invoke()
                    if (titleTrailing == null) {
                        RaftText(
                            title,
                            modifier = Modifier.raftSlot("list-row-title").weight(1f).raftCopyable(titleCopyText),
                            style = titleStyle,
                            color = inks.ink,
                            maxLines = titleMaxLines.coerceAtLeast(1),
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        // The name and what follows it (a Bot badge), 6dp apart: the slot is
                        // measured first, so only the name truncates.
                        Row(
                            Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RaftText(
                                title,
                                modifier = Modifier.raftSlot("list-row-title").weight(1f, fill = false).raftCopyable(titleCopyText),
                                style = titleStyle,
                                color = inks.ink,
                                maxLines = titleMaxLines.coerceAtLeast(1),
                                overflow = TextOverflow.Ellipsis,
                            )
                            titleTrailing()
                        }
                    }
                    if (meta != null) RaftListRowMeta(meta)
                }
                if (subtitleContent != null) {
                    subtitleContent()
                } else if (subtitle != null) {
                    RaftText(
                        subtitle,
                        modifier = Modifier.raftCopyable(subtitleCopyText),
                        style = if (text == RaftListRowText.Member) typography.caption else typography.monoMeta,
                        color = inks.ink3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (description != null || richDescription != null || showBadge) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (richDescription != null) {
                            RaftText(
                                richDescription,
                                modifier = Modifier.weight(1f),
                                style = typography.callout,
                                color = inks.ink2,
                                maxLines = if (wrapDescription) descriptionMaxLines.coerceAtLeast(1) else 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else if (description != null) {
                            RaftText(
                                description,
                                modifier = Modifier.weight(1f),
                                style = typography.callout,
                                color = inks.ink2,
                                maxLines = if (wrapDescription) descriptionMaxLines.coerceAtLeast(1) else 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (showBadge) badge?.invoke()
                    }
                }
                if (saveStatus != null) {
                    // A failure 4dp under the description (the body's gap plus what it lacks); idle, nothing.
                    val bodyGap = if (alignTop) 4.dp else 2.dp
                    RaftSaveStatus(saveStatus, Modifier.padding(top = RaftSaveStatusDefaults.Gap - bodyGap))
                }
            }
        }

        if (trailing != null && wrapTrailingBelowWidth != null) {
            BoxWithConstraints(outerRowModifier) {
                if (maxWidth < wrapTrailingBelowWidth) {
                    Column(
                        modifier = Modifier.fillMaxWidth().then(innerPaddingModifier),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = align,
                            content = leadingAndBody,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = trailing,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().then(innerPaddingModifier),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = align,
                    ) {
                        leadingAndBody()
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = trailing)
                    }
                }
            }
        } else {
            Row(
                outerRowModifier.then(innerPaddingModifier),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = align,
            ) {
                leadingAndBody()
                if (trailing != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = trailing)
                }
            }
        }
    }
}

/** raft-ui ListRow `py-3`: the padding above and below a row's content unless its variant sets its own. */
private val RaftListRowPaddingY = 12.dp

/**
 * The least height of a [RaftListRow] under [pointer] (a default row is 56dp by touch, no floor
 * (0dp) under a mouse or trackpad): an attached interactive plain row stays a [controlHeight] target.
 */
internal fun raftListRowMinHeight(
    variant: RaftListRowVariant,
    attached: Boolean,
    interactive: Boolean,
    controlHeight: Dp,
    pointer: RaftPointerInput = RaftPointerInput.Touch,
): Dp {
    val least = if (pointer == RaftPointerInput.Fine) variant.minHeight else variant.touchMinHeight
    return if (attached && interactive && variant == RaftListRowVariant.Plain) maxOf(least, controlHeight) else least
}

/** The padding above and below a [RaftListRow]'s content under [pointer]: a default row's 8dp (`list-row.inset`) on every pointer, else 12dp. */
internal fun raftListRowPaddingY(variant: RaftListRowVariant, pointer: RaftPointerInput = RaftPointerInput.Touch): Dp =
    if (pointer == RaftPointerInput.Fine) variant.paddingY else variant.touchPaddingY

/** The padding above a [RaftListRow]'s content: none for an attached plain row (it follows the row it belongs to). */
internal fun raftListRowTopPadding(
    variant: RaftListRowVariant,
    attached: Boolean,
    pointer: RaftPointerInput = RaftPointerInput.Touch,
): Dp = if (attached && variant == RaftListRowVariant.Plain) 0.dp else raftListRowPaddingY(variant, pointer)

/**
 * Machine-written facts in Space Mono 12 tabular, ink-3: the time, a gray count. Kept whole
 * beside the title, which gives way first; with no room left (an email in a narrow row) it
 * truncates with an ellipsis instead of clipping (raft-ui 0.23 `min-w-0 truncate`, #721).
 */
@Composable
fun RaftListRowMeta(text: String, modifier: Modifier = Modifier) {
    RaftText(
        text,
        modifier = modifier,
        style = RaftTheme.typography.monoMeta.copy(fontFeatureSettings = "tnum"),
        color = LocalRaftListRowInks.current?.ink3 ?: RaftTheme.colors.foregroundHint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A setting's current value on the right: 15/20 ink-3 (or [color], a value that warns), one line. */
@Composable
fun RaftListRowValue(text: String, modifier: Modifier = Modifier, maxWidth: Dp = 160.dp, color: Color = Color.Unspecified) {
    RaftText(
        text,
        modifier = modifier.widthIn(max = maxWidth),
        style = RaftTheme.typography.subhead,
        color = color.takeOrElse { LocalRaftListRowInks.current?.ink3 ?: RaftTheme.colors.foregroundHint },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The ink-3 arrow of a row that opens another page (20dp `chevron-right`). */
@Composable
fun RaftListRowChevron(modifier: Modifier = Modifier) {
    RaftGlyphIcon(
        RaftGlyph.ChevronRight,
        modifier = modifier,
        size = 20.dp,
        color = LocalRaftListRowInks.current?.ink3 ?: RaftTheme.colors.foregroundHint,
    )
}
