package build.raft.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette

// raft-ui MessageActionCard (packages/ui/src/components/message-action-card): the card an
// agent attaches to its message with an action already filled in, for a person to confirm;
// afterwards it records who did it and when. Mirrors the raft-ui parts:
// - MessageActionCard + Header + HeaderIcon/Title/Description + Status + CollapseTrigger
//                                      -> RaftMessageActionCard (its parameters)
// - MessageActionCardHeaderDescription -> RaftMessageActionCardHeaderDescription
// - MessageActionCardNotice            -> RaftMessageActionCardNotice
// - MessageActionCardProperties / Property / Label / Value
//                                      -> RaftMessageActionCardProperties, RaftMessageActionCardProperty
// - MessageActionCardHintLabel + Hint  -> RaftMessageActionCardHint
// - MessageActionCardScopeList / Label / Viewport / Scope / Name / Description
//                                      -> RaftMessageActionCardScopeList, RaftMessageActionCardScope
// - MessageActionCardActions + ActionsNote -> RaftMessageActionCardActions
// The parts carry no business logic: the title, values, words and buttons come from the app.

/** raft-ui MessageActionCard metrics. */
object RaftMessageActionCardDefaults {
    /** The card is never wider than an item card (raft-ui 0.84.0 `MessageEmbed size="item"`, was 440dp). */
    val MaxWidth: Dp = RaftMessageEmbedDefaults.ItemMaxWidth

    /** The header's icon tile, the line the title, status and toggle centre on (27px). */
    val HeaderIconSize: Dp = 27.dp

    /** The icon inside the tile (`[&>svg]:size-3.5`). */
    val HeaderGlyphSize: Dp = 14.dp

    /** A long permission list scrolls past this height; the cap cuts through the third row. */
    val ScopeListMaxHeight: Dp = 164.dp

    /** The fold's height animation (`duration-200`). */
    internal const val FoldMillis = 200
}

/**
 * raft-ui MessageActionCardStatus tones: the colour of the status pixel before the word. A
 * Badge `default` / `muted` status is [Neutral].
 */
enum class RaftMessageActionCardStatusTone(internal val color: Color) {
    /** `bg-inactive`: nothing to do (View only, Declined, Paused). */
    Neutral(RaftUiPalette.inactive),
    /** raft-ui 0.39 `bg-presence-busy`, as [RaftStatusVariant.Primary]: a status light ignores the theme. */
    Primary(RaftUiPalette.presenceBusy),
    Information(RaftUiPalette.info),

    /** `bg-attention`, the pink pixel: the card waits on the reader (Confirm again). */
    Accent(RaftUiPalette.attention),
    Success(RaftUiPalette.success),
    Warning(RaftUiPalette.warning),
    Danger(RaftUiPalette.danger),
}

/**
 * raft-ui `MessageActionCard`: a card inside the body of the agent's message, at most 400dp
 * wide, on `layer-card` with a `line-hairline` edge and the container radius.
 *
 * The header (top-aligned, so a wrapping title keeps the icon, status and toggle on its first
 * line): the [icon] in a 27dp `fill-muted` tile ([RaftGlyph.Zap] when null), the [title] in
 * `text-subhead` bold, under it the [description] ([RaftMessageActionCardHeaderDescription]:
 * what happened, or why the reader can't act; it stays visible while folded), then the
 * [status] word led by its [statusTone] pixel, and the fold toggle.
 *
 * The [content] (12dp sides and bottom, 8dp between parts) folds away under the header when
 * [expanded] is false; pass [onExpandedChange] to offer the toggle (named [toggleLabel], "Show
 * or hide details"). Without it the card stays open, as raft-ui's card without a
 * CollapseTrigger. Fold a done or view-only card by default.
 *
 * A slim card (a question card, design 2026-11) passes [showIcon] false: no icon tile, the title
 * starts at the edge. A blank [title] draws no title line (the [description] leads). [statusColor]
 * inks the status word in a theme colour (a question's green "Answered"); null keeps it muted.
 *
 * A card waiting on someone else (raft-ui message-action-card.md, Waiting on someone; raft-design
 * #1542, #proj-raft-ui:#337): its status is the one neutral word ("Waiting"), so the title keeps
 * the header's width, and [waitingOn] ("Waiting on **Martin** to answer") is the content's last
 * row, where the reader's buttons would be ([RaftMessageActionCardWaitingOn]): the whole name,
 * wrapping, never cut. The person asked sees the buttons instead and no [waitingOn]. Folded, the
 * header's word says it.
 */
@Composable
fun RaftMessageActionCard(
    title: String,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    description: (@Composable () -> Unit)? = null,
    status: String? = null,
    statusTone: RaftMessageActionCardStatusTone = RaftMessageActionCardStatusTone.Neutral,
    expanded: Boolean = true,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    toggleLabel: String? = null,
    showIcon: Boolean = true,
    statusColor: Color? = null,
    headerTrailing: (@Composable () -> Unit)? = null,
    waitingOn: AnnotatedString? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    val open = expanded || onExpandedChange == null
    Column(
        modifier
            .fillMaxWidth()
            .widthIn(max = RaftMessageActionCardDefaults.MaxWidth)
            .clip(shape)
            .background(colors.layerCard, shape)
            .border(RaftStroke.Hairline, colors.lineHairline, shape),
    ) {
        RaftMessageActionCardHeader(
            title = title,
            icon = icon,
            description = description,
            status = status,
            statusTone = statusTone,
            open = open,
            onExpandedChange = onExpandedChange,
            toggleLabel = toggleLabel,
            showIcon = showIcon,
            statusColor = statusColor,
            headerTrailing = headerTrailing,
        )
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(RaftMessageActionCardDefaults.FoldMillis), expandFrom = Alignment.Top),
            exit = shrinkVertically(tween(RaftMessageActionCardDefaults.FoldMillis), shrinkTowards = Alignment.Top),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                content()
                if (waitingOn != null) RaftMessageActionCardWaitingOn(waitingOn)
            }
        }
    }
}

@Composable
private fun RaftMessageActionCardHeader(
    title: String,
    icon: (@Composable () -> Unit)?,
    description: (@Composable () -> Unit)?,
    status: String?,
    statusTone: RaftMessageActionCardStatusTone,
    open: Boolean,
    onExpandedChange: ((Boolean) -> Unit)?,
    toggleLabel: String?,
    showIcon: Boolean = true,
    statusColor: Color? = null,
    headerTrailing: (@Composable () -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val line = RaftMessageActionCardDefaults.HeaderIconSize
    val titleStyle = typography.subhead.copy(fontWeight = FontWeight.Bold)
    val statusStyle = typography.caption.copy(fontWeight = FontWeight.SemiBold)
    // raft-ui `pb-2 group-data-closed:pb-3`: the folded card closes 12dp under its header.
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = if (open) 8.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (showIcon) {
            Box(
                Modifier
                    .size(line)
                    .background(colors.fillMuted, RoundedCornerShape(RaftRadius.Sticker))
                    .clearAndSetSemantics { },
                contentAlignment = Alignment.Center,
            ) {
                CompositionLocalProvider(LocalRaftContentColor provides colors.foregroundMuted) {
                    if (icon != null) icon() else RaftGlyphIcon(RaftGlyph.Zap, size = RaftMessageActionCardDefaults.HeaderGlyphSize)
                }
            }
        }
        // Web `min-w-0 flex-1`: the title takes what the status and toggle leave; the status is
        // `ml-auto shrink-0` (measured first, one line), so a status must stay a short word.
        Column(Modifier.weight(1f).padding(top = ((line - lineHeightOf(titleStyle)) / 2).coerceAtLeast(0.dp))) {
            if (title.isNotBlank()) RaftText(title, Modifier.semantics { heading() }, style = titleStyle, color = colors.foreground)
            if (description != null) {
                Box(Modifier.padding(top = if (title.isNotBlank()) 2.dp else 0.dp)) { description() }
            }
        }
        if (status != null) {
            Row(
                Modifier.padding(top = ((line - lineHeightOf(statusStyle)) / 2).coerceAtLeast(0.dp)),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftStatusDot(size = RaftStatusSize.Md, color = statusTone.color)
                RaftText(status, style = statusStyle, color = statusColor ?: colors.foregroundMuted, maxLines = 1)
            }
        }
        if (onExpandedChange != null) {
            RaftMessageActionCardCollapseTrigger(open, onExpandedChange, toggleLabel)
        }
        headerTrailing?.invoke()
    }
}

/** raft-ui `MessageActionCardCollapseTrigger`: a 27dp chevron button; the chevron turns up while open. */
@Composable
private fun RaftMessageActionCardCollapseTrigger(open: Boolean, onExpandedChange: (Boolean) -> Unit, label: String?) {
    val colors = RaftTheme.colors
    val source = remember { MutableInteractionSource() }
    // `hover:bg-fill-medium hover:text-foreground active:bg-fill-medium`.
    val isPressed = raftIsPressed(source)
    val isHovered = raftIsHovered(source)
    val pressed = isPressed || isHovered
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Medium)
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(RaftMessageActionCardDefaults.FoldMillis))
    Box(
        Modifier
            // `-mr-1`: the toggle's tile reaches 4dp into the header's padding.
            .offset(x = 4.dp)
            .size(RaftMessageActionCardDefaults.HeaderIconSize)
            .raftStateOverlay(overlay, RaftRadius.Chip)
            .raftPointerHover(source)
            .clickable(source, indication = null, role = Role.Button) { onExpandedChange(!open) }
            .semantics {
                if (label != null) contentDescription = label
                if (open) collapse { onExpandedChange(false); true } else expand { onExpandedChange(true); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        RaftGlyphIcon(
            RaftGlyph.ChevronDown,
            Modifier.rotate(turn),
            size = 16.dp,
            color = if (pressed) colors.foreground else colors.foregroundMuted,
        )
    }
}

/**
 * raft-ui `MessageActionCardHeaderDescription`: the line under the title, `text-footnote`
 * `foreground-muted`. On a done card it is the record, led by an ink check ([check]): "Created
 * by Ada · 10:51 → #release-review"; on a view-only card, why the reader can't act. [trailing]
 * follows the text on the same line (the result, as a link).
 */
@Composable
fun RaftMessageActionCardHeaderDescription(
    text: String,
    modifier: Modifier = Modifier,
    check: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    RaftMessageActionCardHeaderDescription(AnnotatedString(text), modifier, check, trailing)
}

/**
 * [RaftMessageActionCardHeaderDescription] with styled runs, e.g. web `CommittedByLine`'s
 * `font-semibold text-foreground` name and `font-mono text-mono-meta` time; unstyled text
 * stays `foreground-muted`.
 */
@Composable
fun RaftMessageActionCardHeaderDescription(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    check: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val style = RaftTheme.typography.footnote
    Row(modifier, verticalAlignment = Alignment.Top) {
        if (check) {
            Box(Modifier.padding(top = ((lineHeightOf(style) - 16.dp) / 2).coerceAtLeast(0.dp), end = 6.dp)) {
                RaftGlyphIcon(RaftGlyph.Check, size = 16.dp, color = colors.foreground)
            }
        }
        Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.Top) {
            RaftText(text, Modifier.weight(1f, fill = false), style = style, color = colors.foregroundMuted)
            if (trailing != null) {
                Box(Modifier.padding(start = 4.dp)) { trailing() }
            }
        }
    }
}

/**
 * raft-ui `MessageActionCardHeaderMeta`: the time on a card, as a line of its own under the
 * title, in Space Mono at the hint tier (`font-mono text-mono-meta font-normal tabular-nums
 * text-foreground-hint`, `mt-0.5`; the 2dp step is the caller's, as the header's description
 * slot already puts it under the title). It stays visible while the card is folded.
 */
@Composable
fun RaftMessageActionCardHeaderMeta(
    text: String,
    modifier: Modifier = Modifier,
) {
    RaftText(
        text,
        modifier,
        style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum"),
        color = RaftTheme.colors.foregroundHint,
        maxLines = 1,
    )
}

/**
 * raft-ui `MessageActionCardNotice`: a standing note from Raft about consequences or
 * permissions, at most one, before the properties. A `fill-muted` block with an optional 14dp
 * [icon], `text-footnote` `foreground-muted`. Neutral, never a warning colour.
 */
@Composable
fun RaftMessageActionCardNotice(
    text: String,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val style = RaftTheme.typography.footnote
    Row(
        modifier
            .fillMaxWidth()
            .background(colors.fillMuted, RoundedCornerShape(RaftRadius.Control))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (icon != null) {
            Box(
                Modifier
                    .padding(top = ((lineHeightOf(style) - 14.dp) / 2).coerceAtLeast(0.dp))
                    .size(14.dp)
                    .clearAndSetSemantics { },
                contentAlignment = Alignment.Center,
            ) {
                CompositionLocalProvider(LocalRaftContentColor provides colors.foregroundMuted) { icon() }
            }
        }
        RaftText(text, Modifier.weight(1f), style = style, color = colors.foregroundMuted)
    }
}

/**
 * raft-ui `MessageActionCardProperties`: the values the reader checks, a description list of
 * [RaftMessageActionCardProperty] rows. While every value fits beside its label, the labels
 * form a column (at least 88dp, at most 160dp) 16dp before the values, each value at least
 * 32dp tall with 6dp above and below; once one doesn't, by DescriptionList's rule
 * ([raftLabelsGoAbove], raft-ui 0.75: its own width and its content, wherever the card is),
 * each value sits 2dp under its label, with no minimum height or padding of its own, and 10dp
 * above the next label. [twoColumns] overrides the rule. [fitLabels]: the label column takes
 * only its labels' width, without the 88dp minimum (web `FITTED_LABELS`: a question card
 * answered inline keeps only its For row, with nothing to line up with); the rule still
 * reckons with 88, as raft-ui's does.
 */
@Composable
fun RaftMessageActionCardProperties(
    modifier: Modifier = Modifier,
    twoColumns: Boolean? = null,
    fitLabels: Boolean = false,
    content: @Composable () -> Unit,
) {
    val typography = RaftTheme.typography
    // Wide, the label sits on the value's first baseline: the value's 6dp top padding plus
    // half the difference of the two line heights.
    val labelTop = 6.dp + (lineHeightOf(typography.callout) - lineHeightOf(typography.footnote)) / 2
    Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val labels = measurables.filterIndexed { index, _ -> index % 2 == 0 }
        val values = measurables.filterIndexed { index, _ -> index % 2 == 1 }
        val labelCap = RaftLabelColumnMax.roundToPx()
        val gap = 16.dp.roundToPx()
        val wide =
            twoColumns ?: (
                !constraints.hasBoundedWidth ||
                    !raftLabelsGoAbove(
                        width = constraints.maxWidth,
                        labelColumn = (labels.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0).coerceIn(RaftLabelColumnMin.roundToPx(), labelCap),
                        gap = gap,
                        minValueColumn = RaftValueColumnMin.roundToPx(),
                        valueWidths = values.map { it.maxIntrinsicWidth(Constraints.Infinity) },
                        valueMinWidths = values.map { it.minIntrinsicWidth(Constraints.Infinity) },
                    )
            )
        val rowGap = 2.dp.roundToPx()
        if (!wide) {
            // `@max-sm/action-card`: one column; the 2dp row gap plus `mt-2` on each following label.
            val pairGap = rowGap + 8.dp.roundToPx()
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val rows =
                labels.indices.map { index ->
                    labels[index].measure(loose.copy(maxWidth = minOf(labelCap, constraints.maxWidth))) to values.getOrNull(index)?.measure(loose)
                }
            val height = rows.sumOf { (label, value) -> label.height + (value?.let { rowGap + it.height } ?: 0) } + pairGap * (rows.size - 1).coerceAtLeast(0)
            return@Layout layout(constraints.maxWidth, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
                var y = 0
                rows.forEach { (label, value) ->
                    label.placeRelative(0, y)
                    y += label.height
                    if (value != null) {
                        value.placeRelative(0, y + rowGap)
                        y += rowGap + value.height
                    }
                    y += pairGap
                }
            }
        }
        // Two columns: label column = the widest label, clamped to 88..160dp, then 16dp, then
        // the values (`min-h-8 py-1.5`).
        val valuePad = 6.dp.roundToPx()
        val valueMin = 32.dp.roundToPx()
        val top = labelTop.roundToPx()
        val labelMin = if (fitLabels) 0 else 88.dp.roundToPx()
        val labelWidth =
            labels.maxOfOrNull { it.maxIntrinsicWidth(constraints.maxHeight) }
                ?.coerceIn(labelMin, labelCap)
                ?: labelMin
        val valueWidth = (constraints.maxWidth - labelWidth - gap).coerceAtLeast(0)
        val rows =
            labels.indices.map { index ->
                val label = labels[index].measure(constraints.copy(minWidth = 0, maxWidth = labelWidth, minHeight = 0))
                val value = values.getOrNull(index)?.measure(constraints.copy(minWidth = 0, maxWidth = valueWidth, minHeight = 0))
                label to value
            }
        val rowHeights = rows.map { (label, value) -> maxOf(top + label.height, value?.let { maxOf(valueMin, it.height + valuePad * 2) } ?: 0) }
        val height = rowHeights.sum() + rowGap * (rows.size - 1).coerceAtLeast(0)
        layout(constraints.maxWidth, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            rows.forEachIndexed { index, (label, value) ->
                label.placeRelative(0, y + top)
                value?.placeRelative(labelWidth + gap, y + valuePad)
                y += rowHeights[index] + rowGap
            }
        }
    }
}

/**
 * One row of [RaftMessageActionCardProperties]: the [label] (`text-footnote` medium
 * `foreground-hint`, at most 160dp) and its [value] (`text-callout` `foreground`; the list
 * sets its height and padding). [mono] sets the value in the mono face (an id, a path);
 * [valueColor] greys a hidden value; [valueMaxLines] cuts a long value at that many lines with
 * an ellipsis (raft-ui `line-clamp-*` on the value).
 */
@Composable
fun RaftMessageActionCardProperty(
    label: String,
    value: String,
    mono: Boolean = false,
    valueColor: Color = Color.Unspecified,
    valueMaxLines: Int = Int.MAX_VALUE,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val labelStyle = typography.footnote.copy(fontWeight = FontWeight.Medium)
    val valueStyle = if (mono) typography.callout.copy(fontFamily = typography.monoMeta.fontFamily ?: FontFamily.Monospace) else typography.callout
    RaftText(label, style = labelStyle, color = colors.foregroundHint)
    RaftText(
        value,
        style = valueStyle,
        color = if (valueColor == Color.Unspecified) colors.foreground else valueColor,
        maxLines = valueMaxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * [RaftMessageActionCardProperty] with a [value] the caller draws (rich text: a name in bold, a
 * reference chip), in the value's slot: `text-callout` `foreground` is the caller's to set.
 */
@Composable
fun RaftMessageActionCardProperty(
    label: String,
    value: @Composable () -> Unit,
) {
    val labelStyle = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Medium)
    RaftText(label, style = labelStyle, color = RaftTheme.colors.foregroundHint)
    // One node in the list's value slot, whatever [value] draws.
    Box { value() }
}

/**
 * raft-ui `MessageActionCardHintLabel` + `MessageActionCardHint`: the agent's own note (its
 * reason, or what it filled in) under a [label] ("Reason"), as a quote: a 2dp `line-seam` rule,
 * `text-footnote` `foreground-muted`, 4dp under the label.
 */
@Composable
fun RaftMessageActionCardHint(
    text: String,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    RaftMessageActionCardHint(AnnotatedString(text), modifier, label)
}

/**
 * [RaftMessageActionCardHint] with rich [text] (an action card's note: names as mentions), cut
 * at [maxLines] with an ellipsis.
 */
@Composable
fun RaftMessageActionCardHint(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    label: String? = null,
    maxLines: Int = Int.MAX_VALUE,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) {
            RaftText(label, style = typography.footnote.copy(fontWeight = FontWeight.Medium), color = colors.foregroundHint)
        }
        val rule = colors.lineSeam
        RaftText(
            text,
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    val w = 2.dp.toPx()
                    drawRect(rule, topLeft = Offset.Zero, size = androidx.compose.ui.geometry.Size(w, size.height))
                }
                .padding(start = 2.dp + 10.dp),
            style = typography.footnote,
            color = colors.foregroundMuted,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * raft-ui `MessageActionCardScopeList`: the permissions an app asks for, under a [label]
 * ("Permissions (4)"). The [content] ([RaftMessageActionCardScope] rows, 6dp apart) scrolls
 * inside the list past 164dp, so the card doesn't grow with it. [viewportDescription] names
 * the list for screen readers ("Permissions").
 */
@Composable
fun RaftMessageActionCardScopeList(
    label: String,
    modifier: Modifier = Modifier,
    viewportDescription: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = RaftTheme.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        RaftText(label, style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Medium), color = colors.foregroundHint)
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = RaftMessageActionCardDefaults.ScopeListMaxHeight)
                .verticalScroll(rememberScrollState())
                .then(if (viewportDescription != null) Modifier.semantics { contentDescription = viewportDescription } else Modifier)
                .padding(end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

/**
 * One permission of a [RaftMessageActionCardScopeList]: its [name] (`text-mono-meta`) over
 * its [description] (`text-footnote` `foreground-muted`), in a `layer-card` box with a
 * `line-hairline` edge.
 */
@Composable
fun RaftMessageActionCardScope(
    name: String,
    description: String? = null,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Control)
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.layerCard, shape)
            .border(RaftStroke.Hairline, colors.lineHairline, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        RaftText(name, style = RaftTheme.typography.monoMeta, color = colors.foreground)
        if (description != null) {
            RaftText(description, style = RaftTheme.typography.footnote, color = colors.foregroundMuted)
        }
    }
}

/**
 * raft-ui `MessageActionCardActions` holding only its `MessageActionCardActionsNote`, for a reader
 * who can't act (message-action-card.md, Waiting on someone; raft-design #1542): "Waiting on
 * **Martin** to answer" in `text-footnote` `foreground-muted`, the name as the caller styles it
 * (`MessageReferenceText variant="secondary"`, bold `foreground`, opening the person through its
 * link annotation). The note starts at the content's start edge (`basis-full`, not pushed right
 * as buttons are), wraps around a long name, and the row keeps no room for buttons.
 * [RaftMessageActionCard] draws it from its `waitingOn`.
 */
@Composable
fun RaftMessageActionCardWaitingOn(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
) {
    // `pt-1` as MessageActionCardActions: the row sits where the buttons would.
    RaftText(
        text,
        modifier.fillMaxWidth().padding(top = 4.dp),
        style = RaftTheme.typography.footnote,
        color = RaftTheme.colors.foregroundMuted,
    )
}

/**
 * raft-ui `MessageActionCardActions`: the buttons, bottom right (they wrap when the card is
 * narrow), 8dp apart. An optional [note] (why they're disabled, whom the card waits on) is a line
 * of its own above them (raft-ui 0.84.0 `ActionsNote`: beside two buttons in a 400dp card it had
 * about 150dp and pushed the second button onto a line of its own). The confirm is a [RaftButton]
 * at the default variant and size, never pink: the screen's one pink button is the composer's send.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RaftMessageActionCardActions(
    modifier: Modifier = Modifier,
    note: String? = null,
    noteModifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = RaftTheme.colors
    Column(modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (note != null) {
            RaftText(
                note,
                noteModifier.fillMaxWidth(),
                style = RaftTheme.typography.footnote,
                color = colors.foregroundMuted,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            content()
        }
    }
}

@Composable
private fun lineHeightOf(style: androidx.compose.ui.text.TextStyle): Dp = with(LocalDensity.current) { style.lineHeight.toDp() }
