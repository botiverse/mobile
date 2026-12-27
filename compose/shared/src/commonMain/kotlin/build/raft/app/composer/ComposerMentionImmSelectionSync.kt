package build.raft.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextRange

/**
 * Snapshot of the exact `(rawText, rawSelection, visualSelection)` last produced by
 * `OutputTransformation.applyToBuffer` for the live field value.
 */
internal data class ComposerAppliedTransformState(
    val rawText: String,
    val rawSelection: TextRange,
    val visualSelection: TextRange,
)

/**
 * Pure state machine deciding whether an `OutputTransformation` visual-selection shift requires an
 * explicit Android `InputMethodManager.updateSelection(...)` notification.
 *
 * Compose Foundation's `TransformedTextFieldState.collectImeNotifications` only fires synchronously
 * when `TextFieldState.value` mutates — NOT when external snapshot state read inside
 * `OutputTransformation` (such as `mentionUnits` hydrating after manual `@handle `, paste, Undo,
 * roster load, or flag toggle) changes rendered text length. Even when hydration completes on the
 * same vsync frame as the raw edit (via `snapshotFlow` on the main handler before Choreographer),
 * Compose's synchronous `collectImeNotifications` already sent the pre-hydration visual selection
 * recorded in [ComposerAppliedTransformState].
 *
 * Sync fires whenever `focused && !isComposing` and the target `visualSelection` differs from what
 * IMM currently holds (either [appliedTransform] on a raw-change frame, or the last synced visual
 * selection on an unchanged-raw frame).
 */
internal class ComposerImmVisualSelectionSyncTracker {
    private var lastRawText: String? = null
    private var lastRawSelection: TextRange? = null
    private var lastImmVisualSelection: TextRange? = null

    fun reset() {
        lastRawText = null
        lastRawSelection = null
        lastImmVisualSelection = null
    }

    fun resolveSyncSelection(
        focused: Boolean,
        rawText: String,
        rawSelection: TextRange,
        rawComposition: TextRange?,
        visualSelection: TextRange,
        appliedTransform: ComposerAppliedTransformState?,
    ): TextRange? {
        val isComposing = rawComposition != null && !rawComposition.collapsed
        val sameRawState = rawText == lastRawText && rawSelection == lastRawSelection
        if (!focused) {
            lastRawText = rawText
            lastRawSelection = rawSelection
            lastImmVisualSelection = visualSelection
            return null
        }
        val immBaseline =
            if (!sameRawState) {
                appliedTransform
                    ?.takeIf { it.rawText == rawText && it.rawSelection == rawSelection }
                    ?.visualSelection
                    ?: rawSelection
            } else {
                lastImmVisualSelection
            }
        lastRawText = rawText
        lastRawSelection = rawSelection
        if (isComposing) {
            lastImmVisualSelection = immBaseline ?: visualSelection
            return null
        }
        return if (immBaseline != null && visualSelection != immBaseline) {
            lastImmVisualSelection = visualSelection
            visualSelection
        } else {
            lastImmVisualSelection = visualSelection
            null
        }
    }
}

@Composable
internal expect fun SyncComposerMentionImmSelection(
    focused: Boolean,
    textFieldState: TextFieldState,
    visualSelection: TextRange,
    appliedTransform: () -> ComposerAppliedTransformState?,
)
