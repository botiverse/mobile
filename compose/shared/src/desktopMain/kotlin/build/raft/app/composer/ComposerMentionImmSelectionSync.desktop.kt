package build.raft.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextRange

@Composable
internal actual fun SyncComposerMentionImmSelection(
    focused: Boolean,
    textFieldState: TextFieldState,
    visualSelection: TextRange,
    appliedTransform: () -> ComposerAppliedTransformState?,
) = Unit
