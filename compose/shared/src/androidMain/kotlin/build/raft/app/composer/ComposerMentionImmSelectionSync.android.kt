package build.raft.app

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange

@Composable
internal actual fun SyncComposerMentionImmSelection(
    focused: Boolean,
    textFieldState: TextFieldState,
    visualSelection: TextRange,
    appliedTransform: () -> ComposerAppliedTransformState?,
) {
    val view = LocalView.current
    val tracker = remember(textFieldState) { ComposerImmVisualSelectionSyncTracker() }
    val rawText = textFieldState.text.toString()
    val rawSelection = textFieldState.selection
    val rawComposition = textFieldState.composition
    SideEffect {
        val synced =
            tracker.resolveSyncSelection(
                focused = focused,
                rawText = rawText,
                rawSelection = rawSelection,
                rawComposition = rawComposition,
                visualSelection = visualSelection,
                appliedTransform = appliedTransform(),
            )
        if (synced != null) {
            val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (imm != null && imm.isActive(view)) {
                imm.updateSelection(view, synced.min, synced.max, -1, -1)
            }
        }
    }
}
