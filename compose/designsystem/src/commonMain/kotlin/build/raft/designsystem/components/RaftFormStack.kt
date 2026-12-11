package build.raft.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The vertical rhythm between the fields of a form ([RaftFormStack]).
 *
 * Every [RaftField] with `reserveMessage` keeps a 16dp message line under its control, so the
 * gap between two fields is that line plus [gap].
 */
enum class RaftFormSpacing(val gap: Dp) {
    /**
     * Web `<form className="stack-y-4">` (the agent runtime editor, settings forms): 16dp between
     * fields, so a field's hint (or its empty message line) never runs into the next label.
     */
    Form(16.dp),

    /**
     * Web `stack-y-1` (the Create Agent dialog, since 2026-09-03): 4dp, for a dense dialog where
     * every field reserves its message line ([RaftField] `reserveMessage`), which already holds
     * the fields apart.
     */
    Dense(4.dp),

    /**
     * Web `stack-y-3`: 12dp, the fields inside a [RaftDisclosure] group.
     */
    Group(12.dp),
}

/**
 * The column a form's fields stand in: [RaftField]s (and composite fields such as
 * [RaftKeyValueList] in a [RaftField]) [spacing] apart. Pages use it instead of their own
 * `Column(verticalArrangement = spacedBy(...))`, so every form keeps the same rhythm.
 *
 * ```
 * RaftFormStack {
 *     RaftField(label = "Runtime", description = "…", reserveMessage = true) { … }
 *     RaftField(label = "Model", reserveMessage = true) { … }
 *     RaftDisclosure(title = "Advanced", open = open, onOpenChange = { open = it }) { … }
 * }
 * ```
 */
@Composable
fun RaftFormStack(
    modifier: Modifier = Modifier,
    spacing: RaftFormSpacing = RaftFormSpacing.Form,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing.gap), content = content)
}
