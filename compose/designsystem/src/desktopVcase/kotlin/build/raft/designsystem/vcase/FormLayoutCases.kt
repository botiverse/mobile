package build.raft.designsystem.vcase

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDisclosure
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftFormSpacing
import build.raft.designsystem.components.RaftFormStack
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftKeyValueList
import build.raft.designsystem.components.RaftTextField
import dev.vcase.VCase

private val NoEntries: List<Pair<String, String>> = emptyList()
private val OneEntry = listOf("API_URL" to "https://example.com")

@Composable
private fun EnvVarList(
    entries: List<Pair<String, String>>,
    enabled: Boolean = true,
    withCopy: Boolean = false,
) {
    RaftKeyValueList(
        entries = entries,
        onChange = {},
        addLabel = "Add variable",
        keyLabel = "Environment variable name",
        valueLabel = { "Value for ${it.ifEmpty { "environment variable" }}" },
        removeLabel = "Remove environment variable",
        enabled = enabled,
        actions =
            if (withCopy) {
                {
                    RaftButton(
                        text = "Copy from an agent",
                        onClick = {},
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                        enabled = enabled,
                        leadingIcon = { RaftGlyphIcon(RaftGlyph.Copy, size = 16.dp) },
                    )
                }
            } else {
                null
            },
    )
}

/**
 * [RaftKeyValueList] (web KeyValueInputRow + KeyValueAddButton) in its [RaftField]: one row and
 * Add, an empty row with the Copy action beside Add, no rows, and disabled.
 */
@VCase("ds.key-value-list.states")
@Composable
fun KeyValueListStatesGallery() {
    CanvasSurface(padded = true) {
        Column(Modifier.width(358.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RaftField(label = "Environment variables", optional = true, reserveMessage = true) { EnvVarList(OneEntry) }
            RaftField(label = "Environment variables", optional = true, reserveMessage = true) {
                EnvVarList(listOf("" to ""), withCopy = true)
            }
            RaftField(label = "Environment variables", optional = true, reserveMessage = true) { EnvVarList(NoEntries) }
            RaftField(label = "Environment variables", optional = true, enabled = false, reserveMessage = true) {
                EnvVarList(OneEntry, enabled = false)
            }
        }
    }
}

/** [RaftDisclosure] closed, open (hairline rule, 12dp group) and disabled. */
@VCase("ds.disclosure.states")
@Composable
fun DisclosureStatesGallery() {
    CanvasSurface(padded = true) {
        Column(Modifier.width(326.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RaftDisclosure(title = "Advanced", open = false, onOpenChange = {}) {}
            RaftDisclosure(title = "Advanced", open = true, onOpenChange = {}) {
                RaftField(label = "Base URL", description = "Leave empty for the provider's own.", reserveMessage = true) {
                    RaftTextField("", onValueChange = {}, modifier = Modifier.fillMaxWidth(), placeholder = "https://")
                }
                RaftField(label = "Proxy", reserveMessage = true) {
                    RaftTextField("", onValueChange = {}, modifier = Modifier.fillMaxWidth())
                }
            }
            RaftDisclosure(title = "Advanced", open = false, onOpenChange = {}, enabled = false) {}
        }
    }
}

/**
 * A runtime config form as the web draws it (`<form className="stack-y-4">`): [RaftFormStack]
 * [RaftFormSpacing.Form] fields with hints, then the open Advanced group holding the
 * environment variables (one row + Add).
 */
@VCase("ds.form.runtime-config")
@Composable
fun FormRuntimeConfigGallery() {
    CanvasSurface(padded = true) {
        RaftFormStack(Modifier.width(358.dp), spacing = RaftFormSpacing.Form) {
            RaftField(label = "Runtime", description = "Complex tasks are slower and may use more tokens.", reserveMessage = true) {
                RaftTextField("Antigravity CLI", onValueChange = {}, modifier = Modifier.fillMaxWidth())
            }
            RaftField(label = "Model", description = "Models signed in on this computer.", reserveMessage = true) {
                RaftTextField("Gemini 4 Neon", onValueChange = {}, modifier = Modifier.fillMaxWidth())
            }
            RaftField(label = "Reasoning effort", reserveMessage = true) {
                RaftTextField("High", onValueChange = {}, modifier = Modifier.fillMaxWidth())
            }
            RaftDisclosure(title = "Advanced", open = true, onOpenChange = {}) {
                RaftField(label = "Environment variables", optional = true, reserveMessage = true) { EnvVarList(OneEntry) }
            }
        }
    }
}
