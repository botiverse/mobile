package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftMenuMetrics
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

// raft-ui 0.10.3 Combobox / ComboboxSelect (combobox.tsx, combobox-select.css).
// Where the list opens (raft-ui team, #proj-raft-ui):
// - picking one of a few values (at most [RaftComboboxSheetThreshold]): the anchored list
//   of a Select, no search, no keyboard;
// - picking one of more, typing a new value (`create`) or picking several: the search. On a
//   phone it is a bottom sheet with the search row at its top and the list filling it; on a
//   wide window ([RaftScale.Wide], the app's wide layout, where a dialog is centred instead of
//   a sheet too) it opens in place, raft-ui's Combobox popup under the trigger, as on the web
//   ([raftComboboxSearchPresentation]). The search row is not focused, so the keyboard comes
//   up only when it is tapped; with `create` it is focused on open (keyboard up).
// Rows are the menu's: the highlight is `brand-soft`, the current value is bold with a
// check, never a fill (States > Selected: value selection).

/**
 * The most values a one-value combobox lists in an anchored Select list; with more it
 * opens the bottom sheet with search. raft-design Select: "One of up to 10 values" is a
 * Select; more ("One or a few of many values, with search") is ComboboxSelect, which on a
 * phone is a bottom sheet (Page structure, overlays on a phone).
 */
const val RaftComboboxSheetThreshold = 10

/** Where a combobox's list opens. */
internal enum class RaftComboboxPresentation {
    /** Under the trigger, as wide as it: a Select's list ([RaftDropdownMenu]). */
    AnchoredList,

    /**
     * In place, under the trigger: raft-ui's Combobox popup with the search row at its top
     * ([RaftComboboxPopover]), the search on a wide window.
     */
    Popover,

    /** A bottom sheet with the search row at the top: the search on a phone. */
    Sheet,
}

/**
 * Where the list of a combobox with [optionCount] options opens in a window of [scale]: a
 * [multiple] pick, a combobox that [creates] values, or more than [RaftComboboxSheetThreshold]
 * options search ([raftComboboxSearchPresentation]); anything else is a Select's anchored list,
 * at every width.
 */
internal fun raftComboboxPresentation(optionCount: Int, creates: Boolean, multiple: Boolean, scale: RaftScale): RaftComboboxPresentation =
    if (multiple || creates || optionCount > RaftComboboxSheetThreshold) {
        raftComboboxSearchPresentation(scale)
    } else {
        RaftComboboxPresentation.AnchoredList
    }

/**
 * Where a combobox's search opens in a window of [scale], the one decision every searchable
 * pick takes ([RaftCombobox], [RaftMultiCombobox], [RaftComboboxPicker]): the app's wide layout
 * ([RaftScale.Wide], from [RaftScale.WideMinWidth], the width where a dialog is centred instead
 * of a sheet too, [raftDialogSheetCentered]) opens it in place, under its trigger, as the web's
 * Combobox popup; a phone or a split-screen half opens the bottom sheet.
 */
internal fun raftComboboxSearchPresentation(scale: RaftScale): RaftComboboxPresentation =
    if (scale == RaftScale.Wide) RaftComboboxPresentation.Popover else RaftComboboxPresentation.Sheet

/**
 * Whether a searchable pick opens in place in this window, under its trigger (a wide window),
 * rather than as the phone's bottom sheet: the decision [RaftCombobox] and [RaftComboboxPicker]
 * take ([raftComboboxSearchPresentation] of [RaftTheme.scale]). For a page that composes the
 * phone's sheet away from its trigger (a trigger in a list row the keyboard may scroll away) and
 * the popover next to it.
 */
@Composable
@ReadOnlyComposable
fun raftComboboxPickerInPlace(): Boolean = raftComboboxSearchPresentation(RaftTheme.scale) == RaftComboboxPresentation.Popover

/**
 * Whether the sheet's search row takes focus (and the keyboard) when it opens: only when
 * typing is the point, a combobox that [creates] values. A pure pick waits for a tap on it.
 */
internal fun raftComboboxFocusesSearch(creates: Boolean): Boolean = creates

/**
 * One value of a [RaftCombobox] / [RaftMultiCombobox]: its [label] (what the trigger and
 * the row show, and what search matches), an optional [description] (a second line that
 * says what the value means, `text-caption` `foreground-hint`; never the label again in
 * another form), the [group] it is listed under (consecutive options with the same group
 * share one group label), [keywords] that search matches too (an id, an email, a former
 * name), and whether it can be picked. [identifier]: the stored id the label names (a model's
 * `provider/modelId`), a one-line `text-mono-meta` `foreground-hint` line under the label that
 * truncates, search matches it, and it is visual help only (not announced); a [description]
 * takes its place (web RuntimeChoiceCombobox `renderOption`). Leave it null when it would read
 * as the label again. [badge]: a raft-ui Badge after the label, by default `Badge.Experimental`
 * (solid `success`) in the list and in the trigger; [badgeAppearance] / [badgeVariant] give it
 * another look (an outline "Recommended", a muted soft "Limited"), and [badgeInTrigger] = false
 * keeps it to the list (the closed field names the value only). [triggerLabel]: what the closed
 * trigger says when it differs from the list's label (a group heading in the list already says
 * part of it); the label otherwise. [wrapLabel]: when true, the row's label wraps in full
 * (`maxLines = Int.MAX_VALUE`) instead of clamping to two lines with an ellipsis, so a long
 * saved value (such as a custom or unlisted model id) can be read in full while the list is
 * open (web `RuntimeChoiceCombobox` `wrapLabel`, slock #20433); the closed trigger still clamps
 * to one line.
 */
@Immutable
data class RaftComboboxOption<out T>(
    val value: T,
    val label: String,
    val description: String? = null,
    val group: String? = null,
    val keywords: List<String> = emptyList(),
    val enabled: Boolean = true,
    val badge: String? = null,
    val triggerLabel: String? = null,
    val identifier: String? = null,
    val badgeAppearance: RaftBadgeAppearance = RaftBadgeAppearance.Solid,
    val badgeVariant: RaftBadgeVariant = RaftBadgeVariant.Success,
    val badgeInTrigger: Boolean = true,
    val testTag: String? = null,
    val wrapLabel: Boolean = false,
)

/**
 * The options a combobox lists for [query]: every option when the query is blank, else
 * those where each word of the query (split on white space) is found, ignoring case, in
 * the label, the identifier or one of the keywords. Order is kept, so groups stay together.
 */
fun <T> raftComboboxFilter(options: List<RaftComboboxOption<T>>, query: String): List<RaftComboboxOption<T>> {
    val terms = query.trim().split(RaftComboboxWhitespace).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return options
    return options.filter { option ->
        terms.all { term ->
            option.label.contains(term, ignoreCase = true) ||
                option.identifier?.contains(term, ignoreCase = true) == true ||
                option.keywords.any { it.contains(term, ignoreCase = true) }
        }
    }
}

private val RaftComboboxWhitespace = Regex("\\s+")

/**
 * The value a `create` combobox offers to use for [query] (ComboboxSelect `create`): the
 * trimmed text, unless it is blank or is exactly (ignoring case and surrounding space) the
 * label of one of [options] or one of the [taken] labels (the values already chosen, which
 * may not be options).
 */
internal fun raftComboboxCreateQuery(options: List<RaftComboboxOption<*>>, query: String, taken: List<String> = emptyList()): String? {
    val typed = query.trim()
    if (typed.isEmpty()) return null
    val exists = options.any { it.label.trim().equals(typed, ignoreCase = true) } || taken.any { it.trim().equals(typed, ignoreCase = true) }
    return if (exists) null else typed
}

/** The "Use “text”" row of a `create` combobox (raft-ui's `renderCreateLabel`). */
val RaftComboboxDefaultCreateLabel: (String) -> String = { "Use “$it”" }

/** One row of a combobox list: a group label, an unlabelled group separator, or the option at [Option.index] of the filtered list. */
internal sealed interface RaftComboboxRow {
    data class Group(val label: String) : RaftComboboxRow

    data object Separator : RaftComboboxRow

    data class Option(val index: Int) : RaftComboboxRow
}

/**
 * The rows that list [options] (already filtered): a [RaftComboboxRow.Group] label before
 * each run of options of one named group, or a [RaftComboboxRow.Separator] when entering an
 * empty-string (`""`) unlabelled group after earlier options, so a group whose options all
 * failed to match loses its label or separator too. Options without a group (`null`) get no label.
 */
internal fun raftComboboxRows(options: List<RaftComboboxOption<*>>): List<RaftComboboxRow> {
    val rows = ArrayList<RaftComboboxRow>(options.size)
    var current: String? = null
    options.forEachIndexed { index, option ->
        val group = option.group
        if (group != null && group != current) {
            if (group.isNotEmpty()) {
                rows += RaftComboboxRow.Group(group)
            } else if (index > 0) {
                rows += RaftComboboxRow.Separator
            }
        }
        current = group
        rows += RaftComboboxRow.Option(index)
    }
    return rows
}

/**
 * Stable lazy-list keys, one per [ids] entry, in order: each id as it is, and a repeat (two
 * options with the same value, two groups with one label) gets its position after it, since a
 * lazy list's keys must be unique. Strings, so Android can save them.
 */
internal fun raftComboboxUniqueKeys(ids: List<String>): List<String> {
    val seen = HashSet<String>(ids.size)
    return ids.mapIndexed { index, id -> if (seen.add(id)) id else "$id#$index" }
}

/** [raftComboboxRows]'s lazy-list keys: an option by its value, so a row keeps its state while a search filters the list. */
internal fun raftComboboxRowKeys(rows: List<RaftComboboxRow>, options: List<RaftComboboxOption<*>>): List<String> =
    raftComboboxUniqueKeys(
        rows.map { row ->
            when (row) {
                is RaftComboboxRow.Group -> "g:${row.label}"
                RaftComboboxRow.Separator -> "s"
                is RaftComboboxRow.Option -> "o:${options[row.index].value}"
            }
        },
    )

/** The trigger's text for [value]: its option's label, or the value itself while its option hasn't loaded (or was typed). */
internal fun <T> raftComboboxLabelOf(options: List<RaftComboboxOption<T>>, value: T): String =
    options.firstOrNull { it.value == value }?.let { it.triggerLabel ?: it.label } ?: value.toString()

/** The [RaftComboboxOption.badge] of [value]'s option, for the trigger (none when it is the list's only). */
internal fun <T> raftComboboxBadgeOf(options: List<RaftComboboxOption<T>>, value: T): String? =
    options.firstOrNull { it.value == value }?.takeIf { it.badgeInTrigger }?.badge

/**
 * A row at the end of a picker's list that changes what the list shows (raft-ui
 * `SelectActionItem`: Show All Supported / Show Installed Only). It is not a value: pressing it
 * runs [onClick] and leaves the list open.
 */
@Immutable
data class RaftComboboxListAction(val label: String, val onClick: () -> Unit)

/**
 * raft-ui ComboboxSelect, one value. The trigger is the field Select's
 * ([RaftSelectTrigger]: 44dp minimum, control radius, 1dp `line-field` frame on
 * `layer-card`, the value or the [placeholder] in `foreground-hint`, a chevron; [invalid]
 * turns the frame `danger-strong`; disabled greys it). Inside a [RaftField] it takes the
 * field's label, error and type, as a Select does.
 *
 * Where a tap opens the [options] ([raftComboboxPresentation]):
 * - at most [RaftComboboxSheetThreshold] and no [create]: the Select's list under the
 *   trigger, exactly as wide as it (no search, no keyboard); keyboard navigation and focus
 *   return as in [RaftSelect];
 * - more, or [create], on a phone: a bottom sheet titled [title] (default: the field's label,
 *   else the placeholder) with a search row at its top ([searchPlaceholder]) and the list
 *   filling the sheet, filtered as people type ([raftComboboxFilter]);
 * - more, or [create], on a wide window ([RaftScale.Wide], [raftComboboxSearchPresentation]):
 *   in place, raft-ui's Combobox popup under the trigger, as wide as it (at least
 *   [RaftComboboxPopoverWidth]): the search row at its top and the filtered list under it,
 *   scrolling past 256dp. It has no title (the field's label is right above it, web
 *   RuntimeChoiceCombobox) unless [onClear] puts [title] and the clear in its header.
 *
 * Without [create] the search row waits for a tap (no keyboard on open); with it the search
 * row is focused on open.
 *
 * Options are grouped by [RaftComboboxOption.group]; the current value is bold with a
 * check. Picking one calls [onValueChange] and closes the list; so do Back and a tap
 * outside, without a change. When nothing matches, the search says [emptyText] of the typed
 * text, as what found nothing ("No models match \"zz\""). With [onClear], a [clearLabel]
 * text button at the end of the sheet's (or popup's) title clears the value.
 *
 * [create]: people may type a value that is not an option (a custom model id). Unless the
 * text is exactly an option's label (or the current value's), the first row offers it as
 * [createLabel] of the text ("Use “my-model”", with a + glyph), wrapping in full so a long
 * typed value can be read before picking; picking that row calls [create] with the trimmed
 * text and closes the sheet or the popup.
 *
 * [optionLeading] draws an icon (16dp, `foreground-muted` as the content colour) or an
 * avatar before an option's label.
 *
 * Screen readers hear the trigger as a drop-down list named by the label with its value
 * (or the placeholder) and whether it is expanded; each option is one focus stop, read as
 * selectable with its selected state, then its description.
 */
@Composable
fun <T> RaftCombobox(
    value: T?,
    options: List<RaftComboboxOption<T>>,
    onValueChange: (T) -> Unit,
    emptyText: (query: String) -> String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    title: String? = null,
    searchPlaceholder: String = "Search",
    onClear: (() -> Unit)? = null,
    clearLabel: String = "Clear",
    create: ((String) -> Unit)? = null,
    createLabel: (String) -> String = RaftComboboxDefaultCreateLabel,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    label: String? = LocalRaftFieldState.current.label,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
    /** A last row that acts on the list instead of picking (e.g. "Show all supported"). */
    listAction: RaftComboboxListAction? = null,
) {
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var triggerWidth by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val trigger = remember { FocusRequester() }
    val inField = LocalRaftFieldState.current.inField
    val shown = value?.let { raftComboboxLabelOf(options, it) }
    val presentation = raftComboboxPresentation(options.size, creates = create != null, multiple = false, scale = RaftTheme.scale)
    Box(modifier) {
        RaftSelectTrigger(
            value = shown,
            onClick = {
                query = ""
                open = true
            },
            modifier = Modifier.focusRequester(trigger).onSizeChanged { triggerWidth = it.width },
            badge = value?.let { raftComboboxBadgeOf(options, it) },
            placeholder = placeholder,
            enabled = enabled,
            invalid = invalid,
            label = label,
            expanded = open,
            onCollapse = { open = false },
        )
        if (presentation == RaftComboboxPresentation.AnchoredList) {
            RaftDropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                width = maxOf(220.dp, with(density) { triggerWidth.toDp() }),
                offset = 4.dp,
                returnFocusTo = trigger,
            ) {
                CompositionLocalProvider(LocalRaftMenuFieldType provides inField) {
                    RaftComboboxMenuRows(
                        options = options,
                        isSelected = { it == value },
                        onPick = { option ->
                            open = false
                            if (option.value != value) onValueChange(option.value)
                        },
                        emptyText = emptyText,
                        optionLeading = optionLeading,
                    )
                    if (listAction != null) {
                        if (options.isNotEmpty()) RaftMenuSeparator()
                        RaftComboboxActionRow(listAction)
                    }
                }
            }
        } else if (presentation == RaftComboboxPresentation.Popover) {
            // A wide window: the search in place, under the field and as wide as it.
            RaftComboboxPopoverFrame(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier,
                // No title: the field's label is right above (web RuntimeChoiceCombobox); a clear brings one.
                title = if (onClear != null) title ?: label ?: placeholder else null,
                query = query,
                onQueryChange = { query = it },
                searchPlaceholder = searchPlaceholder,
                onClear =
                    if (onClear != null && value != null) {
                        {
                            open = false
                            onClear()
                        }
                    } else {
                        null
                    },
                clearLabel = clearLabel,
                width = maxOf(RaftComboboxPopoverWidth, with(density) { triggerWidth.toDp() }),
                returnFocusTo = trigger,
                focusSearch = raftComboboxFocusesSearch(creates = create != null),
                options = remember(options, query) { raftComboboxFilter(options, query) },
                isSelected = { it == value },
                onPick = { option ->
                    open = false
                    if (option.value != value) onValueChange(option.value)
                },
                emptyText = emptyText,
                createQuery = if (create != null) raftComboboxCreateQuery(options, query, listOfNotNull(shown)) else null,
                onCreate =
                    if (create != null) {
                        { text ->
                            open = false
                            create(text)
                        }
                    } else {
                        null
                    },
                createLabel = createLabel,
                optionLeading = optionLeading,
                listAction = listAction,
            )
        } else if (open) {
            RaftSheetWindow(onDismissRequest = { open = false }) { surfaceModifier ->
                RaftComboboxSheetSurface(
                    title = title ?: label ?: placeholder,
                    query = query,
                    onQueryChange = { query = it },
                    options = options,
                    isSelected = { it == value },
                    onPick = { option ->
                        open = false
                        if (option.value != value) onValueChange(option.value)
                    },
                    emptyText = emptyText,
                    modifier = surfaceModifier,
                    searchPlaceholder = searchPlaceholder,
                    onClear =
                        if (onClear != null && value != null) {
                            {
                                open = false
                                onClear()
                            }
                        } else {
                            null
                        },
                    clearLabel = clearLabel,
                    onCreate =
                        if (create != null) {
                            { text ->
                                open = false
                                create(text)
                            }
                        } else {
                            null
                        },
                    createLabel = createLabel,
                    takenLabels = listOfNotNull(shown),
                    optionLeading = optionLeading,
                    inWindow = true,
                    listAction = listAction,
                )
            }
        }
    }
}

/**
 * raft-ui ComboboxSelect `multiple`: a few of many values (people, agents, labels) as
 * chips in the field ([RaftComboboxChipsTrigger]). Always opens [RaftCombobox]'s search,
 * whatever the number of options: on a phone its bottom sheet, on a wide window
 * ([raftComboboxSearchPresentation]) the Combobox popup under the field, as wide as it.
 * Picking a row adds or removes its value ([onValuesChange]) and keeps the list open; every
 * chosen row is bold with a check. On a phone [doneLabel] (a full-width primary button at
 * the bottom) closes the sheet, as do Back and a tap on the scrim; the popup has no Done
 * (Back and a tap outside close it). With values chosen, [clearLabel] (null: none) at the
 * end of the title clears them all. Each chip has a remove button named by [removeLabel]
 * ("Remove Bugen").
 *
 * The search row is not focused on open unless [create] is set. With [create], typed text
 * that is not an option is offered as the first row ([createLabel], wrapping in full so a long
 * typed value can be read before picking); picking it calls [create] with the trimmed text
 * (add it to the values and, usually, the options), clears the search and keeps the list open.
 */
@Composable
fun <T> RaftMultiCombobox(
    values: List<T>,
    options: List<RaftComboboxOption<T>>,
    onValuesChange: (List<T>) -> Unit,
    emptyText: (query: String) -> String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    title: String? = null,
    searchPlaceholder: String = "Search",
    doneLabel: String = "Done",
    clearLabel: String? = "Clear",
    removeLabel: (String) -> String = { "Remove $it" },
    create: ((String) -> Unit)? = null,
    createLabel: (String) -> String = RaftComboboxDefaultCreateLabel,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    label: String? = LocalRaftFieldState.current.label,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var triggerWidth by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val trigger = remember { FocusRequester() }
    val chips = values.map { raftComboboxLabelOf(options, it) }
    val presentation = raftComboboxPresentation(options.size, creates = create != null, multiple = true, scale = RaftTheme.scale)
    Box(modifier) {
        RaftComboboxChipsTrigger(
            chips = chips,
            onClick = {
                query = ""
                open = true
            },
            modifier = Modifier.focusRequester(trigger).onSizeChanged { triggerWidth = it.width },
            onRemove = { index -> onValuesChange(values.filterIndexed { i, _ -> i != index }) },
            placeholder = placeholder,
            enabled = enabled,
            invalid = invalid,
            label = label,
            expanded = open,
            onCollapse = { open = false },
            removeLabel = removeLabel,
        )
        if (presentation == RaftComboboxPresentation.Popover) {
            // A wide window: the search in place, under the field and as wide as it; no Done.
            RaftComboboxPopoverFrame(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier,
                // The header holds the clear: titled while the field offers one.
                title = if (clearLabel != null) title ?: label ?: placeholder else null,
                query = query,
                onQueryChange = { query = it },
                searchPlaceholder = searchPlaceholder,
                onClear = if (clearLabel != null && values.isNotEmpty()) { { onValuesChange(emptyList()) } } else null,
                clearLabel = clearLabel ?: "",
                width = maxOf(RaftComboboxPopoverWidth, with(density) { triggerWidth.toDp() }),
                returnFocusTo = trigger,
                focusSearch = raftComboboxFocusesSearch(creates = create != null),
                options = remember(options, query) { raftComboboxFilter(options, query) },
                isSelected = { it in values },
                onPick = { option -> onValuesChange(raftComboboxToggled(values, option.value)) },
                emptyText = emptyText,
                createQuery = if (create != null) raftComboboxCreateQuery(options, query, chips) else null,
                onCreate =
                    if (create != null) {
                        { text ->
                            query = ""
                            create(text)
                        }
                    } else {
                        null
                    },
                createLabel = createLabel,
                optionLeading = optionLeading,
            )
        } else if (open) {
            RaftSheetWindow(onDismissRequest = { open = false }) { surfaceModifier ->
                RaftComboboxSheetSurface(
                    title = title ?: label ?: placeholder,
                    query = query,
                    onQueryChange = { query = it },
                    options = options,
                    isSelected = { it in values },
                    onPick = { option ->
                        onValuesChange(raftComboboxToggled(values, option.value))
                    },
                    emptyText = emptyText,
                    modifier = surfaceModifier,
                    searchPlaceholder = searchPlaceholder,
                    onClear = if (clearLabel != null && values.isNotEmpty()) { { onValuesChange(emptyList()) } } else null,
                    clearLabel = clearLabel ?: "",
                    onDone = { open = false },
                    doneLabel = doneLabel,
                    onCreate =
                        if (create != null) {
                            { text ->
                                query = ""
                                create(text)
                            }
                        } else {
                            null
                        },
                    createLabel = createLabel,
                    takenLabels = chips,
                    optionLeading = optionLeading,
                    inWindow = true,
                )
            }
        }
    }
}

/**
 * [RaftCombobox]'s bottom sheet for a trigger of the caller's own (a filter chip, a toolbar
 * button) rather than the select field: shown while composed, closed by [onDismissRequest]
 * (Back, a tap on the scrim). Titled [title], with the search row at the top ([query] is
 * the caller's, so it can survive the sheet; options are filtered by it here) and the list
 * filling the sheet; the search row waits for a tap. Picking a row calls [onValueChange]
 * and then [onDismissRequest]. With [onClear], [clearLabel] at the end of the title clears
 * the value and closes the sheet.
 */
@Composable
fun <T> RaftComboboxSheet(
    value: T?,
    options: List<RaftComboboxOption<T>>,
    onValueChange: (T) -> Unit,
    onDismissRequest: () -> Unit,
    title: String,
    emptyText: (query: String) -> String,
    query: String,
    onQueryChange: (String) -> Unit,
    searchPlaceholder: String = "Search",
    onClear: (() -> Unit)? = null,
    clearLabel: String = "Clear",
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
) {
    RaftSheetWindow(onDismissRequest = onDismissRequest) { surfaceModifier ->
        RaftComboboxSheetSurface(
            title = title,
            query = query,
            onQueryChange = onQueryChange,
            options = options,
            isSelected = { it == value },
            onPick = { option ->
                if (option.value != value) onValueChange(option.value)
                onDismissRequest()
            },
            emptyText = emptyText,
            modifier = surfaceModifier,
            searchPlaceholder = searchPlaceholder,
            onClear =
                if (onClear != null && value != null) {
                    {
                        onClear()
                        onDismissRequest()
                    }
                } else {
                    null
                },
            clearLabel = clearLabel,
            optionLeading = optionLeading,
            inWindow = true,
        )
    }
}

/**
 * [RaftMultiCombobox]'s bottom sheet for a trigger of the caller's own (a filter chip):
 * shown while composed. Picking a row adds or removes its value ([onValuesChange]) and
 * keeps the sheet open; [doneLabel], Back and a tap on the scrim call [onDismissRequest].
 * With values chosen, [clearLabel] (null: none) clears them all. [query] as in
 * [RaftComboboxSheet].
 */
@Composable
fun <T> RaftMultiComboboxSheet(
    values: List<T>,
    options: List<RaftComboboxOption<T>>,
    onValuesChange: (List<T>) -> Unit,
    onDismissRequest: () -> Unit,
    title: String,
    emptyText: (query: String) -> String,
    query: String,
    onQueryChange: (String) -> Unit,
    searchPlaceholder: String = "Search",
    doneLabel: String = "Done",
    clearLabel: String? = "Clear",
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
    searchable: Boolean = true,
) {
    RaftSheetWindow(onDismissRequest = onDismissRequest) { surfaceModifier ->
        RaftComboboxSheetSurface(
            title = title,
            query = if (searchable) query else "",
            onQueryChange = onQueryChange,
            options = options,
            isSelected = { it in values },
            onPick = { option ->
                onValuesChange(raftComboboxToggled(values, option.value))
            },
            emptyText = emptyText,
            modifier = surfaceModifier,
            searchPlaceholder = searchPlaceholder,
            onClear = if (clearLabel != null && values.isNotEmpty()) { { onValuesChange(emptyList()) } } else null,
            clearLabel = clearLabel ?: "",
            onDone = onDismissRequest,
            doneLabel = doneLabel,
            optionLeading = optionLeading,
            inWindow = true,
            searchable = searchable,
        )
    }
}

/** [values] with [value] removed when it is there, else added at the end (a multiple pick's tap on a row). */
internal fun <T> raftComboboxToggled(values: List<T>, value: T): List<T> =
    if (value in values) values.filter { it != value } else values + value

/** raft-ui ComboboxContent `min-w-[220px]`: the default width of a [RaftComboboxPopover]. */
val RaftComboboxPopoverWidth = 220.dp

/** raft-ui ComboboxList `max-h-64`: the list of a [RaftComboboxPopover] scrolls past 256dp. */
internal val RaftComboboxPopoverListMaxHeight = 256.dp

/**
 * raft-ui Combobox popup (ComboboxContent with ComboboxHeader, ComboboxInputGroup and
 * ComboboxList, as the web's search filters) for a trigger of the caller's own (a filter
 * chip): a small popup under the trigger at any number of options, never a sheet. Place it
 * next to the trigger, in the same `Box`, like a [RaftDropdownMenu] (start aligned, 4dp
 * below, flipped above when there is more room there, kept inside the safe area and clear
 * of the keyboard), shown while [expanded].
 *
 * [width] wide (default [RaftComboboxPopoverWidth]); a header with [title] (`text-caption`
 * bold `foreground-hint`, 16dp in) and, with [onClear] while there is a value, the
 * [clearLabel] text button at its end; a `line-hairline`; the search row
 * ([RaftMenuSearchField], [searchPlaceholder]), which is never focused on open, so the
 * keyboard comes up only when it is tapped; then [options] filtered by [query]
 * ([raftComboboxFilter]), scrolling past 256dp, or [emptyText] of the trimmed query.
 *
 * Picking a row calls [onValueChange] (only when it changes the value) and then
 * [onDismissRequest]; so does Clear, after [onClear]. Back and a tap outside call
 * [onDismissRequest]. [query] is the caller's, so it can survive the popup.
 */
@Composable
fun <T> RaftComboboxPopover(
    expanded: Boolean,
    value: T?,
    options: List<RaftComboboxOption<T>>,
    onValueChange: (T) -> Unit,
    onDismissRequest: () -> Unit,
    title: String,
    emptyText: (query: String) -> String,
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    searchPlaceholder: String = "Search",
    onClear: (() -> Unit)? = null,
    clearLabel: String = "Clear",
    width: Dp = RaftComboboxPopoverWidth,
    returnFocusTo: FocusRequester? = null,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
) {
    RaftComboboxPopoverFrame(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        title = title,
        query = query,
        onQueryChange = onQueryChange,
        searchPlaceholder = searchPlaceholder,
        onClear =
            if (onClear != null && value != null) {
                {
                    onClear()
                    onDismissRequest()
                }
            } else {
                null
            },
        clearLabel = clearLabel,
        width = width,
        returnFocusTo = returnFocusTo,
        options = remember(options, query) { raftComboboxFilter(options, query) },
        isSelected = { it == value },
        onPick = { option ->
            if (option.value != value) onValueChange(option.value)
            onDismissRequest()
        },
        emptyText = emptyText,
        optionLeading = optionLeading,
    )
}

/**
 * [RaftComboboxPopover] for a few of many values (raft-ui Combobox `multiple`): picking a
 * row adds or removes its value ([onValuesChange]) and keeps the popup open; there is no
 * Done button (a tap outside or Back closes it). With values chosen, [clearLabel] (null:
 * none) clears them all and keeps it open.
 */
@Composable
fun <T> RaftMultiComboboxPopover(
    expanded: Boolean,
    values: List<T>,
    options: List<RaftComboboxOption<T>>,
    onValuesChange: (List<T>) -> Unit,
    onDismissRequest: () -> Unit,
    title: String,
    emptyText: (query: String) -> String,
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    searchPlaceholder: String = "Search",
    clearLabel: String? = "Clear",
    width: Dp = RaftComboboxPopoverWidth,
    returnFocusTo: FocusRequester? = null,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
    searchable: Boolean = true,
) {
    RaftComboboxPopoverFrame(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        title = title,
        query = if (searchable) query else "",
        onQueryChange = onQueryChange,
        searchPlaceholder = searchPlaceholder,
        onClear = if (clearLabel != null && values.isNotEmpty()) { { onValuesChange(emptyList()) } } else null,
        clearLabel = clearLabel ?: "",
        width = width,
        returnFocusTo = returnFocusTo,
        options = remember(options, query, searchable) { if (searchable) raftComboboxFilter(options, query) else options },
        isSelected = { it in values },
        onPick = { option -> onValuesChange(raftComboboxToggled(values, option.value)) },
        emptyText = emptyText,
        optionLeading = optionLeading,
        searchable = searchable,
    )
}

/**
 * A searchable pick of one value for a trigger of the caller's own (a filter chip, a picker
 * button), opened where [RaftCombobox] opens its search ([raftComboboxSearchPresentation]): on
 * a wide window in place, [RaftComboboxPopover] under the trigger ([width] wide), as the web's
 * Combobox popup; on a phone [RaftComboboxSheet]. Place it next to the trigger, in the same
 * `Box` (the popup anchors to it; the sheet is a window of its own), shown while [expanded].
 * The rest as those two: picking a row calls [onValueChange] (only when it changes the value)
 * and then [onDismissRequest]; [query] is the caller's.
 */
@Composable
fun <T> RaftComboboxPicker(
    expanded: Boolean,
    value: T?,
    options: List<RaftComboboxOption<T>>,
    onValueChange: (T) -> Unit,
    onDismissRequest: () -> Unit,
    title: String,
    emptyText: (query: String) -> String,
    query: String,
    onQueryChange: (String) -> Unit,
    searchPlaceholder: String = "Search",
    onClear: (() -> Unit)? = null,
    clearLabel: String = "Clear",
    width: Dp = RaftComboboxPopoverWidth,
    returnFocusTo: FocusRequester? = null,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
) {
    if (raftComboboxPickerInPlace()) {
        RaftComboboxPopover(
            expanded = expanded,
            value = value,
            options = options,
            onValueChange = onValueChange,
            onDismissRequest = onDismissRequest,
            title = title,
            emptyText = emptyText,
            query = query,
            onQueryChange = onQueryChange,
            searchPlaceholder = searchPlaceholder,
            onClear = onClear,
            clearLabel = clearLabel,
            width = width,
            returnFocusTo = returnFocusTo,
            optionLeading = optionLeading,
        )
    } else if (expanded) {
        RaftComboboxSheet(
            value = value,
            options = options,
            onValueChange = onValueChange,
            onDismissRequest = onDismissRequest,
            title = title,
            emptyText = emptyText,
            query = query,
            onQueryChange = onQueryChange,
            searchPlaceholder = searchPlaceholder,
            onClear = onClear,
            clearLabel = clearLabel,
            optionLeading = optionLeading,
        )
    }
}

/**
 * [RaftComboboxPicker] for a few of many values: on a wide window [RaftMultiComboboxPopover]
 * under the trigger (no Done: a tap outside or Back closes it), on a phone
 * [RaftMultiComboboxSheet] with [doneLabel]. Picking a row adds or removes its value
 * ([onValuesChange]) and keeps the list open; with values chosen, [clearLabel] (null: none)
 * clears them all. Placed and shown as [RaftComboboxPicker].
 */
@Composable
fun <T> RaftMultiComboboxPicker(
    expanded: Boolean,
    values: List<T>,
    options: List<RaftComboboxOption<T>>,
    onValuesChange: (List<T>) -> Unit,
    onDismissRequest: () -> Unit,
    title: String,
    emptyText: (query: String) -> String,
    query: String,
    onQueryChange: (String) -> Unit,
    searchPlaceholder: String = "Search",
    doneLabel: String = "Done",
    clearLabel: String? = "Clear",
    width: Dp = RaftComboboxPopoverWidth,
    returnFocusTo: FocusRequester? = null,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
    searchable: Boolean = true,
) {
    if (raftComboboxPickerInPlace()) {
        RaftMultiComboboxPopover(
            expanded = expanded,
            values = values,
            options = options,
            onValuesChange = onValuesChange,
            onDismissRequest = onDismissRequest,
            title = title,
            emptyText = emptyText,
            query = query,
            onQueryChange = onQueryChange,
            searchPlaceholder = searchPlaceholder,
            clearLabel = clearLabel,
            width = width,
            returnFocusTo = returnFocusTo,
            optionLeading = optionLeading,
            searchable = searchable,
        )
    } else if (expanded) {
        RaftMultiComboboxSheet(
            values = values,
            options = options,
            onValuesChange = onValuesChange,
            onDismissRequest = onDismissRequest,
            title = title,
            emptyText = emptyText,
            query = query,
            onQueryChange = onQueryChange,
            searchPlaceholder = searchPlaceholder,
            doneLabel = doneLabel,
            clearLabel = clearLabel,
            optionLeading = optionLeading,
            searchable = searchable,
        )
    }
}

/** One item of a combobox popup's lazy list ([raftComboboxPopoverItems]). */
internal sealed interface RaftComboboxPopoverItem {
    /** "Use “text”": the typed [text] offered as a new value. */
    data class Create(val text: String) : RaftComboboxPopoverItem

    /** A group label over the options that follow it. */
    data class Group(val label: String) : RaftComboboxPopoverItem

    /** The option at [index] of the filtered options. */
    data class Option(val index: Int) : RaftComboboxPopoverItem

    /** The rule between the options and the list action. */
    data object Separator : RaftComboboxPopoverItem

    /** The [RaftComboboxListAction] row. */
    data object Action : RaftComboboxPopoverItem

    /** Nothing to list: the empty line. */
    data object Empty : RaftComboboxPopoverItem
}

/**
 * The items of a combobox popup's list, top to bottom, as its sheet lists them: the
 * "Use “text”" row while [createQuery] (typed text that is no option) is offered, then
 * [options] (already filtered) under their group labels ([raftComboboxRows]), then, with
 * [hasAction], the list action, after a rule when options are above it. The empty line
 * (ComboboxEmpty) only when there is nothing else at all.
 */
internal fun raftComboboxPopoverItems(options: List<RaftComboboxOption<*>>, createQuery: String?, hasAction: Boolean): List<RaftComboboxPopoverItem> {
    val entries = ArrayList<RaftComboboxPopoverItem>(options.size + 4)
    if (createQuery != null) entries += RaftComboboxPopoverItem.Create(createQuery)
    raftComboboxRows(options).forEach { row ->
        entries +=
            when (row) {
                is RaftComboboxRow.Group -> RaftComboboxPopoverItem.Group(row.label)
                RaftComboboxRow.Separator -> RaftComboboxPopoverItem.Separator
                is RaftComboboxRow.Option -> RaftComboboxPopoverItem.Option(row.index)
            }
    }
    if (hasAction) {
        if (options.isNotEmpty()) entries += RaftComboboxPopoverItem.Separator
        entries += RaftComboboxPopoverItem.Action
    }
    if (entries.isEmpty()) entries += RaftComboboxPopoverItem.Empty
    return entries
}

/**
 * The items of a popup's list ([raftComboboxPopoverItems]) that take focus, with their labels
 * for type-ahead: the create row ([createLabel] of its text), every enabled option, the list
 * action ([actionLabel]). Group labels, the rule and the empty line take none.
 */
internal fun raftComboboxPopoverFocusRows(
    entries: List<RaftComboboxPopoverItem>,
    options: List<RaftComboboxOption<*>>,
    createLabel: (String) -> String,
    actionLabel: String?,
): List<RaftMenuLazyRow> =
    entries.mapIndexedNotNull { item, entry ->
        when (entry) {
            is RaftComboboxPopoverItem.Create -> RaftMenuLazyRow(item, createLabel(entry.text))
            is RaftComboboxPopoverItem.Option -> options[entry.index].takeIf { it.enabled }?.let { RaftMenuLazyRow(item, it.label) }
            RaftComboboxPopoverItem.Action -> actionLabel?.let { RaftMenuLazyRow(item, it) }
            is RaftComboboxPopoverItem.Group, RaftComboboxPopoverItem.Separator, RaftComboboxPopoverItem.Empty -> null
        }
    }

/** The lazy list's content type of an item: rows of one kind reuse each other's composition. */
/** [raftComboboxPopoverItems]' lazy-list keys: an option by its value, so a row keeps its state while a search filters the list. */
internal fun raftComboboxPopoverItemKeys(entries: List<RaftComboboxPopoverItem>, options: List<RaftComboboxOption<*>>): List<String> =
    raftComboboxUniqueKeys(
        entries.map { entry ->
            when (entry) {
                is RaftComboboxPopoverItem.Create -> "create"
                is RaftComboboxPopoverItem.Group -> "g:${entry.label}"
                is RaftComboboxPopoverItem.Option -> "o:${options[entry.index].value}"
                RaftComboboxPopoverItem.Separator -> "s"
                RaftComboboxPopoverItem.Action -> "action"
                RaftComboboxPopoverItem.Empty -> "empty"
            }
        },
    )

private fun raftComboboxPopoverItemType(entry: RaftComboboxPopoverItem): Int =
    when (entry) {
        is RaftComboboxPopoverItem.Create, is RaftComboboxPopoverItem.Option -> 0
        is RaftComboboxPopoverItem.Group -> 1
        RaftComboboxPopoverItem.Action -> 2
        RaftComboboxPopoverItem.Separator -> 3
        RaftComboboxPopoverItem.Empty -> 4
    }

/**
 * The popup of [RaftComboboxPopover] / [RaftMultiComboboxPopover], and of [RaftCombobox] /
 * [RaftMultiCombobox] on a wide window: a [RaftDropdownMenu] of a fixed [width] whose header
 * is ComboboxHeader (`py-1.5 pr-1.5 pl-4`: the [title], the optional clear) over a hairline
 * (no title: none), then the search row with its own hairline, focused on open only with
 * [focusSearch] (typing a new value is the point), then the rows ([RaftComboboxPopoverList]):
 * with [onCreate] the "Use “text”" row while [createQuery] is new, the [options] (already
 * filtered) under their group labels, [listAction] last, or [emptyText] of the trimmed [query].
 *
 * While its search row has focus, or the keyboard is up, people are typing in it: its trigger
 * clipped out of view (the keyboard shrinking a centred dialog under the field) does not close
 * it ([RaftDropdownMenu]'s `typing`); a tap outside, Back, Escape and a pick still do.
 */
@Composable
private fun <T> RaftComboboxPopoverFrame(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    title: String?,
    query: String,
    onQueryChange: (String) -> Unit,
    searchPlaceholder: String,
    onClear: (() -> Unit)?,
    clearLabel: String,
    width: Dp,
    returnFocusTo: FocusRequester?,
    options: List<RaftComboboxOption<T>>,
    isSelected: (T) -> Boolean,
    onPick: (RaftComboboxOption<T>) -> Unit,
    emptyText: (query: String) -> String,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)?,
    focusSearch: Boolean = false,
    createQuery: String? = null,
    onCreate: ((String) -> Unit)? = null,
    createLabel: (String) -> String = RaftComboboxDefaultCreateLabel,
    listAction: RaftComboboxListAction? = null,
    searchable: Boolean = true,
) {
    val colors = RaftTheme.colors
    val search = remember { FocusRequester() }
    val searchSource = remember { RaftDirectInteractionSource() }
    val searchFocused = raftObserveFocused(searchSource)
    // The keyboard as the trigger's window has it: while it is up, that window may be shrunk under it.
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val keyboardUp by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    // The popup is a window of its own: a field around the trigger doesn't reach in.
    CompositionLocalProvider(LocalRaftFieldState provides RaftFieldState(), LocalRaftMenuFieldType provides false) {
        RaftDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            width = width,
            offset = 4.dp,
            returnFocusTo = returnFocusTo,
            initialFocus = if (searchable && focusSearch) search else null,
            // Read only while open: a closed popup does not follow the keyboard of other fields.
            typing = expanded && searchable && (searchFocused || keyboardUp),
            header =
                if (title != null || searchable) {
                    {
                        Column(Modifier.fillMaxWidth()) {
                            if (title != null) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RaftText(
                                        title,
                                        Modifier.weight(1f).semantics { heading() },
                                        style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.Bold),
                                        color = colors.foregroundHint,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (onClear != null) RaftComboboxClear(clearLabel, onClear)
                                }
                                Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(colors.lineHairline))
                            }
                            if (searchable) {
                                // Not focused on open unless [focusSearch]: the keyboard comes up only on a tap.
                                RaftSearchRow(
                                    value = query,
                                    onValueChange = onQueryChange,
                                    placeholder = searchPlaceholder,
                                    interactionSource = searchSource,
                                    focusRequester = search,
                                )
                            }
                        }
                    }
                } else {
                    null
                },
        ) {
            RaftComboboxPopoverList(
                options = options,
                query = query,
                isSelected = isSelected,
                onPick = onPick,
                emptyText = emptyText,
                createQuery = createQuery,
                onCreate = onCreate,
                createLabel = createLabel,
                optionLeading = optionLeading,
                listAction = listAction,
            )
        }
    }
}

/**
 * A combobox popup's rows ([raftComboboxPopoverItems]) in a lazy list, as the phone's sheet
 * lists them: models and members can be hundreds, and only the rows in view compose. The popup
 * has a fixed width and the list at most [RaftComboboxPopoverListMaxHeight], so it is bounded
 * inside the menu's scrolling column. The rows keep the menu's keyboard navigation through
 * [RaftMenuLazyRows] (every row reachable, one out of view scrolled to), group labels are
 * headings, and the empty line is a polite live region. A new search shows its matches from the
 * top.
 */
@Composable
private fun <T> RaftComboboxPopoverList(
    options: List<RaftComboboxOption<T>>,
    query: String,
    isSelected: (T) -> Boolean,
    onPick: (RaftComboboxOption<T>) -> Unit,
    emptyText: (query: String) -> String,
    createQuery: String?,
    onCreate: ((String) -> Unit)?,
    createLabel: (String) -> String,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)?,
    listAction: RaftComboboxListAction?,
) {
    val offered = createQuery.takeIf { onCreate != null }
    val entries = remember(options, offered, listAction != null) { raftComboboxPopoverItems(options, offered, hasAction = listAction != null) }
    val itemKeys = remember(entries, options) { raftComboboxPopoverItemKeys(entries, options) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val keys = remember(listState, scope) { RaftMenuLazyRows(listState, scope) }
    keys.rows = raftComboboxPopoverFocusRows(entries, options, createLabel, listAction?.label)
    val nav = LocalRaftMenuNav.current
    if (nav != null) {
        DisposableEffect(nav, keys) {
            nav.lazy = keys
            onDispose { if (nav.lazy === keys) nav.lazy = null }
        }
    }
    LaunchedEffect(query) { listState.scrollToItem(0) }
    // Not the menu's composed entries: the rows take part in its navigation through [keys].
    CompositionLocalProvider(LocalRaftMenuNav provides null) {
        LazyColumn(
            Modifier
                .fillMaxWidth()
                .heightIn(max = RaftComboboxPopoverListMaxHeight)
                // raft-ui 0.60 ScrollArea: a popup list's overlay scrollbar.
                .raftScrollbar(listState),
            state = listState,
        ) {
            items(entries.size, key = { itemKeys[it] }, contentType = { raftComboboxPopoverItemType(entries[it]) }) { item ->
                when (val entry = entries[item]) {
                    is RaftComboboxPopoverItem.Create ->
                        RaftComboboxPopoverFocusRow(keys, item, enabled = true) { rowModifier, source ->
                            RaftComboboxOptionRow(
                                text = createLabel(entry.text),
                                selected = false,
                                onClick = { onCreate?.invoke(entry.text) },
                                modifier = rowModifier,
                                leading = { RaftGlyphIcon(RaftGlyph.Plus) },
                                interactionSource = source,
                                wrapLabel = true,
                            )
                        }
                    is RaftComboboxPopoverItem.Group -> RaftMenuLabel(entry.label, Modifier.semantics { heading() })
                    is RaftComboboxPopoverItem.Option -> {
                        val option = options[entry.index]
                        RaftComboboxPopoverFocusRow(keys, item, enabled = option.enabled) { rowModifier, source ->
                            RaftComboboxOptionRow(
                                text = option.label,
                                selected = isSelected(option.value),
                                onClick = { onPick(option) },
                                modifier = if (option.testTag != null) rowModifier.testTag(option.testTag) else rowModifier,
                                description = option.description,
                                enabled = option.enabled,
                                leading = if (optionLeading != null) { { optionLeading(option) } } else null,
                                badge = option.badge,
                                interactionSource = source,
                                identifier = option.identifier,
                                badgeAppearance = option.badgeAppearance,
                                badgeVariant = option.badgeVariant,
                                wrapLabel = option.wrapLabel,
                            )
                        }
                    }
                    RaftComboboxPopoverItem.Separator -> RaftMenuSeparator()
                    RaftComboboxPopoverItem.Action ->
                        listAction?.let { action ->
                            RaftComboboxPopoverFocusRow(keys, item, enabled = true) { rowModifier, source ->
                                RaftComboboxActionRow(action, modifier = rowModifier, interactionSource = source)
                            }
                        }
                    RaftComboboxPopoverItem.Empty ->
                        // ComboboxEmpty: never an empty popup; says what found nothing.
                        RaftText(
                            emptyText(query.trim()),
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            style = RaftTheme.typography.callout,
                            color = RaftTheme.colors.foregroundHint,
                        )
                }
            }
        }
    }
}

/**
 * A row of [RaftComboboxPopoverList] that takes focus: [row] drawn with the modifier and the
 * interaction source that tie it to the menu's keyboard navigation ([keys]): the focus
 * requester of [item] and its focus kept there, and a pointer over it while the keyboard has
 * another row of the list moving the focus here (one cursor for pointer and keys, as
 * [RaftMenuPointerCursor]). A disabled row takes no focus from the pointer.
 */
@Composable
private fun RaftComboboxPopoverFocusRow(
    keys: RaftMenuLazyRows,
    item: Int,
    enabled: Boolean,
    row: @Composable (modifier: Modifier, interactionSource: MutableInteractionSource) -> Unit,
) {
    val source = remember { RaftDirectInteractionSource() }
    val hovered = raftIsHovered(source)
    LaunchedEffect(keys, item, hovered) {
        if (enabled && hovered && keys.focusedItem >= 0 && keys.focusedItem != item) keys.focusItem(item)
    }
    row(
        Modifier
            .focusRequester(keys.requester(item))
            .onFocusChanged { state ->
                if (state.isFocused) {
                    keys.focusedItem = item
                } else if (keys.focusedItem == item) {
                    keys.focusedItem = -1
                }
            },
        source,
    )
}

/**
 * raft-ui ComboboxChips as a trigger: the field of a [RaftMultiCombobox]. The select
 * trigger's frame and states (44dp minimum, control radius, 1dp `line-field` on
 * `layer-card`, pressed, focus ring, [invalid] `danger-strong`, disabled `fill-muted`),
 * holding one chip per chosen value (32dp, chip radius, `fill-muted`, `text-footnote`
 * semibold, 6dp apart, wrapping onto more lines), 6dp inside the frame's outer edge, so one
 * line of chips keeps the field 44dp tall (raft-design Shape > Inside a frame), and the
 * chevron 12dp from its end. Each chip ends in a 28dp remove button (a 14dp × in
 * `foreground-hint`, sticker radius) that calls [onRemove] with its index and is named
 * [removeLabel] of the chip; without [onRemove], or disabled, chips have none. With no
 * chips it shows the [placeholder] like the select trigger.
 *
 * Screen readers hear a drop-down list named by the label with the chosen values (or the
 * placeholder) and, when [expanded] is given, whether it is expanded; each remove button
 * is a focus stop of its own.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RaftComboboxChipsTrigger(
    chips: List<String>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onRemove: ((Int) -> Unit)? = null,
    placeholder: String = "",
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    label: String? = LocalRaftFieldState.current.label,
    expanded: Boolean? = null,
    onCollapse: (() -> Unit)? = null,
    removeLabel: (String) -> String = { "Remove $it" },
    interactionSource: MutableInteractionSource? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val look = raftSelectTriggerLook(enabled, invalid, chips.isNotEmpty(), colors)
    val isPressed = raftIsPressed(source)
    val pressed = enabled && isPressed
    val isFocused = raftIsFocused(source)
    val focused = enabled && isFocused
    // `rounded-(--control-radius)`: 10, 8 under a fine pointer.
    val radius = RaftTheme.controls.controlRadius
    val shape = RoundedCornerShape(radius)
    val field = LocalRaftFieldState.current
    val name = raftFieldSpokenName(label, field.required)
    val shown = if (chips.isEmpty()) placeholder else chips.joinToString(", ")
    Row(
        modifier
            .fillMaxWidth()
            // A minimum (`min-h-control`: 44dp, 34dp on a desktop): more chips wrap onto more
            // lines and a large font scale grows it.
            .heightIn(min = RaftTheme.controls.height)
            .raftFocusRing(focused, radius, colors)
            .background(look.fill, shape)
            .raftPressOverlay(pressed, look.pressOverlay, radius)
            .border(RaftStroke.Field, look.border, shape)
            .clickable(source, indication = null, enabled = enabled, role = Role.DropdownList, onClick = onClick)
            .semantics {
                if (name != null) contentDescription = if (shown.isEmpty()) name else "$name, $shown"
                when (expanded) {
                    true -> collapse { onCollapse?.invoke(); onCollapse != null }
                    false -> expand { onClick(); true }
                    null -> {}
                }
                if (invalid && enabled) error(field.error ?: RaftInvalidValueMessage)
            }
            // Chips sit `--control-embedded-inset` inside the outer edge, on the frame side of
            // the 1.5dp border; the placeholder sits where the select trigger's text does.
            .padding(
                start = if (chips.isEmpty()) 14.dp + RaftStroke.Field else RaftTextFieldDefaults.EmbeddedInset,
                end = 12.dp + RaftStroke.Field,
                top = RaftTextFieldDefaults.EmbeddedInset,
                bottom = RaftTextFieldDefaults.EmbeddedInset,
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chips.isEmpty()) {
            RaftText(
                placeholder,
                Modifier.weight(1f),
                style = if (field.inField) typography.field else typography.subhead.copy(fontWeight = FontWeight.Medium),
                color = look.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(RaftTextFieldDefaults.EmbeddedInset),
                verticalArrangement = Arrangement.spacedBy(RaftTextFieldDefaults.EmbeddedInset),
            ) {
                chips.forEachIndexed { index, chip ->
                    RaftComboboxChip(
                        text = chip,
                        enabled = enabled,
                        onRemove = if (onRemove != null && enabled) { { onRemove(index) } } else null,
                        removeLabel = removeLabel(chip),
                    )
                }
            }
        }
        RaftGlyphIcon(RaftGlyph.ChevronDown, size = 16.dp, color = look.chevron)
    }
}

/** combobox.tsx `chip`: 32dp (`--control-embedded-size`, 20dp on a desktop), chip radius, `fill-muted`, footnote semibold, 8dp in, the remove button 2dp from the end. */
@Composable
private fun RaftComboboxChip(text: String, enabled: Boolean, onRemove: (() -> Unit)?, removeLabel: String) {
    val colors = RaftTheme.colors
    Row(
        Modifier
            .heightIn(min = RaftTheme.controls.embeddedSize)
            .background(colors.fillMuted, RoundedCornerShape(RaftRadius.Chip))
            .padding(start = 8.dp, end = if (onRemove != null) 2.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            text,
            Modifier.weight(1f, fill = false),
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = if (enabled) colors.foreground else colors.foregroundDisabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onRemove != null) RaftComboboxChipRemove(removeLabel, onRemove)
    }
}

/**
 * combobox.tsx `chipRemove`: 28dp (4dp under the chip; [size]), sticker radius, a 14dp × in
 * `foreground-hint`; pressed `fill-pressed`. Its keyboard focus ring is a 2dp `foreground`
 * ring drawn inside it, which the chip would clip outside. With [touchReach] it takes
 * touches that far past its box (a standalone chip on a phone, [RaftFilterChip]); the
 * combobox's chips keep their box (see the README). [glyphSize] is the ×'s (12dp in a filter's
 * 24dp tag); [focusable] false keeps it out of the keyboard's Tab order (a filter tag's ×,
 * raft-ui `tabIndex=-1`) while a screen reader still reaches and names it.
 */
@Composable
internal fun RaftComboboxChipRemove(
    label: String,
    onClick: () -> Unit,
    // `calc(var(--control-embedded-size) - 4px)`: 28dp, 16dp on a desktop.
    size: Dp = RaftTheme.controls.embeddedSize - 4.dp,
    touchReach: RaftTouchReach? = null,
    glyphSize: Dp = 14.dp,
    focusable: Boolean = true,
    modifier: Modifier = Modifier,
    /** The ×'s ink: `foreground-hint`, or the tag's own (a removable tag's `foreground`). */
    ink: Color? = null,
) {
    val colors = RaftTheme.colors
    val source = remember { RaftDirectInteractionSource() }
    val isPressed = raftIsPressed(source)
    val isHovered = raftIsHovered(source)
    val pressed = isPressed || isHovered
    val focused = raftIsFocused(source)
    // Exact only where it reaches by [touchReach]: the combobox's chips keep Compose's default.
    val content: @Composable () -> Unit = {
        Box(
            modifier
                .size(size)
                .then(if (touchReach != null) Modifier.raftTouchReachArea(touchReach, true, source, onClick) else Modifier)
                .then(if (focusable) Modifier else Modifier.focusProperties { canFocus = false })
                .raftPressOverlay(pressed, colors.fillMedium, RaftRadius.Sticker)
                .raftInsetFocusOutline(focused, colors.foreground, RaftRadius.Sticker)
                .raftPointerHover(source)
                .clickable(source, indication = null, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            RaftGlyphIcon(RaftGlyph.X, size = glyphSize, color = ink ?: colors.foregroundHint)
        }
    }
    if (touchReach != null) RaftExactTouchBounds(content = content) else content()
}

/**
 * combobox.tsx `clear` in the sheet's title row: a 28dp text button, control radius, 8dp
 * padding, `text-footnote` (`text-control` on a phone) semibold `foreground-muted`;
 * pressed lays `fill-pressed` over it and turns it `foreground`. Takes touches 44dp tall.
 */
@Composable
private fun RaftComboboxClear(text: String, onClick: () -> Unit) {
    val colors = RaftTheme.colors
    val source = remember { RaftDirectInteractionSource() }
    val isPressed = raftIsPressed(source)
    val isHovered = raftIsHovered(source)
    val pressed = isPressed || isHovered
    val focused = raftIsFocused(source)
    Box(
        Modifier
            .heightIn(min = 28.dp)
            .raftTouchTarget(true, source, onClick)
            .raftFocusRing(focused, RaftRadius.Control, colors)
            .raftPressOverlay(pressed, colors.fillMedium, RaftRadius.Control)
            .raftPointerHover(source)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        RaftText(
            text,
            // combobox.tsx `text-control`: footnote's 13/18 on a phone, 14/22 on a desktop.
            style = RaftTheme.typography.control.copy(fontWeight = FontWeight.SemiBold),
            color = if (pressed) colors.foreground else colors.foregroundMuted,
            maxLines = 1,
        )
    }
}

/**
 * One option of a combobox list: the menu row's metrics (36dp minimum, control radius,
 * 10dp padding and gap, `text-callout` medium `foreground`, or the field type in a field
 * Select's anchored list), bold with a 16dp check when [selected], `brand-soft` while
 * pressed or focused, `foreground-disabled` when not [enabled]. [leading] (an icon or an
 * avatar) goes before the label in `foreground-muted`; [description] is a second line
 * under the label (`text-caption` regular `foreground-hint`, 2dp under it), with the
 * leading slot and the check on the label's line. Without a description, [identifier] is that
 * line instead: `text-mono-meta` regular `foreground-hint`, one line, truncated, hidden from
 * accessibility (web `aria-hidden`: the label names the option). When [wrapLabel] is true,
 * the label wraps in full (`maxLines = Int.MAX_VALUE`) rather than clamping to two lines with
 * an ellipsis, and the leading slot, optional [badge], and check align with the first line. One
 * focus stop, selectable, with its selected state; in a [RaftDropdownMenu] it takes part in the
 * menu's keyboard navigation.
 */
@Composable
internal fun RaftComboboxOptionRow(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    badge: String? = null,
    interactionSource: MutableInteractionSource? = null,
    identifier: String? = null,
    badgeAppearance: RaftBadgeAppearance = RaftBadgeAppearance.Solid,
    badgeVariant: RaftBadgeVariant = RaftBadgeVariant.Success,
    wrapLabel: Boolean = false,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val isFocused = raftIsFocused(source)
    val isHovered = raftIsHovered(source)
    // `hover:bg-brand-soft data-highlighted:bg-brand-soft`: pointer, press and keyboard alike.
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Highlight, enabled = enabled, highlighted = isFocused)
    val ink = if (enabled) colors.foreground else colors.foregroundDisabled
    // A field Select's options share the field type (select.tsx `chrome: field`), the chosen one too.
    val labelStyle =
        if (LocalRaftMenuFieldType.current) {
            typography.field
        } else {
            typography.callout.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
        }
    // The leading slot and the check sit on the label's line.
    val lineModifier = Modifier.sizeIn(minWidth = 16.dp, minHeight = 20.dp)
    val nav = LocalRaftMenuNav.current
    val entry = remember(nav) { RaftMenuNav.Entry() }
    entry.text = text
    entry.enabled = enabled
    if (nav != null) {
        DisposableEffect(nav, entry) {
            nav.entries += entry
            onDispose { nav.entries -= entry }
        }
    }
    RaftMenuPointerCursor(nav, entry, enabled && isHovered)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = RaftOptionHeight)
            .then(
                if (nav != null) {
                    Modifier
                        .focusRequester(entry.requester)
                        .onFocusChanged { entry.focused = it.isFocused }
                        .onGloballyPositioned { entry.top = it.positionInRoot().y }
                } else {
                    Modifier
                },
            )
            .raftStateOverlay(overlay, RaftMenuMetrics.ItemRadius)
            .raftPointerHover(source)
            .selectable(selected = selected, interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = RaftMenuMetrics.ItemPaddingHorizontal, vertical = raftOptionInset(labelStyle)),
        horizontalArrangement = Arrangement.spacedBy(RaftMenuMetrics.ItemGap),
        verticalAlignment = if (description != null || identifier != null || wrapLabel) Alignment.Top else Alignment.CenterVertically,
    ) {
        if (leading != null) {
            CompositionLocalProvider(LocalRaftContentColor provides if (enabled) colors.foregroundMuted else colors.foregroundDisabled) {
                Box(lineModifier, contentAlignment = Alignment.Center) { leading() }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // raft-ui 0.13: a long option wraps to two lines, then clamps; saved/custom rows with
            // `wrapLabel = true` wrap in full so long model ids stay readable (slock #20433).
            val labelMaxLines = if (wrapLabel) Int.MAX_VALUE else 2
            val labelOverflow = if (wrapLabel) TextOverflow.Clip else TextOverflow.Ellipsis
            if (badge == null) {
                RaftText(text, style = labelStyle, color = ink, maxLines = labelMaxLines, overflow = labelOverflow)
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = if (wrapLabel) Alignment.Top else Alignment.CenterVertically,
                ) {
                    RaftText(text, Modifier.weight(1f, fill = false), style = labelStyle, color = ink, maxLines = labelMaxLines, overflow = labelOverflow)
                    RaftBadge(text = badge, appearance = badgeAppearance, variant = badgeVariant, enabled = enabled)
                }
            }
            if (description != null) {
                RaftText(
                    description,
                    style = typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = if (enabled) colors.foregroundHint else colors.foregroundDisabled,
                )
            } else if (identifier != null) {
                RaftText(
                    identifier,
                    Modifier.clearAndSetSemantics {},
                    style = typography.monoMeta.copy(fontWeight = FontWeight.Normal),
                    color = if (enabled) colors.foregroundHint else colors.foregroundDisabled,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Box(lineModifier, contentAlignment = Alignment.Center) { RaftGlyphIcon(RaftGlyph.Check, size = 16.dp, color = ink) }
        }
    }
}

/**
 * The rows of a combobox's anchored list (inside a [RaftDropdownMenu] or a
 * [RaftMenuSurface]): group labels and [RaftComboboxOptionRow]s, or [emptyText] of an
 * empty query (select.tsx `empty`: `text-callout` `foreground-hint`, 10 x 8dp) when there
 * are no options. Plain rows, no lazy list: the anchored list holds at most
 * [RaftComboboxSheetThreshold]; a searchable popup's rows, which can be hundreds, are a lazy
 * list ([RaftComboboxPopoverList]).
 */
@Composable
internal fun <T> RaftComboboxMenuRows(
    options: List<RaftComboboxOption<T>>,
    isSelected: (T) -> Boolean,
    onPick: (RaftComboboxOption<T>) -> Unit,
    emptyText: (query: String) -> String,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
) {
    if (options.isEmpty()) {
        RaftText(
            emptyText(""),
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            style = RaftTheme.typography.callout,
            color = RaftTheme.colors.foregroundHint,
        )
        return
    }
    raftComboboxRows(options).forEach { row ->
        when (row) {
            is RaftComboboxRow.Group -> RaftMenuLabel(row.label, Modifier.semantics { heading() })
            RaftComboboxRow.Separator -> RaftMenuSeparator()
            is RaftComboboxRow.Option -> {
                val option = options[row.index]
                RaftComboboxOptionRow(
                    text = option.label,
                    selected = isSelected(option.value),
                    onClick = { onPick(option) },
                    modifier = if (option.testTag != null) Modifier.testTag(option.testTag) else Modifier,
                    description = option.description,
                    enabled = option.enabled,
                    leading = if (optionLeading != null) { { optionLeading(option) } } else null,
                    badge = option.badge,
                    identifier = option.identifier,
                    badgeAppearance = option.badgeAppearance,
                    badgeVariant = option.badgeVariant,
                    wrapLabel = option.wrapLabel,
                )
            }
        }
    }
}

/**
 * The bottom sheet of a combobox without its window ([RaftSheetSurface]'s look), for
 * [RaftCombobox], [RaftMultiCombobox] and fixtures: [title] (and, with [onClear], the
 * [clearLabel] button at its end), the search row under it (16dp in, the field type, a
 * `line-hairline` under it; [searchPlaceholder] as its hint), then a lazy list filling the
 * rest of the sheet (6dp padding, so the labels sit on the 16dp margin): with [onCreate],
 * the "Use “text”" row ([createLabel], a + glyph) first while the typed text is not an
 * option ([raftComboboxCreateQuery], also checked against [takenLabels]); then the
 * [options] filtered by [query] with group labels; or [emptyText] of the query
 * (`text-callout` `foreground-hint`, 16 x 14dp, a polite live region) when there is
 * nothing to show. Then, with [onDone], the [doneLabel] button.
 *
 * [inWindow]: in a [RaftSheetWindow], so the content clears the home indicator and the
 * keyboard, and, when [raftComboboxFocusesSearch] (with [onCreate]), the search row takes
 * focus once it is laid out.
 *
 * [searchable] = false drops the search row: a Select's list in a sheet, for a phone's
 * picker of up to [RaftComboboxSheetThreshold] values ([RaftChoicePicker]).
 */
@Composable
internal fun <T> RaftComboboxSheetSurface(
    title: String,
    query: String,
    onQueryChange: (String) -> Unit,
    options: List<RaftComboboxOption<T>>,
    isSelected: (T) -> Boolean,
    onPick: (RaftComboboxOption<T>) -> Unit,
    emptyText: (query: String) -> String,
    modifier: Modifier = Modifier,
    searchPlaceholder: String = "Search",
    onClear: (() -> Unit)? = null,
    clearLabel: String = "Clear",
    onDone: (() -> Unit)? = null,
    doneLabel: String = "Done",
    onCreate: ((String) -> Unit)? = null,
    createLabel: (String) -> String = RaftComboboxDefaultCreateLabel,
    takenLabels: List<String> = emptyList(),
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
    inWindow: Boolean = false,
    searchable: Boolean = true,
    separateGroups: Boolean = false,
    listAction: RaftComboboxListAction? = null,
) {
    val search = remember { FocusRequester() }
    if (searchable && inWindow && raftComboboxFocusesSearch(creates = onCreate != null)) {
        LaunchedEffect(Unit) {
            // The input attaches its focus target in the first frame.
            withFrameNanos { }
            runCatching { search.requestFocus() }
        }
    }
    val shown = remember(options, query) { raftComboboxFilter(options, query) }
    val createQuery = if (onCreate != null) raftComboboxCreateQuery(options, query, takenLabels) else null
    // The sheet is a window of its own: the field around the trigger doesn't reach in.
    CompositionLocalProvider(LocalRaftFieldState provides RaftFieldState()) {
        RaftSheetSurfaceImpl(
            title = title,
            modifier = modifier,
            description = null,
            clearNavigationBar = inWindow,
            actions =
                if (onDone != null) {
                    {
                        RaftButton(
                            doneLabel,
                            onDone,
                            Modifier.fillMaxWidth(),
                            variant = RaftButtonVariant.Primary,
                            size = RaftButtonSize.Lg,
                        )
                    }
                } else {
                    null
                },
            content = {
                RaftComboboxList(
                    options = shown,
                    query = query,
                    isSelected = isSelected,
                    onPick = onPick,
                    emptyText = emptyText,
                    createQuery = createQuery,
                    onCreate = onCreate,
                    createLabel = createLabel,
                    optionLeading = optionLeading,
                    separateGroups = separateGroups,
                    listAction = listAction,
                )
            },
            headerAction = if (onClear != null) { { RaftComboboxClear(clearLabel, onClear) } } else null,
            pinned =
                if (searchable) {
                    {
                        RaftSearchRow(
                            value = query,
                            onValueChange = onQueryChange,
                            placeholder = searchPlaceholder,
                            inset = 16.dp,
                            focusRequester = search,
                        )
                    }
                } else {
                    null
                },
            fillContent = true,
        )
    }
}

@Composable
private fun <T> RaftComboboxList(
    options: List<RaftComboboxOption<T>>,
    query: String,
    isSelected: (T) -> Boolean,
    onPick: (RaftComboboxOption<T>) -> Unit,
    emptyText: (query: String) -> String,
    createQuery: String?,
    onCreate: ((String) -> Unit)?,
    createLabel: (String) -> String,
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)?,
    separateGroups: Boolean = false,
    listAction: RaftComboboxListAction? = null,
) {
    if (options.isEmpty() && (createQuery == null || onCreate == null) && listAction == null) {
        // ComboboxEmpty: never an empty list; says what found nothing.
        RaftText(
            emptyText(query.trim()),
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            style = RaftTheme.typography.callout,
            color = RaftTheme.colors.foregroundHint,
        )
        return
    }
    val rows = remember(options) { raftComboboxRows(options) }
    val rowKeys = remember(rows, options) { raftComboboxRowKeys(rows, options) }
    val listState = rememberLazyListState()
    LazyColumn(Modifier.fillMaxWidth().raftScrollbar(listState), state = listState, contentPadding = PaddingValues(6.dp)) {
        if (createQuery != null && onCreate != null) {
            item {
                RaftComboboxOptionRow(
                    text = createLabel(createQuery),
                    selected = false,
                    onClick = { onCreate(createQuery) },
                    leading = { RaftGlyphIcon(RaftGlyph.Plus) },
                    wrapLabel = true,
                )
            }
        }
        items(rows.size, key = { rowKeys[it] }) { i ->
            when (val row = rows[i]) {
                is RaftComboboxRow.Group -> {
                    // Raft DS Select: a separator between groups, never under a heading.
                    if (separateGroups && i > 0) RaftMenuSeparator()
                    RaftMenuLabel(row.label, Modifier.semantics { heading() })
                }
                RaftComboboxRow.Separator -> RaftMenuSeparator()
                is RaftComboboxRow.Option -> {
                    val option = options[row.index]
                    RaftComboboxOptionRow(
                        text = option.label,
                        selected = isSelected(option.value),
                        onClick = { onPick(option) },
                        modifier = if (option.testTag != null) Modifier.testTag(option.testTag) else Modifier,
                        description = option.description,
                        enabled = option.enabled,
                        leading = if (optionLeading != null) { { optionLeading(option) } } else null,
                        badge = option.badge,
                        identifier = option.identifier,
                        badgeAppearance = option.badgeAppearance,
                        badgeVariant = option.badgeVariant,
                        wrapLabel = option.wrapLabel,
                    )
                }
            }
        }
        if (listAction != null) {
            item {
                if (options.isNotEmpty()) RaftMenuSeparator()
                RaftComboboxActionRow(listAction)
            }
        }
    }
}

/**
 * [RaftComboboxListAction]'s row: an option row's metrics (36dp minimum, control radius, 10dp
 * padding), `text-callout` medium in `foreground-muted`, `brand-soft` while pressed; a button,
 * not a value, so it has no check and no selected state. Under inline radios it takes the radio
 * rows' metrics instead ([horizontalPadding] 0, [minHeight] 44dp), so its text starts where the
 * rows and their group headings start. [interactionSource]: the caller's, to follow its hover.
 */
@Composable
internal fun RaftComboboxActionRow(
    action: RaftComboboxListAction,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 10.dp,
    minHeight: Dp = 36.dp,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    val colors = RaftTheme.colors
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val isFocused = raftIsFocused(source)
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Highlight, enabled = enabled, highlighted = isFocused)
    val style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.Medium)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .raftStateOverlay(overlay, RaftRadius.Chip)
            .raftPointerHover(source)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = action.onClick)
            .padding(horizontal = horizontalPadding, vertical = raftOptionInset(style)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            action.label,
            style = style,
            color = if (enabled) colors.foregroundMuted else colors.foregroundDisabled,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** raft-ui `Badge.Experimental`: a solid `success` badge saying [text] (the app's word for it). */
@Composable
fun RaftExperimentalBadge(text: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    RaftBadge(text = text, modifier = modifier, variant = RaftBadgeVariant.Success, enabled = enabled)
}
