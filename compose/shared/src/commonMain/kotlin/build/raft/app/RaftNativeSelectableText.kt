package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle

/**
 * Incident task #924: read-only text rendered by the PLATFORM text view so the system selection
 * menu owns copy/select and exposes platform actions (Android PROCESS_TEXT items such as
 * Translate; iOS Look Up / Translate / Share). Compose `SelectionContainer { Text }` only offers
 * the Compose toolbar and suppresses those, so it must not be used for the Select Text dialog.
 *
 * - Android: `AndroidView` of a `TextView` with `setTextIsSelectable(true)`; the [modifier]'s
 *   `testTag` is exposed as a resource id (`testTagsAsResourceId`) and the view also carries the
 *   native `R.id.thread_message_selection_text` id for UIAutomator.
 * - iOS: `UIKitView` of a non-editable, selectable `UITextView` (scrolling only with [scrollsItself]) sized to its
 *   intrinsic height for the offered width.
 *
 * Height wraps the text (safe inside a `LazyColumn` item); width fills the incoming constraints.
 * [selection], when given, reads what the reader has selected in the platform view at the moment
 * it is asked (the Select Text sheet's Copy and Quote).
 *
 * [scrollsItself] (the Select Text sheets, #proj-mobile:#731): the view is as tall as its text up
 * to the incoming max height, and a longer text scrolls inside the platform view itself (Android:
 * the TextView's own touch scroll, fling and scrollbar; iOS: `UITextView.isScrollEnabled`), so a
 * selection handle dragged to the view's edge autoscrolls the text the platform's own way. Put
 * it in a parent that does not scroll and bounds its height (a weighted `Column` child), never in
 * a `verticalScroll`: an outer scroll is what took the handle's edge drags and moved the page.
 */
@Composable
expect fun RaftNativeSelectableText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    selection: RaftNativeTextSelection? = null,
    scrollsItself: Boolean = false,
)

/**
 * The live selection of a [RaftNativeSelectableText]: the platform view registers its reader
 * while it is shown and pushes live updates into [selectedTextState] so footer buttons can
 * react immediately as the reader drags native selection handles. [selectedText] is "" when
 * nothing is selected or the view is gone.
 */
class RaftNativeTextSelection {
    internal var reader: (() -> String)? = null

    /** Observable current selection text, updated reactively by the platform text view. */
    var selectedTextState: String by mutableStateOf("")
        internal set

    internal fun updateSelectedText(text: String) {
        if (selectedTextState != text) {
            selectedTextState = text
        }
    }

    fun selectedText(): String = reader?.invoke() ?: selectedTextState
}

/** The [start, end) slice of [text] a platform selection covers, or "" for none / a caret. */
internal fun raftNativeSelectedSlice(text: CharSequence, start: Int, end: Int): String {
    val from = minOf(start, end).coerceIn(0, text.length)
    val to = maxOf(start, end).coerceIn(0, text.length)
    return if (to > from) text.subSequence(from, to).toString() else ""
}
