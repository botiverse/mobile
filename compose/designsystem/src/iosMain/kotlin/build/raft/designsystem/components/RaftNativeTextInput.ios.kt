package build.raft.designsystem.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PlatformImeOptions

// Singleton instances so repeated recompositions preserve structural/reference equality in
// BasicTextField and never restart the native UIKit input session unnecessarily.
//
// In UIKit, leaving `UITextInputTraits.textContentType == nil` enables AutoFill heuristics on
// visible `UIView <UITextInput>` views; when the app declares `webcredentials:app.raft.build`,
// iOS surfaces third-party TOTP verification code / password prompts (e.g. Bitwarden) on normal
// message composers and search inputs (#proj-mobile:#785). Passing an explicit empty string `""`
// disables UIKit AutoFill heuristics (matching Flutter's `FlutterTextInputPlugin.mm`) while
// keeping Password / NumberPassword / Email / Phone fields on Compose's default autofill mapping.
@OptIn(ExperimentalComposeUiApi::class)
private val RaftNativeTextInputPlatformImeOptions: PlatformImeOptions =
    PlatformImeOptions {
        usingNativeTextInput(true)
    }

@OptIn(ExperimentalComposeUiApi::class)
private val RaftDisableAutofillPlatformImeOptions: PlatformImeOptions =
    PlatformImeOptions {
        textContentType("")
    }

@OptIn(ExperimentalComposeUiApi::class)
private val RaftNativeTextInputDisableAutofillPlatformImeOptions: PlatformImeOptions =
    PlatformImeOptions {
        usingNativeTextInput(true)
        textContentType("")
    }

private fun KeyboardType.raftAllowsDefaultIosAutofill(): Boolean =
    this == KeyboardType.Password ||
        this == KeyboardType.NumberPassword ||
        this == KeyboardType.Email ||
        this == KeyboardType.Phone

@OptIn(ExperimentalComposeUiApi::class)
actual fun KeyboardOptions.withRaftNativeTextInput(enabled: Boolean): KeyboardOptions {
    if (platformImeOptions != null) return this
    val suppressAutofill = !keyboardType.raftAllowsDefaultIosAutofill()
    val resolved =
        when {
            enabled && suppressAutofill -> RaftNativeTextInputDisableAutofillPlatformImeOptions
            enabled -> RaftNativeTextInputPlatformImeOptions
            suppressAutofill -> RaftDisableAutofillPlatformImeOptions
            else -> return this
        }
    return copy(platformImeOptions = resolved)
}
