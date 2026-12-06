package build.raft.designsystem.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Velocity

/**
 * Typing is done: clears focus (forced, so no field keeps it) and hides the software keyboard.
 * What a Raft control does on the Search key, a chosen row, a drag of a list, and a tap on the
 * blank part of a dialog or sheet, on Android and iOS alike.
 */
@Composable
fun rememberRaftKeyboardDismiss(): () -> Unit {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return remember(focusManager, keyboard) {
        {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }
}

/**
 * The Search key of a search field whose results already follow the text: [onSearch] when the
 * caller gives one, otherwise the keyboard goes ([rememberRaftKeyboardDismiss]) so the results
 * under it can be seen.
 */
@Composable
internal fun rememberRaftSearchKeyboardActions(onSearch: (() -> Unit)?): KeyboardActions {
    val dismiss = rememberRaftKeyboardDismiss()
    val search by rememberUpdatedState(onSearch)
    return remember(dismiss) { KeyboardActions(onSearch = { search?.invoke() ?: dismiss() }) }
}

/** [rememberRaftSearchKeyboardActions] for a state-based `BasicTextField`. */
@Composable
internal fun rememberRaftSearchKeyboardActionHandler(onSearch: (() -> Unit)?): KeyboardActionHandler {
    val dismiss = rememberRaftKeyboardDismiss()
    val search by rememberUpdatedState(onSearch)
    return remember(dismiss) { KeyboardActionHandler { search?.invoke() ?: dismiss() } }
}

/**
 * Hides the keyboard once when people start dragging a list scrolled under this modifier (on the
 * scroll container before its scroll modifier, or on any parent of a lazy list), as iOS lists do
 * with `scrollDismissesKeyboard`. Only a finger or a wheel ([NestedScrollSource.UserInput]) counts,
 * never a fling or a programmatic scroll; the next drag after the fling may dismiss again.
 */
@Composable
internal fun Modifier.raftDismissKeyboardOnDrag(): Modifier {
    val dismiss = rememberRaftKeyboardDismiss()
    val connection = remember(dismiss) { RaftDismissKeyboardOnDragConnection(dismiss) }
    return nestedScroll(connection)
}

internal class RaftDismissKeyboardOnDragConnection(private val dismiss: () -> Unit) : NestedScrollConnection {
    private var dismissedThisDrag = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available != Offset.Zero && !dismissedThisDrag) {
            dismissedThisDrag = true
            dismiss()
        }
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        // A drag always ends in a fling (at zero velocity too): the next drag starts afresh.
        dismissedThisDrag = false
        return Velocity.Zero
    }
}

/**
 * The tap guard of a dialog's or sheet's card: a tap on the card goes no further (the scrim
 * behind it would close the window), and a tap on its blank part, one no child takes, ends
 * typing ([rememberRaftKeyboardDismiss]). Children that take the tap (buttons, rows, fields)
 * consume it first, so they keep it; a drag (scrolling, a sheet's drag to dismiss) is no tap.
 */
@Composable
internal fun Modifier.raftCardTapDismissesKeyboard(): Modifier {
    val dismiss by rememberUpdatedState(rememberRaftKeyboardDismiss())
    return pointerInput(Unit) { detectTapGestures { dismiss() } }
}
