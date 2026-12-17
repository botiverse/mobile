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
 * Returns these [KeyboardOptions] configured for native platform text input when [enabled] is
 * `true` on platforms that support it (iOS/iPadOS), preserving all existing fields (`imeAction`,
 * `autoCorrectEnabled`, `capitalization`, `keyboardType`, `showKeyboardOnFocus`, `hintLocales`).
 *
 * - When [enabled] is `false`, returns `this` unchanged.
 * - If the caller already supplied a non-null [KeyboardOptions.platformImeOptions], preserves it
 *   unchanged rather than clobbering caller-specific platform options.
 * - On non-iOS platforms (Android, Desktop), always returns `this` unchanged.
 */
expect fun KeyboardOptions.withRaftNativeTextInput(enabled: Boolean): KeyboardOptions
