package build.raft.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/**
 * A collapsible group of form fields: the web runtime form's "Advanced" (`RuntimeDisclosureToggle`
 * and the group under it; raft-design `button.rf-section__title`).
 *
 * - The toggle: [title] in the section-title type ([RaftSectionEyebrow]: `text-footnote` bold,
 *   `foreground-hint`, sentence case), a 14dp chevron 8dp before it (right while closed, down
 *   while open). A button (its touch target widens to 44dp), and screen readers hear it as
 *   expanded or collapsed with the matching action, as `aria-expanded`. Disabled it greys out.
 * - Open: [content] 12dp under the toggle, behind a 1dp `line-hairline` rule on its start edge
 *   with 12dp before the fields (web `mt-3 border-l border-line-hairline pl-3`), the fields
 *   [RaftFormSpacing.Group] (12dp) apart (`stack-y-3`). Closed, the group takes no room.
 *
 * The caller owns [open] (the web opens the group when a field in it holds a value or an error).
 */
@Composable
fun RaftDisclosure(
    title: String,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier) {
        RaftDisclosureToggle(title = title, open = open, onOpenChange = onOpenChange, enabled = enabled)
        if (open) {
            val hairline = RaftTheme.colors.lineHairline
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = RaftDisclosureGroupTop)
                    .drawBehind {
                        val stroke = RaftStroke.Hairline.toPx()
                        val x = if (layoutDirection == LayoutDirection.Ltr) stroke / 2f else size.width - stroke / 2f
                        drawLine(hairline, Offset(x, 0f), Offset(x, size.height), strokeWidth = stroke)
                    }
                    .padding(start = RaftDisclosureGroupInset),
                verticalArrangement = Arrangement.spacedBy(RaftFormSpacing.Group.gap),
                content = content,
            )
        }
    }
}

/**
 * The toggle of a [RaftDisclosure] on its own, for a group the caller lays out itself. See
 * [RaftDisclosure].
 */
@Composable
fun RaftDisclosureToggle(
    title: String,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = RaftTheme.colors
    val ink = if (enabled) colors.foregroundHint else colors.foregroundDisabled
    Row(
        modifier
            .raftClickable(
                onClick = { onOpenChange(!open) },
                enabled = enabled,
                shape = RoundedCornerShape(RaftRadius.Control),
            )
            .semantics {
                if (open) {
                    collapse { onOpenChange(false); true }
                } else {
                    expand { onOpenChange(true); true }
                }
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftGlyphIcon(
            if (open) RaftGlyph.ChevronDown else RaftGlyph.ChevronRight,
            size = RaftDisclosureChevronSize,
            color = ink,
        )
        RaftText(title, style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold), color = ink)
    }
}

/** Web `ChevronDown size={14}`. */
private val RaftDisclosureChevronSize = 14.dp

/** Web `mt-3`. */
private val RaftDisclosureGroupTop = 12.dp

/** Web `pl-3`. */
private val RaftDisclosureGroupInset = 12.dp
