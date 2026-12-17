package build.raft.designsystem.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.PlatformImeOptions

// Singleton instance so repeated recompositions preserve structural/reference equality in
// BasicTextField and never restart the native UIKit input session unnecessarily.
@OptIn(ExperimentalComposeUiApi::class)
private val RaftNativeTextInputPlatformImeOptions: PlatformImeOptions =
    PlatformImeOptions {
        usingNativeTextInput(true)
    }

@OptIn(ExperimentalComposeUiApi::class)
actual fun KeyboardOptions.withRaftNativeTextInput(enabled: Boolean): KeyboardOptions {
    if (!enabled || platformImeOptions != null) return this
    return copy(platformImeOptions = RaftNativeTextInputPlatformImeOptions)
}
