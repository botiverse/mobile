package build.raft.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The few words the components write themselves. The module has no string resources: these
 * are raft-ui's English defaults, and an app provides its translations once, round the
 * screens that host the components (with its own resources, e.g. `Res.string` in :shared):
 *
 * ```
 * CompositionLocalProvider(
 *     LocalRaftStrings provides RaftStrings(
 *         optional = stringResource(Res.string.common_optional_suffix),
 *         required = stringResource(Res.string.common_required),
 *         close = stringResource(Res.string.common_close),
 *         clear = stringResource(Res.string.common_clear),
 *         loading = stringResource(Res.string.common_loading),
 *         cancel = stringResource(Res.string.common_cancel),
 *     ),
 * ) { content() }
 * ```
 *
 * A parameter that takes one of them on a component (`closeLabel`, `loadingLabel`, ...)
 * defaults to it, so a call can still pass its own words.
 */
@Immutable
data class RaftStrings(
    /**
     * The marker after an optional field's label (raft-ui `LabelOptional`), drawn after a space,
     * or straight after the label when it opens with a full-width bracket, as （可选） does.
     */
    val optional: String = "(optional)",
    /**
     * Said after a required field's name to screen readers ("Name, Required"); nothing is drawn,
     * as required fields carry no visible mark ([build.raft.designsystem.components.RaftField] `required`).
     */
    val required: String = "Required",
    /** The dialog's and popover's × button (raft-ui `DialogClose` `aria-label`). */
    val close: String = "Close",
    /** A text field's clear action ([build.raft.designsystem.components.RaftTextFieldClearAction]). */
    val clear: String = "Clear",
    /** A busy button's and a spinner's name (raft-ui `loadingLabel`). */
    val loading: String = "Loading",
    /** The ghost Cancel of a dialog's footer ([build.raft.designsystem.components.RaftDialogSheet] centred). */
    val cancel: String = "Cancel",
    /** A banner's × ([build.raft.designsystem.components.RaftBanner] `onDismiss`, raft-ui `BannerClose`). */
    val dismiss: String = "Dismiss",
    /** The long-press copy's screen-reader action ([build.raft.designsystem.components.raftCopyable]). */
    val copy: String = "Copy",
    /** The ⋯ that holds the actions a side column has no room for ([build.raft.designsystem.components.RaftSideActionColumn]). */
    val moreActions: String = "More actions",
    /**
     * Names a tag's × in a filter of several values: "Remove %1$s", `%1$s` the value
     * ([build.raft.designsystem.components.RaftTagFilter], raft-ui TagFilter `removeLabel`).
     */
    val removeValue: String = "Remove %1\$s",
    /**
     * Names the × that clears a whole filter: "Clear %1$s", `%1$s` the filter's name
     * ([build.raft.designsystem.components.RaftTagFilter] `clearable`, raft-ui TagFilter `clearFilterLabel`).
     */
    val clearFilter: String = "Clear %1\$s",
    /**
     * A filter's name with the values it holds, its trigger's name and tooltip: "%1$s: %2$s",
     * the filter's name, then the values joined by [listPair] ("Assignee: Kirby, Tenny").
     */
    val filterValues: String = "%1\$s: %2\$s",
    /**
     * Joins two items of a list, folded from the start for more: "%1$s, %2$s" ("Kirby, Tenny,
     * Lagoon"); the ideographic comma "%1$s、%2$s" in Chinese and Japanese.
     */
    val listPair: String = "%1\$s, %2\$s",
    /**
     * The word in the separator above a phone dialog sheet's footer navigation row
     * ([build.raft.designsystem.components.RaftDialogSheet] `footerLink`, raft-ui `DialogSheetFooterLink`).
     */
    val dialogSheetOr: String = "or",
)

/**
 * [template] with each `%1$s`, `%2$s`, ... replaced by [args] in order (the positional form
 * of the app's string resources, which pass a [RaftStrings] template through unformatted).
 */
internal fun raftFormatString(template: String, vararg args: String): String {
    // One pass, so a value that itself holds `%2$s` stays as written.
    return RaftStringPlaceholder.replace(template) { match ->
        args.getOrNull(match.groupValues[1].toInt() - 1) ?: match.value
    }
}

private val RaftStringPlaceholder = Regex("%(\\d+)\\\$s")

/** [items] joined with [RaftStrings.listPair], from the start: "Kirby, Tenny, Lagoon". */
internal fun RaftStrings.joinList(items: List<String>): String =
    items.reduceOrNull { acc, item -> raftFormatString(listPair, acc, item) } ?: ""

/** The enclosing [RaftStrings]; English outside any provider (so outside [RaftTheme] too). */
val LocalRaftStrings = staticCompositionLocalOf { RaftStrings() }
