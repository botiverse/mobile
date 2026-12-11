package build.raft.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/** Which text field of a [RaftKeyValueList] row. */
enum class RaftKeyValuePart { Key, Value }

/**
 * What a page adds to one text field of a [RaftKeyValueList] row: its editor behaviour
 * ([modifier], such as the app's IME and tap-outside handling) and [keyboardOptions].
 */
@Immutable
data class RaftKeyValueFieldInput(
    val modifier: Modifier = Modifier,
    val keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
)

/** Defaults for [RaftKeyValueList]. */
object RaftKeyValueListDefaults {
    /** raft-ui `ui.keyValue.keyPlaceholder` (machine syntax: not translated in most languages). */
    const val KeyPlaceholder = "KEY"

    /** raft-ui `ui.keyValue.valuePlaceholder`. */
    const val ValuePlaceholder = "value"

    /** A name is an identifier: no autocorrect ([RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions]). */
    val KeyKeyboardOptions: KeyboardOptions = RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions

    /** Each field as it is, with [KeyKeyboardOptions] on the key. */
    val fieldInput: @Composable (RaftKeyValuePart) -> RaftKeyValueFieldInput = { part ->
        RaftKeyValueFieldInput(keyboardOptions = if (part == RaftKeyValuePart.Key) KeyKeyboardOptions else KeyboardOptions.Default)
    }
}

/**
 * An editable list of name / value pairs, such as an agent's environment variables: the web
 * `KeyValueInputRow` rows and `KeyValueAddButton` (raft-ui `Input`, `Button`). Put it in a
 * [RaftField] (no single control to adopt) for its label, hint and error line.
 *
 * - Each row (`flex items-center gap-2`): the name field, a third of the row; `=` in
 *   `text-mono-code` `foreground-hint` (machine syntax); the value field taking the rest; and a
 *   ghost 32dp [RaftIconButton] with a 16dp `trash-2` that removes the row ([removeLabel], its
 *   tooltip and name), its touch target 44dp. Removing an unsaved row is reversible, so it is a
 *   quiet ghost button in the muted ink, never the red danger sticker.
 * - The fields are full [RaftTextField]s with placeholders [keyPlaceholder] / [valuePlaceholder]
 *   ("KEY" / "value"). They draw no visible label: screen readers read the name field as
 *   [keyLabel] ("Environment variable name") and the value field as [valueLabel] of the row's
 *   name ("Value for API_URL"), with "Required" after them when [required].
 * - Under the rows: a ghost `md` [RaftButton] with a leading 16dp `plus`, [addLabel] ("Add
 *   variable"), that appends an empty row, then [actions] (such as "Copy from an agent"), 8dp
 *   apart, wrapping onto a new line when they do not fit.
 * - Rows and the actions are 8dp apart (`stack-y-2`). [enabled] = false disables every control.
 *
 * [fieldInput] gives each field its editor behaviour and keyboard ([RaftKeyValueFieldInput]).
 * Rows are kept by index, as on the web; [entries] may hold rows with a blank name (half-typed),
 * which the caller decides what to do with.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RaftKeyValueList(
    entries: List<Pair<String, String>>,
    onChange: (List<Pair<String, String>>) -> Unit,
    addLabel: String,
    keyLabel: String,
    valueLabel: (key: String) -> String,
    removeLabel: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    required: Boolean = false,
    keyPlaceholder: String = RaftKeyValueListDefaults.KeyPlaceholder,
    valuePlaceholder: String = RaftKeyValueListDefaults.ValuePlaceholder,
    fieldInput: @Composable (RaftKeyValuePart) -> RaftKeyValueFieldInput = RaftKeyValueListDefaults.fieldInput,
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RaftKeyValueListGap)) {
        entries.forEachIndexed { index, (name, value) ->
            key(index) {
                RaftKeyValueRow(
                    name = name,
                    value = value,
                    onNameChange = { next -> onChange(entries.toMutableList().also { it[index] = next to value }) },
                    onValueChange = { next -> onChange(entries.toMutableList().also { it[index] = name to next }) },
                    onRemove = { onChange(entries.toMutableList().also { it.removeAt(index) }) },
                    keyLabel = keyLabel,
                    valueLabel = valueLabel(name),
                    removeLabel = removeLabel,
                    enabled = enabled,
                    required = required,
                    keyPlaceholder = keyPlaceholder,
                    valuePlaceholder = valuePlaceholder,
                    fieldInput = fieldInput,
                )
            }
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RaftKeyValueListGap),
            verticalArrangement = Arrangement.spacedBy(RaftKeyValueListGap),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            RaftButton(
                text = addLabel,
                onClick = { onChange(entries + ("" to "")) },
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Md,
                enabled = enabled,
                leadingIcon = { RaftGlyphIcon(RaftGlyph.Plus, size = RaftKeyValueListIconSize) },
                widenTouchTarget = true,
            )
            actions?.invoke(this)
        }
    }
}

@Composable
private fun RaftKeyValueRow(
    name: String,
    value: String,
    onNameChange: (String) -> Unit,
    onValueChange: (String) -> Unit,
    onRemove: () -> Unit,
    keyLabel: String,
    valueLabel: String,
    removeLabel: String,
    enabled: Boolean,
    required: Boolean,
    keyPlaceholder: String,
    valuePlaceholder: String,
    fieldInput: @Composable (RaftKeyValuePart) -> RaftKeyValueFieldInput,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(RaftKeyValueListGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // First in the row, so it is measured against the whole width: a third of it (`w-1/3`).
        CompositionLocalProvider(
            LocalRaftFieldState provides RaftFieldState(enabled = enabled, label = keyLabel, required = required, inField = true),
        ) {
            val input = fieldInput(RaftKeyValuePart.Key)
            RaftTextField(
                value = name,
                onValueChange = onNameChange,
                modifier = Modifier.fillMaxWidth(1f / 3f).then(input.modifier),
                placeholder = keyPlaceholder,
                keyboardOptions = input.keyboardOptions,
            )
        }
        RaftText("=", style = RaftTheme.typography.monoCode, color = RaftTheme.colors.foregroundHint)
        CompositionLocalProvider(
            LocalRaftFieldState provides RaftFieldState(enabled = enabled, label = valueLabel, required = required, inField = true),
        ) {
            val input = fieldInput(RaftKeyValuePart.Value)
            RaftTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f).then(input.modifier),
                placeholder = valuePlaceholder,
                keyboardOptions = input.keyboardOptions,
            )
        }
        RaftIconButton(
            onClick = onRemove,
            tooltip = removeLabel,
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Md,
            enabled = enabled,
            hitSize = RaftKeyValueRemoveHit,
        ) {
            RaftGlyphIcon(RaftGlyph.Trash2, size = RaftKeyValueListIconSize)
        }
    }
}

/** Web `gap-2` / `stack-y-2`. */
private val RaftKeyValueListGap = 8.dp

/** Web `<Trash2 size={16} />`, `<Plus size={16} />`. */
private val RaftKeyValueListIconSize = 16.dp

/** The 32dp remove button takes taps 44dp round it (raft-ui `::after`). */
private val RaftKeyValueRemoveHit = 44.dp
