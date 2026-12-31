package build.raft.designsystem.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether Raft text fields should opt into Compose Multiplatform's native platform text input
 * implementation (on iOS/iPadOS, `PlatformImeOptions { usingNativeTextInput(true) }` for Apple
 * Pencil Scribble and native `UITextInput` handling, `#proj-mobile:#678`).
 *
 * Default `false`: zero behavior change when not provided or when the feature flag is off.
 */
val LocalRaftUseNativeTextInput = staticCompositionLocalOf { false }

/**
 * Returns these [KeyboardOptions] configured with Raft's platform text-input options on platforms
 * that support them (iOS/iPadOS), preserving all existing fields (`imeAction`,
 * `autoCorrectEnabled`, `capitalization`, `keyboardType`, `showKeyboardOnFocus`, `hintLocales`):
 *
 * - On iOS/iPadOS, non-credential fields (anything other than `KeyboardType.Password`,
 *   `KeyboardType.NumberPassword`, `KeyboardType.Email`, and `KeyboardType.Phone`) explicitly set
 *   `textContentType("")` so UIKit's AutoFill heuristics do not offer domain-associated password
 *   or one-time verification code suggestions (e.g. Bitwarden / Passwords) above the keyboard on
 *   general chat composers and search bars (`#proj-mobile:#785`).
 * - When [enabled] is `true` on iOS/iPadOS, also opts into Compose Multiplatform's native UIKit
 *   text input (`usingNativeTextInput(true)`).
 * - If the caller already supplied a non-null [KeyboardOptions.platformImeOptions], preserves it
 *   unchanged rather than clobbering caller-specific platform options.
 * - On non-iOS platforms (Android, Desktop), always returns `this` unchanged.
 */
expect fun KeyboardOptions.withRaftNativeTextInput(enabled: Boolean): KeyboardOptions
