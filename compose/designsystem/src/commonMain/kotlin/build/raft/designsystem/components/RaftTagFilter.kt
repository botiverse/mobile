package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.joinList
import build.raft.designsystem.theme.raftFormatString
import build.raft.designsystem.tokens.RaftRadius

/**
 * How many of a [RaftTagFilter]'s values show as tags (raft-ui TagFilter `maxTagCount`).
 */
@Immutable
sealed interface RaftTagFilterMaxTagCount {
    /**
     * `"responsive"` (the default): as many tags as fit the group's room, then `+N`. The group is
     * at most [RaftTagFilterMaxWidth] wide, or what its parent gives it if less (a `widthIn` on
     * the filter's modifier sets another cap). Tags fold into `+N` before the name is cut, and
     * one tag always shows.
     */
    data object Responsive : RaftTagFilterMaxTagCount

    /** `"none"`: every tag, and the group wraps onto more lines. Only where the toolbar can grow taller. */
    data object None : RaftTagFilterMaxTagCount

    /** A number: at most [count] tags, then `+N`. */
    data class Count(val count: Int) : RaftTagFilterMaxTagCount
}

/** raft-ui TagFilter `data-has-value:max-w-80`: an applied filter's widest. */
val RaftTagFilterMaxWidth = 320.dp

/**
 * A filter of several values that shows them as tags (raft-ui TagFilter, 0.111.0; raft-design
 * Select › Filters, #1579; Artea's option C). Unset ([labels] empty) it is a
 * [RaftPickerTriggerButton] that says the filter's [name] with its chevron. Applied, the whole
 * filter is one `info-soft` group as high as the button (32dp, control radius):
 *
 * - the filter's [name] (with its optional 14dp [leadingIcon], no chevron): the trigger that
 *   opens the list ([onOpen]); it hovers and presses with the medium overlay on a box 2dp inside
 *   the group, and keeps it while [expanded];
 * - one 24dp tag per value ([labels], in the order chosen): `layer-canvas` with a 1dp `line-seam`
 *   ring, `text-caption` semibold, and an 18dp × 3dp inside its top, bottom and end that takes
 *   that value out ([onRemove] with its index);
 * - `+N` (mono, bold) for the tags that don't fit, which opens the list as the trigger does;
 * - with [clearable], a 24dp × after a 1dp seam, 4dp from the group's end, that clears the
 *   filter ([onClear]).
 *
 * [maxTagCount]: [RaftTagFilterMaxTagCount.Responsive] (default) folds tags into `+N` by width,
 * [RaftTagFilterMaxTagCount.None] wraps every tag, [RaftTagFilterMaxTagCount.Count] caps them.
 *
 * Accessibility, as raft-ui: the trigger, each tag's × and the clear × are sibling nodes (no
 * button in a button). Two keyboard (Tab) stops per filter: the trigger and the clear ×; a tag's
 * × is out of the Tab order (the keyboard unticks a value in the list) but a screen reader reaches
 * it, named [removeLabel] ("Remove Kirby"). `+N` is hidden from screen readers: the trigger's
 * name, [valueLabel], lists every value ("Assignee: Kirby, Tenny, Lagoon"). After a × removes a
 * value or clears the filter, focus goes to the trigger ([triggerFocusRequester]), whose new name
 * says what is left.
 *
 * The words default to [RaftTheme.strings] ([build.raft.designsystem.theme.RaftStrings.removeValue],
 * `clearFilter`, `filterValues`, `listPair`), which the app provides in its languages; pass your
 * own to override. The list itself is the caller's: compose it in [popup], which sits in the
 * filter's box so a [RaftMultiComboboxPicker] hangs from the group's start
 * ([RaftComboboxTagFilter] does that for you).
 *
 * The group is a `SubcomposeLayout` (the `+N` it composes depends on the room), so it answers no
 * intrinsic measurement: don't put it under an `IntrinsicSize` row or column.
 *
 * Touch: the trigger takes taps 44dp tall, each tag's × 24dp square, `+N` across the gaps beside
 * it and the group's height, the clear × 44dp tall reaching 10dp past the group's end, so keep the
 * next control 16dp after it.
 */
@Composable
fun RaftTagFilter(
    name: String,
    labels: List<String>,
    onOpen: () -> Unit,
    onRemove: (index: Int) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    maxTagCount: RaftTagFilterMaxTagCount = RaftTagFilterMaxTagCount.Responsive,
    clearable: Boolean = true,
    expanded: Boolean = false,
    valueLabel: String? = null,
    removeLabel: ((String) -> String)? = null,
    clearFilterLabel: String? = null,
    triggerFocusRequester: FocusRequester = remember { FocusRequester() },
    iconOnly: Boolean = false,
    minHeight: Dp = 32.dp,
    triggerTestTag: String? = null,
    popup: @Composable () -> Unit = {},
) {
    val strings = RaftTheme.strings
    // After a × removes a value or clears the filter, focus goes to the trigger once the
    // removal has been composed (raft-ui: a layout effect after the commit).
    var refocus by remember { mutableIntStateOf(0) }
    LaunchedEffect(refocus) {
        if (refocus > 0) triggerFocusRequester.requestFocus()
    }
    val compactTrigger = iconOnly && leadingIcon != null
    Box(modifier) {
        if (labels.isEmpty()) {
            val trigger: @Composable () -> Unit = {
                RaftPickerTriggerButton(
                    text = if (compactTrigger) "" else name,
                    onClick = onOpen,
                    modifier =
                        Modifier
                            .heightIn(min = minHeight)
                            .focusRequester(triggerFocusRequester)
                            .then(if (compactTrigger) Modifier.semantics { contentDescription = name } else Modifier)
                            .then(if (triggerTestTag != null) Modifier.testTag(triggerTestTag) else Modifier),
                    leadingIcon = leadingIcon,
                    horizontalPadding =
                        if (compactTrigger) RaftFitToolbarDefaults.IconPickerPadding else RaftPickerTriggerSize.Default.horizontalPadding,
                    contentGap = if (compactTrigger) RaftFitToolbarDefaults.IconFilterGap else 6.dp,
                )
            }
            if (compactTrigger) RaftTooltip(name) { trigger() } else trigger()
        } else {
            val triggerName = valueLabel ?: raftFormatString(strings.filterValues, name, strings.joinList(labels))
            val removeName = removeLabel ?: { label: String -> raftFormatString(strings.removeValue, label) }
            val clearName = clearFilterLabel ?: raftFormatString(strings.clearFilter, name)
            val currentOnRemove by rememberUpdatedState(onRemove)
            val currentOnClear by rememberUpdatedState(onClear)
            // At a FitToolbar's filterLabels give-way step, tags fold to the first one + +N and the name gives way to its icon.
            val effectiveMaxTagCount =
                if (compactTrigger && maxTagCount == RaftTagFilterMaxTagCount.Responsive) {
                    RaftTagFilterMaxTagCount.Count(1)
                } else {
                    maxTagCount
                }
            RaftTagFilterGroup(
                count = labels.size,
                maxTagCount = effectiveMaxTagCount,
                clearable = clearable,
                minHeight = minHeight,
                trigger = {
                    RaftTagFilterTrigger(
                        name = name,
                        valueLabel = triggerName,
                        onClick = onOpen,
                        expanded = expanded,
                        leadingIcon = leadingIcon,
                        focusRequester = triggerFocusRequester,
                        iconOnly = compactTrigger,
                        minHeight = minHeight,
                        triggerTestTag = triggerTestTag,
                    )
                },
                tag = { index ->
                    // A slot left from a longer list may recompose once before the layout drops it.
                    val label = labels.getOrNull(index)
                    if (label != null) {
                        RaftTagFilterTag(
                            label = label,
                            removeLabel = removeName(label),
                            onRemove = {
                                currentOnRemove(index)
                                refocus++
                            },
                        )
                    }
                },
                more = { hidden -> RaftTagFilterMore(hidden, onOpen) },
                clear = {
                    RaftTagFilterClear(clearName) {
                        currentOnClear()
                        refocus++
                    }
                },
            )
        }
        popup()
    }
}

/**
 * [RaftTagFilter] over a [RaftMultiComboboxPicker] (raft-ui `ComboboxTagFilter`): the filter of
 * several [values] of [options], whose list (titled [name], with Clear while values are chosen)
 * opens from the trigger and `+N`, as a popover under the group on a wide window and a sheet with
 * [doneLabel] on a phone. A pick adds its tag at the end, keeping the order values were chosen in;
 * the list stays open while people choose. A tag's label is [tagLabelOf] if given, else its
 * option's [RaftComboboxOption.triggerLabel] or [RaftComboboxOption.label]. Set [searchable] = false
 * for short fixed value lists (Status, Search Scope) that need no search row. Pass [expanded] and
 * [onExpandedChange] when a parent toolbar enforces one open filter popup at a time.
 */
@Composable
fun <T> RaftComboboxTagFilter(
    name: String,
    options: List<RaftComboboxOption<T>>,
    values: List<T>,
    onValuesChange: (List<T>) -> Unit,
    emptyText: (query: String) -> String,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    maxTagCount: RaftTagFilterMaxTagCount = RaftTagFilterMaxTagCount.Responsive,
    clearable: Boolean = true,
    searchPlaceholder: String = "Search",
    doneLabel: String = "Done",
    clearLabel: String? = RaftTheme.strings.clear,
    valueLabel: String? = null,
    removeLabel: ((String) -> String)? = null,
    clearFilterLabel: String? = null,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
    searchable: Boolean = true,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    iconOnly: Boolean = false,
    minHeight: Dp = 32.dp,
    triggerTestTag: String? = null,
    width: Dp = RaftComboboxPopoverWidth,
    tagLabelOf: ((T) -> String)? = null,
) {
    var internalExpanded by remember { mutableStateOf(false) }
    val isExpanded = expanded ?: internalExpanded
    var query by remember { mutableStateOf("") }
    val setExpanded: (Boolean) -> Unit = { next ->
        if (!next) query = ""
        if (onExpandedChange != null) onExpandedChange(next) else internalExpanded = next
    }
    LaunchedEffect(isExpanded) {
        if (!isExpanded && query.isNotEmpty()) query = ""
    }
    val focusRequester = remember { FocusRequester() }
    val labels =
        values.map { v ->
            tagLabelOf?.invoke(v)
                ?: options.firstOrNull { it.value == v }?.let { it.triggerLabel ?: it.label }
                ?: v.toString()
        }
    RaftTagFilter(
        name = name,
        labels = labels,
        onOpen = { setExpanded(!isExpanded) },
        onRemove = { index -> onValuesChange(values.filterIndexed { i, _ -> i != index }) },
        onClear = { onValuesChange(emptyList()) },
        modifier = modifier,
        leadingIcon = leadingIcon,
        maxTagCount = maxTagCount,
        clearable = clearable,
        expanded = isExpanded,
        valueLabel = valueLabel,
        removeLabel = removeLabel,
        clearFilterLabel = clearFilterLabel,
        triggerFocusRequester = focusRequester,
        iconOnly = iconOnly,
        minHeight = minHeight,
        triggerTestTag = triggerTestTag,
        popup = {
            RaftMultiComboboxPicker(
                expanded = isExpanded,
                values = values,
                options = options,
                // Ticking adds at the end, so the tags keep the order the values were chosen in.
                onValuesChange = { next -> onValuesChange(values.filter { it in next } + next.filter { it !in values }) },
                onDismissRequest = { setExpanded(false) },
                title = name,
                emptyText = emptyText,
                query = query,
                onQueryChange = { query = it },
                searchPlaceholder = searchPlaceholder,
                doneLabel = doneLabel,
                clearLabel = clearLabel,
                width = width,
                returnFocusTo = focusRequester,
                optionLeading = optionLeading,
                searchable = searchable,
            )
        },
    )
}

/** tag-filter.tsx `root`: `gap-1`, `pe-1`; with `wrap`, `py-1`. */
private val TagFilterGap = 4.dp
private val TagFilterEndPadding = 4.dp
private val TagFilterWrapPadding = 4.dp

/** `ms-0.5` on the clear ×, after the gap: the seam sits in the middle of the 6dp. */
private val TagFilterClearMargin = 2.dp

/** raft-ui TagFilterTag `min-w-14` (0.111.2, #1583): a tag gives way down to this before the name. */
private val TagFilterTagMinWidth = 56.dp

/**
 * CSS flex-shrink over the tags: [overflow] is taken from them in proportion to their widths,
 * none below its floor; a tag that reaches its floor freezes and the rest share what's left.
 */
internal fun raftTagFilterShrinkTags(widths: List<Int>, floors: List<Int>, overflow: Int): List<Int> {
    val out = widths.toMutableList()
    val frozen = BooleanArray(widths.size) { widths[it] <= floors[it] }
    var left = overflow
    while (left > 0) {
        val open = out.indices.filter { !frozen[it] }
        if (open.isEmpty()) break
        val basis = open.sumOf { widths[it].toLong() }.coerceAtLeast(1)
        var taken = 0
        var froze = false
        open.forEach { i ->
            val want = ((left.toLong() * widths[i] + basis - 1) / basis).toInt()
            val take = minOf(want, out[i] - floors[i], left - taken)
            out[i] -= take
            taken += take
            if (out[i] <= floors[i]) { frozen[i] = true; froze = true }
        }
        left -= taken
        if (!froze && taken == 0) break
    }
    return out
}

/** `pointer-coarse:in-data-[size=sm]:after:inset-[-3px]`: a tag's × takes taps 24dp square. */
private val TagFilterTagRemoveReach = RaftTouchReach(start = 3.dp, top = 3.dp, end = 3.dp, bottom = 3.dp)

/**
 * The clear × `pointer-coarse:after:-inset-2.5`, except toward the tag before it, where only
 * the 6dp between them reach (a later sibling takes a finger first in Compose).
 */
private val TagFilterClearReach = RaftTouchReach(start = 6.dp, top = 10.dp, end = 10.dp, bottom = 10.dp)

/** `+N` by touch: across the gaps beside it and the group's height (its 16dp line plus 8dp each way). */
private val TagFilterMoreReach = RaftTouchReach(start = 4.dp, top = 8.dp, end = 4.dp, bottom = 8.dp)

/**
 * The applied group: lays out the trigger, the tags that show, `+N` and the clear ×, on one line
 * (folding or capping the tags) or wrapping ([RaftTagFilterMaxTagCount.None]).
 */
@Composable
private fun RaftTagFilterGroup(
    count: Int,
    maxTagCount: RaftTagFilterMaxTagCount,
    clearable: Boolean,
    minHeight: Dp,
    trigger: @Composable () -> Unit,
    tag: @Composable (index: Int) -> Unit,
    more: @Composable (hidden: Int) -> Unit,
    clear: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Control)
    val wrap = maxTagCount == RaftTagFilterMaxTagCount.None
    SubcomposeLayout(
        Modifier
            .raftSlot("tag-filter")
            .semantics { isTraversalGroup = true }
            .background(colors.infoSoft, shape),
    ) { constraints ->
        val gap = TagFilterGap.roundToPx()
        val endPadding = TagFilterEndPadding.roundToPx()
        val clearMargin = TagFilterClearMargin.roundToPx()
        val minHeightPx = minHeight.roundToPx()
        val room = minOf(constraints.maxWidth, RaftTagFilterMaxWidth.roundToPx())
        val loose = Constraints(maxWidth = (room - endPadding).coerceAtLeast(0))

        val triggerMeasurable = subcompose(TagFilterSlot.Trigger, trigger).first()
        val clearMeasurable = if (clearable) subcompose(TagFilterSlot.Clear, clear).first() else null

        val triggerWidth = triggerMeasurable.maxIntrinsicWidth(Constraints.Infinity)
        val clearWidth = clearMeasurable?.maxIntrinsicWidth(Constraints.Infinity)?.plus(clearMargin) ?: 0

        val shown =
            when (maxTagCount) {
                RaftTagFilterMaxTagCount.None -> count
                is RaftTagFilterMaxTagCount.Count -> maxTagCount.count.coerceIn(0, count)
                RaftTagFilterMaxTagCount.Responsive -> {
                    // The ruler (raft-ui `tag-filter-ruler`): every tag, measured and never placed,
                    // silent to screen readers; its `+N` says every value, as raft-ui measures it.
                    val rulerWidths =
                        (0 until count).map { i ->
                            subcompose(TagFilterSlot.TagRuler(i)) { Box(Modifier.clearAndSetSemantics {}) { tag(i) } }
                                .first()
                                .maxIntrinsicWidth(Constraints.Infinity)
                        }
                    val moreWidth =
                        subcompose(TagFilterSlot.MoreRuler) { more(count) }.first().maxIntrinsicWidth(Constraints.Infinity)
                    raftFitTagCount(
                        tags = rulerWidths,
                        room = room,
                        fixed = triggerWidth + gap + (if (clearable) clearWidth + gap else 0) + endPadding,
                        more = moreWidth,
                        gap = gap,
                    )
                }
            }
        val hidden = count - shown
        val tagMeasurables = (0 until shown).map { i -> subcompose(TagFilterSlot.Tag(i)) { tag(i) }.first() }
        val tagWidths = tagMeasurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val moreMeasurable = if (hidden > 0) subcompose(TagFilterSlot.More) { more(hidden) }.first() else null

        if (wrap) {
            // flex-wrap: every item at most the line's width, lines 4dp apart, items centred in their line.
            val items = buildList {
                add(triggerMeasurable.measure(loose) to 0)
                tagMeasurables.forEach { add(it.measure(loose) to 0) }
                clearMeasurable?.let { add(it.measure(loose) to clearMargin) }
            }
            val lineMax = (room - endPadding).coerceAtLeast(0)
            val lines = mutableListOf<MutableList<Pair<Placeable, Int>>>()
            var x = 0
            items.forEach { item ->
                val w = item.second + item.first.width
                if (lines.isEmpty() || (x > 0 && x + gap + w > lineMax)) {
                    lines.add(mutableListOf(item))
                    x = w
                } else {
                    lines.last().add(item)
                    x += gap + w
                }
            }
            val lineWidths = lines.map { line -> line.sumOf { it.first.width + it.second } + gap * (line.size - 1) }
            val lineHeights = lines.map { line -> line.maxOf { it.first.height } }
            val padY = TagFilterWrapPadding.roundToPx()
            val width =
                (if (lines.size == 1) lineWidths.first() + endPadding else room)
                    .coerceIn(constraints.minWidth, constraints.maxWidth)
            val height =
                maxOf(minHeightPx, padY * 2 + lineHeights.sum() + gap * (lines.size - 1))
                    .coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(width, height) {
                var y = padY
                lines.forEachIndexed { li, line ->
                    var lx = 0
                    line.forEach { (p, margin) ->
                        lx += margin
                        p.placeRelative(lx, y + (lineHeights[li] - p.height) / 2)
                        lx += p.width + gap
                    }
                    y += lineHeights[li] + gap
                }
            }
        } else {
            // One line, when even one tag doesn't fit: the tags give way first, by width, each down
            // to `min-w-14` (a letter, the ellipsis and its ×), and only then the name truncates
            // (raft-ui 0.111.2, raft-design #1583: the trigger's `shrink-[0.00001]`, so the filter
            // keeps saying what it is). `+N` and the clear × keep their size.
            val moreWidth = moreMeasurable?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
            val itemCount = 1 + shown + (if (moreMeasurable != null) 1 else 0) + (if (clearMeasurable != null) 1 else 0)
            val total = triggerWidth + tagWidths.sum() + moreWidth + clearWidth + gap * (itemCount - 1) + endPadding
            val tagMin = TagFilterTagMinWidth.roundToPx()
            val tagFloors = tagWidths.map { minOf(it, tagMin) }
            val tagShrunk = raftTagFilterShrinkTags(tagWidths, tagFloors, (total - room).coerceAtLeast(0))
            val nameOverflow = (total - room - (tagWidths.sum() - tagShrunk.sum())).coerceAtLeast(0)
            val widths = listOf((triggerWidth - nameOverflow).coerceAtLeast(0)) + tagShrunk
            val placeables = buildList {
                add(triggerMeasurable.measure(Constraints(maxWidth = widths[0])) to 0)
                tagMeasurables.forEachIndexed { i, m -> add(m.measure(Constraints(maxWidth = widths[i + 1])) to 0) }
                moreMeasurable?.let { add(it.measure(Constraints()) to 0) }
                clearMeasurable?.let { add(it.measure(Constraints()) to clearMargin) }
            }
            val contentWidth = placeables.sumOf { it.first.width + it.second } + gap * (placeables.size - 1)
            val width = (contentWidth + endPadding).coerceIn(constraints.minWidth, constraints.maxWidth)
            val height = maxOf(minHeightPx, placeables.maxOf { it.first.height }).coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(width, height) {
                var lx = 0
                placeables.forEach { (p, margin) ->
                    lx += margin
                    p.placeRelative(lx, (height - p.height) / 2)
                    lx += p.width + gap
                }
            }
        }
    }
}

private sealed interface TagFilterSlot {
    data object Trigger : TagFilterSlot

    data class Tag(val index: Int) : TagFilterSlot

    data class TagRuler(val index: Int) : TagFilterSlot

    data object MoreRuler : TagFilterSlot

    data object More : TagFilterSlot

    data object Clear : TagFilterSlot
}

/**
 * raft-ui `fitTagCount`: how many tags fit [room], given their widths in order, what is always
 * there ([fixed]: the name, the clear × and the padding, each with its gap) and `+N`'s width
 * ([more]) when some are folded. Folds tags before the name is cut, and always keeps one.
 */
internal fun raftFitTagCount(tags: List<Int>, room: Int, fixed: Int, more: Int, gap: Int): Int {
    if (tags.isEmpty()) return 0
    fun total(k: Int): Int = fixed + tags.take(k).sumOf { it + gap } + (if (k < tags.size) more + gap else 0)
    for (k in tags.size downTo 2) {
        if (total(k) <= room) return k
    }
    return 1
}

/**
 * The applied trigger (`TagFilterTrigger` in the group): the name and its icon, `text-control`
 * semibold `foreground`, 10dp ends, no fill of its own. Hover, press and an open list lay the
 * medium overlay on a box 2dp inside the group's edge (radius 6dp), keyboard focus rings it.
 */
@Composable
private fun RaftTagFilterTrigger(
    name: String,
    valueLabel: String,
    onClick: () -> Unit,
    expanded: Boolean,
    leadingIcon: (@Composable () -> Unit)?,
    focusRequester: FocusRequester,
    iconOnly: Boolean = false,
    minHeight: Dp = 32.dp,
    triggerTestTag: String? = null,
) {
    val colors = RaftTheme.colors
    val source = remember { MutableInteractionSource() }
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Medium)
    val focused = raftIsFocused(source)
    val openFill = colors.fillMedium
    val content: @Composable () -> Unit = {
        Row(
            Modifier
                .raftSlot("tag-filter-trigger")
                // At least control height: large text grows the trigger instead of clipping its name.
                .heightIn(min = minHeight)
                .raftTouchTarget(true, source, onClick)
                .raftFocusRing(focused, RaftRadius.Control, colors)
                .drawBehind {
                    val color = if (expanded) openFill else overlay.value
                    if (color.alpha > 0f) {
                        val inset = 2.dp.toPx()
                        drawRoundRect(
                            color,
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - inset * 2, size.height - inset * 2),
                            cornerRadius = CornerRadius((RaftRadius.Control - 2.dp).toPx()),
                        )
                    }
                }
                .raftPointerHover(source)
                .focusRequester(focusRequester)
                .clickable(source, indication = null, role = Role.Button, onClick = onClick)
                .then(if (triggerTestTag != null) Modifier.testTag(triggerTestTag) else Modifier)
                .clearAndSetSemantics {
                    contentDescription = valueLabel
                    role = Role.Button
                }
                .padding(horizontal = if (iconOnly) RaftFitToolbarDefaults.IconPickerPadding else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (iconOnly && leadingIcon != null) {
                CompositionLocalProvider(LocalRaftContentColor provides colors.foreground) {
                    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) { leadingIcon() }
                }
            } else {
                RaftPickerTriggerContent(
                    gap = 6.dp,
                    leading =
                        leadingIcon?.let { icon ->
                            {
                                CompositionLocalProvider(LocalRaftContentColor provides colors.foreground) {
                                    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) { icon() }
                                }
                            }
                        },
                    label = {
                        RaftText(
                            name,
                            style = RaftTheme.typography.control.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.foreground,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailing = null,
                )
            }
        }
    }
    if (iconOnly) RaftTooltip(valueLabel) { content() } else content()
}

/**
 * One value (`TagFilterTag`, ComboboxChip `size="sm"`): 24dp, chip radius, `layer-canvas` with
 * a 1dp `line-seam` ring outside, 8dp before the label and 3dp after the ×, 4dp between them;
 * `text-caption` semibold `foreground`, cut with an ellipsis; an 18dp × (12dp glyph, sticker
 * radius, medium fill when pressed or hovered) out of the Tab order.
 */
@Composable
private fun RaftTagFilterTag(label: String, removeLabel: String, onRemove: () -> Unit) {
    val colors = RaftTheme.colors
    Row(
        Modifier
            .raftSlot("tag-filter-tag")
            .heightIn(min = 24.dp)
            .raftOuterRing(colors.lineSeam, 1.dp, RaftRadius.Chip)
            .background(colors.layerCanvas, RoundedCornerShape(RaftRadius.Chip))
            .padding(start = 8.dp, end = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            label,
            Modifier.weight(1f, fill = false),
            style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foreground,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        RaftComboboxChipRemove(
            removeLabel,
            onRemove,
            size = 18.dp,
            touchReach = TagFilterTagRemoveReach,
            glyphSize = 12.dp,
            focusable = false,
        )
    }
}

/** `+N` (`TagFilterMore`): `text-mono-meta` bold, 2dp ends; opens the list; hidden from screen readers. */
@Composable
private fun RaftTagFilterMore(hidden: Int, onOpen: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val currentOnOpen by rememberUpdatedState(onOpen)
    RaftExactTouchBounds {
        Box(
            Modifier
                .raftSlot("tag-filter-more")
                .raftTouchReachArea(TagFilterMoreReach, true, source) { currentOnOpen() }
                .clearAndSetSemantics {}
                .pointerInput(Unit) { detectTapGestures { currentOnOpen() } }
                .padding(horizontal = 2.dp),
        ) {
            RaftText(
                "+$hidden",
                style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Bold),
                color = RaftTheme.colors.foreground,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * The clear × (`TagFilterClear`): 24dp, a 14dp glyph, sticker radius, the medium fill when pressed
 * or hovered; a 1dp `line-seam` seam 3dp before it, 16dp tall. The filter's second Tab stop.
 */
@Composable
private fun RaftTagFilterClear(label: String, onClear: () -> Unit) {
    val seam = RaftTheme.colors.lineSeam
    RaftComboboxChipRemove(
        label,
        onClear,
        size = 24.dp,
        touchReach = TagFilterClearReach,
        glyphSize = 14.dp,
        modifier =
            Modifier.raftSlot("tag-filter-clear").drawBehind {
                val w = 1.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) -3.dp.toPx() else size.width + 3.dp.toPx() - w
                drawRect(seam, topLeft = Offset(x, 4.dp.toPx()), size = Size(w, size.height - 8.dp.toPx()))
            },
    )
}
