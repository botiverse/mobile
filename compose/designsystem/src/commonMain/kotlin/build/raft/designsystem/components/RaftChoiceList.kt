package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftOpacity
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/** raft-ui ChoiceList metrics (choice-list.recipe.ts, choice-list.md), at the touch sizes. */
object RaftChoiceListDefaults {
    /** "the box shows only once the list is longer than a glance, above 5 items" (`search="auto"`). */
    const val SearchAbove: Int = 5

    /** `max-h-72`: with the search box on, the rows scroll inside the frame past 288dp. */
    val ScrollMaxHeight: Dp = 288.dp

    /** `pointer-coarse:min-h-11`: a one-line row is 44dp on a touch screen. */
    val RowMinHeight: Dp = 44.dp

    /** `pr-11`: the end of a row with an action keeps 44dp for it. */
    val ActionInset: Dp = 44.dp
}

/** raft-ui ChoiceList `search`: when the search field shows above the frame. */
enum class RaftChoiceListSearch {
    /**
     * `search="always"`: people recall what they want, such as a person they know by name (Add
     * members), so the field shows at any count.
     */
    Always,

    /**
     * `search="auto"`: people recognise the right row by comparing what the rows say, so the field
     * shows only above [RaftChoiceListDefaults.SearchAbove] items; back to that many or fewer, it
     * goes, and its text with it.
     */
    Auto,
}

/** The frame's border: `line-hairline`, or `danger-strong` while [invalid] and [enabled] (disabled wins). */
@Composable
private fun raftChoiceListFrameBorder(invalid: Boolean, enabled: Boolean) =
    if (invalid && enabled) RaftTheme.colors.dangerStrong else RaftTheme.colors.lineHairline

/**
 * One row of a [RaftChoiceList] or [RaftMultiChoiceList]: its [value], [label] (also what the
 * search matches, unless [searchText] is given) and up to two [descriptions] under it. A blank
 * description is left out, never drawn empty. Colour inside a line is the caller's (a used-up
 * quota window in `warning-strong`). [media] (an avatar) sits between the mark and the name,
 * centred on the name's line; [labelTrailing] (an App badge) follows the name, which truncates
 * first; [group] names the row's [RaftChoiceListGroup] in a [RaftMultiChoiceList].
 *
 * [metaGroups]: a line given as groups (raft-ui 0.115.0 ChoiceList `meta: { groups }`,
 * botiverse/slock#18260), for facts people compare across rows, none of which may be cut: it
 * wraps by groups ([RaftChoiceListMetaLine]) and still counts as one of the two lines, the last;
 * with it, one description line shows above it.
 */
@Immutable
class RaftChoiceListItem<T>(
    val value: T,
    val label: String,
    val descriptions: List<AnnotatedString> = emptyList(),
    val enabled: Boolean = true,
    val searchText: String? = null,
    val media: (@Composable () -> Unit)? = null,
    val labelTrailing: (@Composable () -> Unit)? = null,
    val group: String? = null,
    /**
     * Optional inline trailing action (e.g. an Upgrade button on a disabled at-limit row), laid out
     * beside the selectable/toggleable area so text buttons reserve their exact width without
     * overlapping descriptions or toggling the row.
     */
    val trailingAction: (@Composable () -> Unit)? = null,
    val metaGroups: List<RaftChoiceListMetaGroup> = emptyList(),
    /** The label wraps and shows in full (a question card's option, at most 40 characters) rather than ending in an ellipsis. */
    val wrapLabel: Boolean = false,
)

/** A heading over the rows of one kind (Agents, People) in a [RaftMultiChoiceList]. */
@Immutable
class RaftChoiceListGroup(val value: String, val label: String)

/**
 * raft-ui ChoiceList (single choice; raft-design #767, `choice-list.md`): an always-open list to
 * choose one of any number of [items] when choosing is the dialog's main content (where to move
 * an agent). Never a dropdown, at 3 items or at 300.
 *
 * - The frame: `layer-card`, a hairline border, `radius-container`, 4dp inside; rows 2dp apart.
 * - A row: the radio circle centred on the name's line, 10dp before the name (`text-subhead`
 *   600) and its description lines (`text-footnote` `foreground-muted`), each cut off on its
 *   own line. 44dp for one line (12dp above and below the name), each line adding its own
 *   height. The whole row chooses; `brand-soft` under a mouse, the press overlay on press.
 *   Disabled rows choose nothing: the mark and name take the disabled ink, the media fades and the
 *   lines under the name drop only to `foreground-hint` (raft-ui 0.116.2).
 * - [action]: a button at the row's end (a 32dp ghost [RaftIconButton] "Studio Mac details"),
 *   centred on the name's line, outside the row's selectable node, so pressing it chooses
 *   nothing and it is not read into the radio's name. Rows keep 44dp at their end for it.
 * - Above [RaftChoiceListDefaults.SearchAbove] items a search field ([searchPlaceholder], the
 *   clear button [clearSearchLabel]) sits above the frame, the rows scroll inside the frame
 *   past 288dp, and the search never takes focus by itself. The rows chosen when the search
 *   text last changed stay first, above the matches; searching never changes the choice. With
 *   nothing else matching, [noMatchLabel] sits under them. Back to 5 items or fewer, the field
 *   goes and its text with it.
 * - No items: [emptyLabel] in the frame, no rows and no search.
 * - [groups]: each item names its group; rows come under their group's heading in the groups'
 *   order, as in [RaftMultiChoiceList] (raft-ui ChoiceList `groups`: Pi's "Sign in with an
 *   account" / "Use an API key"), items of no known group last with no heading.
 *
 * - [onItemClick]: every tap on an enabled row, the chosen one included, after any
 *   [onValueChange]. [onValueChange] only reports a new choice; a question card that moves on
 *   when an option is tapped needs the tap itself, so tapping the already-chosen answer again
 *   (after going back) moves on too (web ActionCardChoiceField's row click).
 * - [invalid]: the frame's border turns `danger-strong`, as an invalid field's control does
 *   (raft-ui Field "Invalid"; the web's question card passes `border-danger-strong` to its
 *   ChoiceList). Disabled wins over invalid.
 *
 * - [footer]: optional content pinned at the bottom of the frame under a hairline `lineSeam`
 *   divider, outside the scrollable rows and unaffected by search filtering (for example, a
 *   question card's sticky "Other…" [RaftChoiceListRadioRow] under a >4-option list, slock#20347).
 * - [listFocusRequester]: optional [FocusRequester] attached to the currently chosen visible
 *   enabled row (else the first visible enabled row), never the search field, so returning focus
 *   after Undo or failed validation lands on the options rather than the search box.
 * - The keyboard: the search field's Search key calls [onSearch], or by default hides the
 *   keyboard (the rows already follow the text); choosing a row or dragging the rows hides it too
 *   and clears focus ([rememberRaftKeyboardDismiss]).
 *
 * raft-ui holds no copy: every word is the caller's. Deviation: the touch sizes always apply
 * (a phone app). Several choices and `fill`: [RaftMultiChoiceList].
 */
@Composable
fun <T> RaftChoiceList(
    items: List<RaftChoiceListItem<T>>,
    value: T?,
    onValueChange: (T) -> Unit,
    searchPlaceholder: String,
    clearSearchLabel: String,
    noMatchLabel: String,
    emptyLabel: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    initialQuery: String = "",
    action: (@Composable (RaftChoiceListItem<T>) -> Unit)? = null,
    groups: List<RaftChoiceListGroup> = emptyList(),
    onItemClick: ((T) -> Unit)? = null,
    invalid: Boolean = false,
    onSearch: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    listFocusRequester: FocusRequester? = null,
) {
    val colors = RaftTheme.colors
    val searchable = items.size > RaftChoiceListDefaults.SearchAbove
    var query by remember { mutableStateOf(initialQuery) }
    LaunchedEffect(searchable) { if (!searchable) query = "" }
    val needle = if (searchable) query.trim().lowercase() else ""
    // Taken when the text changes, not when the choice does: a row never moves under the finger.
    val pinned = remember(needle) { value }
    val chosen = if (needle.isEmpty()) null else items.firstOrNull { it.value == pinned }
    val matches =
        if (needle.isEmpty()) {
            items
        } else {
            items.filter { it !== chosen && (it.searchText ?: it.label).lowercase().contains(needle) }
        }
    val visible = if (chosen != null) listOf(chosen) + matches else matches
    val noMatches = needle.isNotEmpty() && matches.isEmpty()
    val frameShape = RoundedCornerShape(RaftRadius.Container)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (searchable) {
            RaftTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = searchPlaceholder,
                enabled = enabled,
                leading = { RaftGlyphIcon(RaftGlyph.Search, size = 18.dp) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = rememberRaftSearchKeyboardActions(onSearch),
                trailingAction =
                    if (query.isNotEmpty()) {
                        { RaftTextFieldClearAction(onClear = { query = "" }, label = clearSearchLabel, enabled = enabled) }
                    } else {
                        null
                    },
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.layerCard, frameShape)
                .border(RaftStroke.Hairline, raftChoiceListFrameBorder(invalid, enabled), frameShape)
                .raftDismissKeyboardOnDrag(),
        ) {
            val scrollState = rememberScrollState()
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (searchable) Modifier.heightIn(max = RaftChoiceListDefaults.ScrollMaxHeight) else Modifier)
                    .then(if (searchable) Modifier.raftScrollbar(scrollState).verticalScroll(scrollState) else Modifier)
                    .padding(4.dp),
            ) {
                if (items.isEmpty()) {
                    ChoiceListNote(emptyLabel)
                } else {
                    val entries = raftMultiChoiceListEntries(visible, emptySet(), "", null, groups)
                    val focusTargetEntry =
                        if (listFocusRequester != null && enabled) {
                            entries.firstOrNull { it is RaftChoiceListEntry.Row && it.item.value == value && it.item.enabled }
                                ?: entries.firstOrNull { it is RaftChoiceListEntry.Row && it.item.enabled }
                        } else {
                            null
                        }
                    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // The rows in the search's order, under their groups' headings when there are groups.
                        entries.forEach { entry ->
                            when (entry) {
                                is RaftChoiceListEntry.Heading -> ChoiceListHeading(entry.group.label)
                                is RaftChoiceListEntry.Row -> {
                                    val item = entry.item
                                    ChoiceListRow(
                                        item = item,
                                        selected = item.value == value,
                                        enabled = enabled && item.enabled,
                                        multiple = false,
                                        onClick = {
                                            if (item.value != value) onValueChange(item.value)
                                            onItemClick?.invoke(item.value)
                                        },
                                        action = action,
                                        focusRequester = if (entry === focusTargetEntry) listFocusRequester else null,
                                    )
                                }
                            }
                        }
                    }
                    if (noMatches) ChoiceListNote(noMatchLabel)
                }
            }
            if (footer != null) {
                Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(colors.lineSeam))
                Box(Modifier.fillMaxWidth().padding(4.dp)) { footer() }
            }
        }
    }
}

/**
 * A single-choice radio row styled identically to [RaftChoiceList]'s own rows, for a sticky footer
 * option (e.g. a question card's "Other…" row under a >4-option list, slock#20347).
 */
@Composable
fun <T> RaftChoiceListRadioRow(
    item: RaftChoiceListItem<T>,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    Box(modifier.fillMaxWidth().selectableGroup()) {
        ChoiceListRow(
            item = item,
            selected = selected,
            enabled = enabled && item.enabled,
            multiple = false,
            onClick = onClick,
            action = null,
            focusRequester = focusRequester,
        )
    }
}

/**
 * raft-ui ChoiceList with `multiple` (choice-list.md, "Add Members"): a checkbox on each row,
 * [values] the chosen ones; the whole row ticks or unticks it.
 *
 * - [search]: [RaftChoiceListSearch.Always] (the default, `search="always"`: people recall a
 *   name) shows the search field at any count; [RaftChoiceListSearch.Auto] only above
 *   [RaftChoiceListDefaults.SearchAbove] items, clearing [query] when the items drop back.
 * - The search field never takes focus by itself (a touch screen), and its text is the caller's
 *   ([query], [onQueryChange]) so a [footer] or [noMatchLabel] can quote it. Rows match their
 *   `searchText` (else `label`) case-insensitively, or, when the caller runs its own search,
 *   [matchedValues] in its order.
 * - The rows chosen when the search text last changed stay first within their own group (Agents,
 *   Humans), ahead of that group's other matches; searching never changes the choice.
 * - [groups]: each item names its group; rows come under their group's heading (`text-caption`
 *   bold `foreground-hint`, 10dp in, 8dp above and 4dp under) in the groups' order, items of no
 *   known group last with no heading; an empty group draws no heading.
 * - [footer]: one row inside the frame under the rows, past a seam, that doesn't scroll with
 *   them (the way to make what isn't listed: "Create Agent").
 * - [fill]: the list takes the height it is given (pass a weight in [modifier]) and its rows
 *   scroll inside it; otherwise the rows scroll past 288dp.
 * - [lazy] false: the rows are a plain column, for a short list inside a form that scrolls
 *   itself (a question card's options). It is as tall as its rows, as raft-ui's frame is without
 *   a search field, and scrolls past 288dp only while the search field shows (or takes the given
 *   height with [fill]). [lazy] true (the default) is a lazy list, always held to 288dp.
 * - [invalid]: the frame's border turns `danger-strong` (see [RaftChoiceList]).
 * - No items: [emptyLabel] in the frame and no rows; nothing matching: [noMatchLabel] under the
 *   chosen rows.
 * - The keyboard, as [RaftChoiceList]: the Search key calls [onSearch] or hides it; ticking a
 *   row or dragging the rows hides it and clears focus.
 */
@Composable
fun <T> RaftMultiChoiceList(
    items: List<RaftChoiceListItem<T>>,
    values: Set<T>,
    onValuesChange: (Set<T>) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    searchPlaceholder: String,
    clearSearchLabel: String,
    noMatchLabel: String,
    emptyLabel: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    groups: List<RaftChoiceListGroup> = emptyList(),
    matchedValues: List<T>? = null,
    fill: Boolean = false,
    footer: (@Composable () -> Unit)? = null,
    search: RaftChoiceListSearch = RaftChoiceListSearch.Always,
    lazy: Boolean = true,
    invalid: Boolean = false,
    onSearch: (() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val searchable = search == RaftChoiceListSearch.Always || items.size > RaftChoiceListDefaults.SearchAbove
    // The field goes with its text: no search on rows no one can see filtered.
    LaunchedEffect(searchable) { if (!searchable && query.isNotEmpty()) onQueryChange("") }
    val needle = if (searchable) query.trim().lowercase() else ""
    // Taken when the text changes, not when the choice does: a row never moves under the finger.
    val pinned = remember(needle) { values }
    val entries = raftMultiChoiceListEntries(items, pinned, needle, matchedValues, groups)
    val noMatches = needle.isNotEmpty() && entries.none { it is RaftChoiceListEntry.Row && it.item.value !in pinned }
    val frameShape = RoundedCornerShape(RaftRadius.Container)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (searchable) {
            RaftTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = searchPlaceholder,
                enabled = enabled,
                leading = { RaftGlyphIcon(RaftGlyph.Search, size = 18.dp) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = rememberRaftSearchKeyboardActions(onSearch),
                trailingAction =
                    if (query.isNotEmpty()) {
                        { RaftTextFieldClearAction(onClear = { onQueryChange("") }, label = clearSearchLabel, enabled = enabled) }
                    } else {
                        null
                    },
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (fill) Modifier.weight(1f) else Modifier)
                .background(colors.layerCard, frameShape)
                .border(RaftStroke.Hairline, raftChoiceListFrameBorder(invalid, enabled), frameShape)
                .raftDismissKeyboardOnDrag(),
        ) {
            val toggle: (RaftChoiceListItem<T>) -> Unit = { row ->
                onValuesChange(if (row.value in values) values - row.value else values + row.value)
            }
            if (!lazy) {
                val scrolls = fill || searchable
                val scrollState = rememberScrollState()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            when {
                                fill -> Modifier.weight(1f)
                                searchable -> Modifier.heightIn(max = RaftChoiceListDefaults.ScrollMaxHeight)
                                else -> Modifier
                            },
                        )
                        // raft-ui 0.60 ScrollArea: the list's overlay scrollbar, as the lazy list's.
                        .then(if (scrolls) Modifier.raftScrollbar(scrollState).verticalScroll(scrollState) else Modifier)
                        .padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (items.isEmpty()) {
                        ChoiceListNote(emptyLabel)
                    } else {
                        entries.forEach { entry ->
                            when (entry) {
                                is RaftChoiceListEntry.Heading -> ChoiceListHeading(entry.group.label)
                                is RaftChoiceListEntry.Row -> {
                                    val row = entry.item
                                    key(row.value) {
                                        ChoiceListRow(
                                            item = row,
                                            selected = row.value in values,
                                            enabled = enabled && row.enabled,
                                            multiple = true,
                                            onClick = { toggle(row) },
                                            action = null,
                                        )
                                    }
                                }
                            }
                        }
                        if (noMatches) ChoiceListNote(noMatchLabel)
                    }
                }
            } else {
                val rows: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                    if (items.isEmpty()) {
                        item(key = "empty") { ChoiceListNote(emptyLabel) }
                    } else {
                        entries.forEach { entry ->
                            when (entry) {
                                is RaftChoiceListEntry.Heading ->
                                    item(key = "group:${entry.group.value}") { ChoiceListHeading(entry.group.label) }
                                is RaftChoiceListEntry.Row -> {
                                    val row = entry.item
                                    item(key = "row:${row.value}") {
                                        ChoiceListRow(
                                            item = row,
                                            selected = row.value in values,
                                            enabled = enabled && row.enabled,
                                            multiple = true,
                                            onClick = { toggle(row) },
                                            action = null,
                                        )
                                    }
                                }
                            }
                        }
                        if (noMatches) item(key = "no-match") { ChoiceListNote(noMatchLabel) }
                    }
                }
                val listState = rememberLazyListState()
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(if (fill) Modifier.weight(1f) else Modifier.heightIn(max = RaftChoiceListDefaults.ScrollMaxHeight))
                            // raft-ui 0.60 ScrollArea: the list's overlay scrollbar.
                            .raftScrollbar(listState),
                    state = listState,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    content = rows,
                )
            }
            if (footer != null) {
                Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(colors.lineSeam))
                Box(Modifier.fillMaxWidth().padding(4.dp)) { footer() }
            }
        }
    }
}

internal sealed interface RaftChoiceListEntry<out T> {
    class Heading(val group: RaftChoiceListGroup) : RaftChoiceListEntry<Nothing>

    class Row<T>(val item: RaftChoiceListItem<T>) : RaftChoiceListEntry<T>
}

/**
 * The rows a [RaftMultiChoiceList] draws, in order: the [pinned] (chosen when the search text
 * last changed) first, then the matches ([matchedValues] in their order when given, else each
 * row's search text containing [needle]); arranged under [groups]' headings in the groups'
 * order, rows of no known group last with no heading.
 */
internal fun <T> raftMultiChoiceListEntries(
    items: List<RaftChoiceListItem<T>>,
    pinned: Set<T>,
    needle: String,
    matchedValues: List<T>?,
    groups: List<RaftChoiceListGroup>,
): List<RaftChoiceListEntry<T>> {
    val visible =
        if (needle.isEmpty()) {
            items
        } else {
            val chosen = items.filter { it.value in pinned }
            val matches =
                if (matchedValues != null) {
                    val byValue = items.associateBy { it.value }
                    matchedValues.mapNotNull { byValue[it] }.filter { it.value !in pinned }
                } else {
                    items.filter { it.value !in pinned && (it.searchText ?: it.label).lowercase().contains(needle) }
                }
            chosen + matches
        }
    val known = groups.map { it.value }.toSet()
    val out = mutableListOf<RaftChoiceListEntry<T>>()
    groups.forEach { group ->
        val rows = visible.filter { it.group == group.value }
        if (rows.isNotEmpty()) {
            out += RaftChoiceListEntry.Heading(group)
            rows.forEach { out += RaftChoiceListEntry.Row(it) }
        }
    }
    visible.filter { it.group == null || it.group !in known }.forEach { out += RaftChoiceListEntry.Row(it) }
    return out
}

@Composable
private fun ChoiceListHeading(text: String) {
    Box(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp)) {
        RaftText(
            text,
            style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.Bold),
            color = RaftTheme.colors.foregroundHint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The keys that choose a focused row (selectable/toggleable's own: Enter, NumPad Enter, Space). */
private val RaftChoiceListActivationKeys = setOf(Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter)

@Composable
private fun <T> ChoiceListRow(
    item: RaftChoiceListItem<T>,
    selected: Boolean,
    enabled: Boolean,
    multiple: Boolean,
    onClick: () -> Unit,
    action: (@Composable (RaftChoiceListItem<T>) -> Unit)?,
    focusRequester: FocusRequester? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val source = remember { RaftDirectInteractionSource() }
    val isPressed = raftIsPressed(source)
    val isHovered = raftIsHovered(source)
    val isFocused = raftIsFocused(source)
    val pressed = enabled && isPressed
    val hovered = enabled && isHovered
    val focused = enabled && isFocused
    val dismissKeyboard = rememberRaftKeyboardDismiss()
    // A tap (finger, mouse, screen reader) ends typing; a row chosen with Enter or Space from a
    // hardware keyboard keeps its focus, so keyboard navigation goes on from it.
    val keyActivated = remember { BooleanArray(1) }
    val choose = {
        if (!keyActivated[0]) dismissKeyboard()
        keyActivated[0] = false
        onClick()
    }
    val labelStyle = typography.subhead.copy(fontWeight = FontWeight.SemiBold)
    val lineHeight = raftLineHeightDp(labelStyle.lineHeight, labelStyle.fontSize, LocalDensity.current)
    // (44 - 1lh) / 2: one line makes a 44dp row.
    val inset = ((RaftChoiceListDefaults.RowMinHeight - lineHeight) / 2).coerceAtLeast(0.dp)
    val chipShape = RoundedCornerShape(RaftRadius.Chip)
    val metaGroups = item.metaGroups.drawnMetaGroups()
    val lines = item.descriptions.filter { it.isNotBlank() }.take(if (metaGroups.isEmpty()) 2 else 1)
    val inlineTrailing = item.trailingAction
    val showInlineTrailing = inlineTrailing != null && action == null
    val rowContent: @Composable (Modifier) -> Unit = { rowModifier ->
        RaftFirstLineRow(
            lineHeight = lineHeight,
            gap = 10.dp,
            modifier =
                rowModifier
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                    .then(if (hovered) Modifier.background(colors.brandSoft, chipShape) else Modifier)
                    .raftPressOverlay(pressed, raftPressOverlayColor(RaftPressSurface.Paper, colors), RaftRadius.Chip)
                    .raftPointerHover(source)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key in RaftChoiceListActivationKeys) keyActivated[0] = true
                        false
                    }
                    .then(
                        if (multiple) {
                            Modifier.toggleable(selected, source, indication = null, enabled = enabled, role = Role.Checkbox, onValueChange = { choose() })
                        } else {
                            Modifier.selectable(selected, source, indication = null, enabled = enabled, role = Role.RadioButton, onClick = choose)
                        }
                    )
                    .heightIn(min = RaftChoiceListDefaults.RowMinHeight)
                    .padding(
                        start = 10.dp,
                        end =
                            when {
                                showInlineTrailing -> 8.dp
                                action != null -> RaftChoiceListDefaults.ActionInset
                                else -> 10.dp
                            },
                        top = inset,
                        bottom = inset,
                    ),
            control = {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (multiple) {
                        RaftCheckboxIndicator(checked = selected, enabled = enabled)
                    } else {
                        RaftRadioBox(selected, enabled, focused = focused, modifier = Modifier)
                    }
                    // `in-data-disabled:opacity-dimmed` (raft-ui 0.102.14): a full-colour avatar beside grey text looks live.
                    item.media?.let { media -> Box(Modifier.alpha(if (enabled) 1f else RaftOpacity.Dimmed)) { media() } }
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    RaftText(
                        item.label,
                        modifier = Modifier.weight(1f, fill = false),
                        style = labelStyle,
                        color = if (enabled) colors.foreground else colors.foregroundDisabled,
                        maxLines = if (item.wrapLabel) Int.MAX_VALUE else 1,
                        overflow = if (item.wrapLabel) TextOverflow.Clip else TextOverflow.Ellipsis,
                    )
                    item.labelTrailing?.invoke()
                }
                lines.forEach { line ->
                    RaftText(
                        line,
                        style = typography.footnote,
                        // raft-ui 0.116.2 (#1638): a disabled row's lines under the name drop only to
                        // `foreground-hint`, so the reason it can't be chosen stays readable.
                        color = if (enabled) colors.foregroundMuted else colors.foregroundHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (metaGroups.isNotEmpty()) RaftChoiceListMetaLine(metaGroups, enabled = enabled)
            }
        }
    }
    if (showInlineTrailing) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            rowContent(Modifier.weight(1f))
            Box(Modifier.padding(end = 8.dp)) { inlineTrailing?.invoke() }
        }
    } else {
        Box(Modifier.fillMaxWidth()) {
            rowContent(Modifier.fillMaxWidth())
            if (action != null) {
                // 32dp, centred on the name's line, 4dp from the row's end.
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = (inset + lineHeight / 2 - 16.dp).coerceAtLeast(0.dp), end = 4.dp),
                ) { action(item) }
            }
        }
    }
}

@Composable
private fun ChoiceListNote(text: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
        RaftText(text, style = RaftTheme.typography.callout, color = RaftTheme.colors.foregroundHint)
    }
}
