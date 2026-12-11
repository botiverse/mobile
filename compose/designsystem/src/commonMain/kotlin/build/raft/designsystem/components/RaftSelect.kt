package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiThemeColors

/** Colours of a select trigger in one state. */
@Immutable
internal data class RaftSelectTriggerLook(
    val fill: Color,
    val border: Color,
    val ink: Color,
    val chevron: Color,
    val pressOverlay: Color,
)

/**
 * select.tsx trigger (an outline Button restyled as a field): `layer-card`, 1dp
 * `line-strong` edge, the value in `foreground` or the placeholder in `foreground-hint`,
 * a `foreground-hint` chevron. Invalid turns the edge `danger-strong`. Disabled takes the
 * button's disabled look (`fill-muted`, `line-hairline`, `foreground-disabled`).
 */
internal fun raftSelectTriggerLook(
    enabled: Boolean,
    invalid: Boolean,
    hasValue: Boolean,
    colors: RaftUiThemeColors,
): RaftSelectTriggerLook =
    if (!enabled) {
        RaftSelectTriggerLook(colors.fillMuted, colors.lineHairline, colors.foregroundDisabled, colors.foregroundDisabled, Color.Transparent)
    } else {
        RaftSelectTriggerLook(
            fill = colors.layerCard,
            border = if (invalid) colors.dangerStrong else colors.lineStrong,
            ink = if (hasValue) colors.foreground else colors.foregroundHint,
            chevron = colors.foregroundHint,
            pressOverlay = raftPressOverlayColor(RaftPressSurface.Paper, colors),
        )
    }

/**
 * raft-ui 0.8.0 Select trigger: the field that opens a Select's list. At least 44dp,
 * control radius, 1dp `line-field` edge on `layer-card`, 14dp before the text and 12dp
 * after the 16dp chevron (inside the edge), 8dp gap. The [value] is `text-subhead`
 * semibold `foreground`; with no value the [placeholder] ("Select a role") is medium
 * `foreground-hint`. Inside a [RaftField] the text takes the field type (16/24) so it
 * lines up with the inputs (`font-field` 400 for value and placeholder; the list's options
 * take the same type). Pressed lays `fill-pressed` over it; keyboard focus rings it;
 * [invalid] turns the edge `danger-strong`; disabled greys it. [leadingIcon] is 16dp.
 *
 * Screen readers hear a drop-down list named by the field's label (or [label]) with the
 * value, or the placeholder when empty, and, when [expanded] is given, whether it is
 * expanded (the expand / collapse actions; [onCollapse] closes it).
 *
 * By default the trigger fills its width. With [fit] (raft-ui 0.95.1 `SelectTrigger fit`, for a
 * select at a settings row's end) it is as wide as the longest of [fitLabels] (every option's
 * label, at the value's weight) and the [placeholder], at least [RaftSelectFitMinWidth] and at
 * most [RaftSelectFitMaxWidth], past which the value ends in an ellipsis. The width comes from
 * every label, so it stays the same whichever value is chosen; without [fitLabels] it stays at
 * the minimum (as raft-ui without `items`).
 */
@Composable
fun RaftSelectTrigger(
    value: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    label: String? = LocalRaftFieldState.current.label,
    expanded: Boolean? = null,
    onCollapse: (() -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    /** A raft-ui `Badge.Experimental` after the value ([RaftComboboxOption.badge] of the chosen option). */
    badge: String? = null,
    fit: Boolean = false,
    fitLabels: List<String> = emptyList(),
) {
    val colors = RaftTheme.colors
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val look = raftSelectTriggerLook(enabled, invalid, value != null, colors)
    val isPressed = raftIsPressed(source)
    val pressed = enabled && isPressed
    val isFocused = raftIsFocused(source)
    val focused = enabled && isFocused
    // `rounded-(--control-radius)`: 10, 8 under a fine pointer.
    val radius = RaftTheme.controls.controlRadius
    val shape = RoundedCornerShape(radius)
    val field = LocalRaftFieldState.current
    val name = raftFieldSpokenName(label, field.required)
    val base = if (field.inField) RaftTheme.typography.field else RaftTheme.typography.subhead
    val shown = value ?: placeholder
    // `h-control`: 44dp, 34dp on a desktop (sizing v12). The 6dp above and below the 24dp line
    // leaves room for a large font scale on a phone; on a desktop the 22dp line keeps 6dp too.
    val controlHeight = RaftTheme.controls.height
    val padY = ((controlHeight - 22.dp) / 2).coerceAtMost(6.dp)
    val valueStyle = if (field.inField) base else base.copy(fontWeight = FontWeight.SemiBold)
    val placeholderStyle = if (field.inField) base else base.copy(fontWeight = FontWeight.Medium)
    Row(
        modifier
            // raft-ui `fit`: `w-auto min-w-44 max-w-80`, the width the longest label asks for.
            .then(if (fit) Modifier.widthIn(min = RaftSelectFitMinWidth, max = RaftSelectFitMaxWidth).width(IntrinsicSize.Max) else Modifier.fillMaxWidth())
            // A minimum, so a large font scale grows the trigger instead of clipping its text.
            .heightIn(min = controlHeight)
            .raftFocusRing(focused, radius, colors)
            .background(look.fill, shape)
            .raftPressOverlay(pressed, look.pressOverlay, radius)
            .border(RaftStroke.Field, look.border, shape)
            .clickable(source, indication = null, enabled = enabled, role = Role.DropdownList, onClick = onClick)
            .semantics {
                val spoken = if (badge != null && value != null) "$shown $badge" else shown
                if (name != null) contentDescription = if (spoken.isEmpty()) name else "$name, $spoken"
                when (expanded) {
                    true -> collapse { onCollapse?.invoke(); onCollapse != null }
                    false -> expand { onClick(); true }
                    null -> {}
                }
                if (invalid && enabled) error(field.error ?: RaftInvalidValueMessage)
            }
            .padding(start = 14.dp + RaftStroke.Field, end = 12.dp + RaftStroke.Field, top = padY, bottom = padY),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            CompositionLocalProvider(LocalRaftContentColor provides look.ink) {
                Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { leadingIcon() }
            }
        }
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // In a field the value and placeholder keep `font-field` (400), like an input's.
            val shownStyle = if (value != null) valueStyle else placeholderStyle
            if (fit) {
                RaftSelectFitValue(
                    shown = shown,
                    shownStyle = shownStyle,
                    color = look.ink,
                    sizers = fitLabels.map { it to valueStyle } + listOfNotNull(placeholder.takeIf { it.isNotEmpty() }?.let { it to placeholderStyle }),
                    modifier = Modifier.weight(1f, fill = false),
                )
            } else {
                RaftText(
                    shown,
                    Modifier.weight(1f, fill = false),
                    style = shownStyle,
                    color = look.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (badge != null && value != null) RaftExperimentalBadge(badge, enabled = enabled)
        }
        RaftGlyphIcon(RaftGlyph.ChevronDown, size = 16.dp, color = look.chevron)
    }
}

/** raft-ui `SelectTrigger fit`: at least 11rem wide. */
val RaftSelectFitMinWidth: Dp = 176.dp

/** raft-ui `SelectTrigger fit`: at most 20rem wide; a longer value ends in an ellipsis. */
val RaftSelectFitMaxWidth: Dp = 320.dp

/**
 * A fit trigger's value (raft-ui `SelectValue` in a `fit` trigger): [shown] in one line, in a box
 * as wide as the widest of [sizers] (each label at the weight it shows at) and [shown]. The sizers
 * are only asked for their width: never placed, drawn or read by a screen reader.
 */
@Composable
private fun RaftSelectFitValue(
    shown: String,
    shownStyle: TextStyle,
    color: Color,
    sizers: List<Pair<String, TextStyle>>,
    modifier: Modifier = Modifier,
) {
    Layout(
        content = {
            RaftText(shown, style = shownStyle, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sizers.forEach { (label, style) ->
                RaftText(label, Modifier.clearAndSetSemantics {}, style = style, maxLines = 1, softWrap = false)
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val widest = measurables.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        val width = widest.coerceIn(constraints.minWidth, constraints.maxWidth)
        val value = measurables.first().measure(Constraints(maxWidth = width, maxHeight = constraints.maxHeight))
        layout(width, value.height) { value.placeRelative(0, 0) }
    }
}

/**
 * raft-ui 0.8.0 Select: pick one value from a list. A [RaftSelectTrigger] that opens a
 * [RaftDropdownMenu] exactly as wide as the trigger (at least 220dp) listing [options] by
 * [optionLabel]; the current [value] is bold with a check, never a fill. Picking calls
 * [onValueChange] and closes the list; from the keyboard, focus goes back to the trigger.
 * [optionEnabled] = false greys an option out and keeps it from being picked (raft-ui
 * `SelectItem disabled`). [optionLeadingIcon] gives an option a 16dp leading icon (raft-ui
 * `SelectItemLeading`). [action] ends the list, after a separator, with a row that does
 * something instead of picking a value (raft-ui `SelectActionItem`, e.g. "New section").
 */
@Composable
fun <T> RaftSelect(
    value: T?,
    options: List<T>,
    onValueChange: (T) -> Unit,
    optionLabel: (T) -> String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    label: String? = LocalRaftFieldState.current.label,
    optionEnabled: (T) -> Boolean = { true },
    /** raft-ui `SelectTrigger fit`: the trigger is as wide as its longest option ([RaftSelectTrigger]). */
    fit: Boolean = false,
    optionLeadingIcon: ((T) -> (@Composable () -> Unit)?)? = null,
    action: RaftSelectAction? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    var triggerWidth by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val trigger = remember { FocusRequester() }
    val inField = LocalRaftFieldState.current.inField
    Box(modifier) {
        RaftSelectTrigger(
            value = value?.let(optionLabel),
            onClick = { expanded = true },
            modifier = Modifier.focusRequester(trigger).onSizeChanged { triggerWidth = it.width },
            placeholder = placeholder,
            enabled = enabled,
            invalid = invalid,
            label = label,
            expanded = expanded,
            onCollapse = { expanded = false },
            fit = fit,
            fitLabels = if (fit) options.map(optionLabel) else emptyList(),
        )
        RaftDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            width = maxOf(220.dp, with(density) { triggerWidth.toDp() }),
            offset = 4.dp,
            returnFocusTo = trigger,
        ) {
            CompositionLocalProvider(LocalRaftMenuFieldType provides inField) {
                RaftSelectOptions(
                    value = value,
                    options = options,
                    optionLabel = optionLabel,
                    optionEnabled = optionEnabled,
                    optionLeadingIcon = optionLeadingIcon,
                    action = action,
                    onPick = { option ->
                        expanded = false
                        onValueChange(option)
                    },
                    onAction = { expanded = false },
                )
            }
        }
    }
}

/**
 * The row at the end of a [RaftSelect]'s list that does something instead of picking a value
 * (raft-ui `SelectActionItem`): [text] in `foreground`, a 16dp [leadingIcon] in
 * `foreground-muted`. Picking it closes the list and calls [onAction].
 */
@Immutable
class RaftSelectAction(
    val text: String,
    val onAction: () -> Unit,
    val leadingIcon: (@Composable () -> Unit)? = null,
)

/** A [RaftSelect]'s list rows: the options (the current [value] checked), then a separator and the [action]. */
@Composable
internal fun <T> RaftSelectOptions(
    value: T?,
    options: List<T>,
    optionLabel: (T) -> String,
    onPick: (T) -> Unit,
    optionEnabled: (T) -> Boolean = { true },
    optionLeadingIcon: ((T) -> (@Composable () -> Unit)?)? = null,
    action: RaftSelectAction? = null,
    onAction: () -> Unit = {},
) {
    options.forEach { option ->
        RaftMenuItem(
            text = optionLabel(option),
            enabled = optionEnabled(option),
            checked = option == value,
            leadingIcon = optionLeadingIcon?.invoke(option),
            onClick = { onPick(option) },
        )
    }
    if (action != null) {
        RaftMenuSeparator()
        RaftMenuItem(
            text = action.text,
            leadingIcon = action.leadingIcon,
            onClick = {
                onAction()
                action.onAction()
            },
        )
    }
}

/** Colours of a picker trigger button in one state. */
@Immutable
internal data class RaftPickerTriggerLook(
    val fill: Color,
    /** The 1dp ring inside the edge (`inset-ring`); transparent for none. */
    val ring: Color,
    val ink: Color,
    val indicator: Color,
    val pressOverlay: Color,
)

/**
 * picker-trigger-button.tsx: at rest a ghost with a 1dp inset `line-seam` ring and
 * `foreground-muted` type; an applied filter ([hasValue]) is `info-soft` with
 * `foreground` type and no ring (States: content selection and applied filters have no
 * border); [invalid] rings it in `danger-strong`; disabled is `fill-muted` with
 * `foreground-disabled` type and no ring.
 */
internal fun raftPickerTriggerLook(
    hasValue: Boolean,
    invalid: Boolean,
    enabled: Boolean,
    colors: RaftUiThemeColors,
): RaftPickerTriggerLook =
    when {
        !enabled -> RaftPickerTriggerLook(colors.fillMuted, Color.Transparent, colors.foregroundDisabled, colors.foregroundDisabled, Color.Transparent)
        else ->
            RaftPickerTriggerLook(
                fill = if (hasValue) colors.infoSoft else Color.Transparent,
                ring =
                    when {
                        invalid -> colors.dangerStrong
                        hasValue -> Color.Transparent
                        else -> colors.lineSeam
                    },
                ink = if (hasValue) colors.foreground else colors.foregroundMuted,
                indicator = colors.foregroundHint,
                pressOverlay = colors.fillMedium,
            )
    }

/**
 * raft-ui 0.8.0 PickerTriggerButton: the small trigger of a filter or picker in a toolbar
 * ("Status", "Assignee: Wug"). 32dp, control radius, 10dp padding, 6dp gap, `text-footnote`
 * semibold. At rest a 1dp `line-seam` inset ring and `foreground-muted`; with
 * [hasValue] (the filter is applied) an `info-soft` fill with `foreground` text and no
 * ring or border. A 14dp chevron in `foreground-hint` ends it unless [showIndicator] is
 * false; [leadingIcon] is 14dp. Pressed or hovered by a mouse / trackpad, it lays
 * `fill-pressed` over the fill; keyboard focus
 * rings it; [invalid] draws a `danger-strong` inset ring; disabled is `fill-muted`. It
 * draws 32dp but takes touches 44dp tall ([raftTouchTarget]); keep 6dp free above and below.
 * Given less width than its label needs, the label ends in an ellipsis (web `truncate`).
 *
 * [size] [RaftPickerTriggerSize.Chip] is the same trigger at the editable chip's metrics
 * ([RaftTaskStatusBadge] `Md`: 22dp, chip radius, 7dp ends, 6dp gap, 12/16 semibold, 12dp
 * chevron and icon), for a value picker that sits beside a status badge (web
 * InlineBadgeEditor: task Status and Assignee are both 22px chips). [RaftPickerTriggerSize.Control]
 * is the trigger as tall as the field beside it (web `h-control`), as the icon-only triggers of
 * the overload with a `content` face are.
 *
 * [endMark] [RaftPickerTriggerEndMark.Remove] ends it in a 14dp × in its ink instead of the
 * chevron: an applied filter whose press takes it away (web SearchFilterBar's channel chip,
 * `<X size={14}>` inside the one button), such as a fixed search scope that a press leaves.
 * The whole trigger stays the one button; give it [onClickLabel] to say what the press does.
 */
@Composable
fun RaftPickerTriggerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hasValue: Boolean = false,
    invalid: Boolean = false,
    enabled: Boolean = true,
    showIndicator: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    size: RaftPickerTriggerSize = RaftPickerTriggerSize.Default,
    interactionSource: MutableInteractionSource? = null,
    // A trigger given way to its icon (raft-ui FitToolbar picker `data-fit-label:gap-1 data-fit-label:px-2`) sets its own.
    horizontalPadding: Dp = size.horizontalPadding,
    contentGap: Dp = 6.dp,
    endMark: RaftPickerTriggerEndMark = RaftPickerTriggerEndMark.Chevron,
    onClickLabel: String? = null,
) {
    val look = raftPickerTriggerLook(hasValue, invalid, enabled, RaftTheme.colors)
    RaftPickerTriggerFrame(
        onClick = onClick,
        modifier = modifier,
        look = look,
        enabled = enabled,
        size = size,
        interactionSource = interactionSource,
        horizontalPadding = horizontalPadding,
        onClickLabel = onClickLabel,
    ) {
        val iconSize = size.iconSize
        RaftPickerTriggerContent(
            gap = contentGap,
            leading =
                leadingIcon?.let { icon ->
                    {
                        CompositionLocalProvider(LocalRaftContentColor provides look.ink) {
                            Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) { icon() }
                        }
                    }
                },
            label = {
                RaftText(
                    text,
                    style =
                        if (size == RaftPickerTriggerSize.Chip) {
                            RaftTheme.typography.caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
                        } else {
                            // picker-trigger-button.tsx `text-control`: footnote's 13/18 on a phone, 14/22 on a desktop.
                            RaftTheme.typography.control.copy(fontWeight = FontWeight.SemiBold)
                        },
                    color = look.ink,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailing =
                if (showIndicator) {
                    when (endMark) {
                        RaftPickerTriggerEndMark.Chevron -> {
                            { RaftGlyphIcon(RaftGlyph.ChevronDown, size = iconSize, color = look.indicator) }
                        }
                        RaftPickerTriggerEndMark.Remove -> {
                            { RaftGlyphIcon(RaftGlyph.X, size = iconSize, color = look.ink) }
                        }
                    }
                } else {
                    null
                },
        )
    }
}

/**
 * A [RaftPickerTriggerButton] whose face is [content] instead of a label and a chevron (web
 * `<PickerTriggerButton>` with its own children): an icon-only sort, a runtime filter that shows
 * the chosen runtimes' marks. The same frame, fill, ring, press, focus and touch target; [content]
 * is centred, [contentGap] apart, with [LocalRaftContentColor] set to the trigger's ink (web
 * `text-foreground` on such a trigger: `foreground`, `foreground-disabled` when disabled). At
 * [RaftPickerTriggerSize.Control] with the default 0dp [horizontalPadding] it is at least
 * square (web `h-control w-control px-0`); a wider face (two marks and "+1") grows it, so give
 * that one its ends (web `w-auto px-2`). Name it with [onClickLabel] and a content description:
 * the face has no words.
 */
@Composable
fun RaftPickerTriggerButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hasValue: Boolean = false,
    invalid: Boolean = false,
    enabled: Boolean = true,
    size: RaftPickerTriggerSize = RaftPickerTriggerSize.Control,
    interactionSource: MutableInteractionSource? = null,
    horizontalPadding: Dp = 0.dp,
    contentGap: Dp = 4.dp,
    onClickLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val look = raftPickerTriggerLook(hasValue, invalid, enabled, colors)
    val ink = if (enabled) colors.foreground else colors.foregroundDisabled
    RaftPickerTriggerFrame(
        onClick = onClick,
        modifier = modifier.widthIn(min = raftPickerTriggerHeight(size)),
        look = look,
        enabled = enabled,
        size = size,
        interactionSource = interactionSource,
        horizontalPadding = horizontalPadding,
        onClickLabel = onClickLabel,
        horizontalArrangement = Arrangement.spacedBy(contentGap, Alignment.CenterHorizontally),
    ) {
        CompositionLocalProvider(LocalRaftContentColor provides ink) { content() }
    }
}

/** The height of a [RaftPickerTriggerButton] at [size]: [RaftPickerTriggerSize.Control] and [RaftPickerTriggerSize.Chip] follow the theme's control metrics. */
@Composable
private fun raftPickerTriggerHeight(size: RaftPickerTriggerSize): Dp =
    when (size) {
        RaftPickerTriggerSize.Control -> RaftTheme.controls.height
        RaftPickerTriggerSize.Chip -> RaftTheme.controls.compactHeight
        RaftPickerTriggerSize.Default -> size.height
    }

/** The corners of a [RaftPickerTriggerButton] at [size]: [RaftPickerTriggerSize.Control] takes `--control-radius` and [RaftPickerTriggerSize.Chip] takes `--control-radius-compact`. */
@Composable
private fun raftPickerTriggerRadius(size: RaftPickerTriggerSize): Dp =
    when (size) {
        RaftPickerTriggerSize.Control -> RaftTheme.controls.controlRadius
        RaftPickerTriggerSize.Chip -> RaftTheme.controls.compactRadius
        RaftPickerTriggerSize.Default -> size.radius
    }

/** [RaftPickerTriggerButton]'s box: fill, ring, press and hover, focus ring and the 44dp touch target. */
@Composable
private fun RaftPickerTriggerFrame(
    onClick: () -> Unit,
    modifier: Modifier,
    look: RaftPickerTriggerLook,
    enabled: Boolean,
    size: RaftPickerTriggerSize,
    interactionSource: MutableInteractionSource?,
    horizontalPadding: Dp,
    onClickLabel: String?,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    content: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    // `hover:bg-fill-medium` (`overlay-medium` over an applied filter's `info-soft`), and the
    // same on press: a button, not a field.
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Medium, enabled = enabled)
    val isFocused = raftIsFocused(source)
    val focused = enabled && isFocused
    val radius = raftPickerTriggerRadius(size)
    val shape = RoundedCornerShape(radius)
    Row(
        modifier.raftSlot("picker-trigger-button")
            // At least the size's height: large text grows the chip instead of clipping its label.
            .heightIn(min = raftPickerTriggerHeight(size))
            .raftTouchTarget(enabled, source, onClick)
            .raftFocusRing(focused, radius, colors)
            .background(look.fill, shape)
            .raftStateOverlay(overlay, shape)
            .border(RaftStroke.Hairline, look.ring, shape)
            .raftPointerHover(source)
            .clickable(source, indication = null, enabled = enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = size.verticalPadding),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

/**
 * A picker trigger's icon, label and chevron, 6dp apart. The icon and chevron are measured
 * first and always kept; the label takes the rest of a bounded width and ends in an ellipsis
 * when it doesn't fit (web `truncate` under `max-w-full`). Given an unbounded width (a
 * horizontally scrolling filter row, a `LazyRow` item) the label is measured whole. A
 * `Modifier.weight` label would get no width at all there, leaving an icon-only chip.
 */
@Composable
internal fun RaftPickerTriggerContent(
    gap: Dp,
    leading: (@Composable () -> Unit)?,
    label: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)?,
) {
    Layout(
        content = {
            Box(Modifier.layoutId(PickerTriggerLabelId)) { label() }
            if (leading != null) Box(Modifier.layoutId(PickerTriggerLeadingId)) { leading() }
            if (trailing != null) Box(Modifier.layoutId(PickerTriggerTrailingId)) { trailing() }
        },
    ) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val leadingPlaceable = measurables.firstOrNull { it.layoutId == PickerTriggerLeadingId }?.measure(loose)
        val trailingPlaceable = measurables.firstOrNull { it.layoutId == PickerTriggerTrailingId }?.measure(loose)
        val fixed =
            (leadingPlaceable?.let { it.width + gapPx } ?: 0) +
                (trailingPlaceable?.let { it.width + gapPx } ?: 0)
        val labelMax =
            if (constraints.hasBoundedWidth) (constraints.maxWidth - fixed).coerceAtLeast(0) else Constraints.Infinity
        val labelPlaceable = measurables.first { it.layoutId == PickerTriggerLabelId }.measure(loose.copy(maxWidth = labelMax))
        // No label (an icon-and-chevron trigger, web `max-md:hidden` on the label): one gap
        // between the marks, as a flex row skips a hidden child.
        val labelGap = if (labelPlaceable.width == 0 && leadingPlaceable != null && trailingPlaceable != null) gapPx else 0
        val width = (fixed - labelGap + labelPlaceable.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height =
            maxOf(labelPlaceable.height, leadingPlaceable?.height ?: 0, trailingPlaceable?.height ?: 0)
                .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            var x = 0
            leadingPlaceable?.let {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width + gapPx
            }
            labelPlaceable.placeRelative(x, (height - labelPlaceable.height) / 2)
            x += labelPlaceable.width - labelGap
            trailingPlaceable?.placeRelative(x + gapPx, (height - trailingPlaceable.height) / 2)
        }
    }
}

private const val PickerTriggerLabelId = "picker-trigger-label"
private const val PickerTriggerLeadingId = "picker-trigger-leading"
private const val PickerTriggerTrailingId = "picker-trigger-trailing"

/**
 * [RaftPickerTriggerButton]'s metrics: [Default] is raft-ui PickerTriggerButton (32dp
 * minimum, control radius, 10dp ends, footnote, 14dp marks); [Chip] the editable chip's
 * (`control-height-compact` 22dp / 20dp desktop, `control-radius-compact` 6dp / 4dp desktop,
 * 7dp ends, 12/16, 12dp marks), the same box as [RaftTaskStatusBadge]
 * [RaftTaskStatusBadgeSize.Md] so the two read as one kind of control in a row; [Control] is
 * as tall as a field (web `h-control`: the theme's control height, 44dp with a finger and 34dp
 * under a fine pointer, at `--control-radius`), for a trigger beside a search box.
 */
enum class RaftPickerTriggerSize(
    internal val height: Dp,
    internal val radius: Dp,
    internal val horizontalPadding: Dp,
    internal val verticalPadding: Dp,
    internal val iconSize: Dp,
) {
    Default(height = 32.dp, radius = RaftRadius.Control, horizontalPadding = 10.dp, verticalPadding = 4.dp, iconSize = 14.dp),
    Chip(
        height = RaftTaskStatusBadgeSize.Md.height,
        radius = RaftRadius.Chip,
        horizontalPadding = RaftTaskStatusBadgeSize.Md.horizontalPadding,
        verticalPadding = 0.dp,
        iconSize = 12.dp,
    ),

    /**
     * Web `h-control`: as tall as the field beside it. Its height and radius follow
     * [build.raft.designsystem.theme.RaftControlMetrics.height] and `controlRadius` at
     * composition; the values here are the touch ones.
     */
    Control(height = 44.dp, radius = 10.dp, horizontalPadding = 10.dp, verticalPadding = 4.dp, iconSize = 14.dp),
}

/**
 * What ends a [RaftPickerTriggerButton]: the [Chevron] of a trigger that opens a menu, or the ×
 * of an applied filter that a press removes ([Remove]).
 */
enum class RaftPickerTriggerEndMark {
    Chevron,
    Remove,
}

/** raft-ui FilterChipRemove `pointer-coarse:after:-inset-y-2.5 -left-1.5 -right-3.5`. */
internal val RaftFilterChipRemoveReach = RaftTouchReach(start = 6.dp, top = 10.dp, end = 14.dp, bottom = 10.dp)

/**
 * The filter in effect beside a filter's [RaftPickerTriggerButton], with an × that clears
 * it (slock ThreadsInbox `ActiveFilterChip`, raft-design mockup s1-option-a). raft-ui has
 * no standalone chip (its chips are Combobox parts), so this is the applied filter's look
 * (PickerTriggerButton with a value: `info-soft`, no ring, 32dp, control radius,
 * `foreground` footnote semibold) with the combobox chip's remove button at 24dp: 10dp
 * in at the start, 4dp at the end, 6dp gaps, a 14dp [leadingIcon]. The label truncates
 * before the ×. The × is [removeLabel] to assistive tech. By touch it takes taps 44dp tall
 * and wide, but not centred (raft-ui 0.73 FilterChipRemove): 10dp above and below it, only
 * the 6dp gap toward the label, so a tap on the label's end isn't a tap on ×, and 14dp toward
 * the end, 10dp past the chip. Keep the next control at least 16dp after the chip, or end the
 * row with it.
 */
@Composable
fun RaftFilterChip(
    text: String,
    onRemove: () -> Unit,
    removeLabel: String,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    Row(
        modifier
            .heightIn(min = 32.dp)
            .background(colors.infoSoft, RoundedCornerShape(RaftRadius.Control))
            .padding(start = 10.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            CompositionLocalProvider(LocalRaftContentColor provides colors.foreground) {
                Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) { leadingIcon() }
            }
        }
        RaftText(
            text,
            Modifier.weight(1f, fill = false),
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        RaftComboboxChipRemove(removeLabel, onRemove, size = 24.dp, touchReach = RaftFilterChipRemoveReach)
    }
}
