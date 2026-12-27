package build.raft.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.theme.RaftTheme

/**
 * raft-ui 0.120.0 `ListRowGroupHeading`: the heading over a [RaftListRowGroup] ("Runs on" on an
 * agent's profile). `text-footnote` bold in `foreground-hint`, on the card's own edge, and it keeps
 * its 8dp to the group: put it right above the group, with no spacing of the parent's between them.
 */
@Composable
fun RaftListRowGroupHeading(text: String, modifier: Modifier = Modifier) {
    RaftSectionEyebrow(text, modifier.padding(bottom = RaftListRowGroupHeadingGap))
}

/**
 * raft-ui 0.120.1 `ListRowAccordionItem`: a plain [RaftListRow] that opens a panel right under it.
 * Put items in a [RaftListRowGroup] (the web's `ListRowAccordion` is that same card), mixed with
 * ordinary rows as needed, with `divider = true` on every one after the first. The caller holds
 * which item is open ([expanded]); the web opens one at a time.
 *
 * - The row draws its own chevron after [trailing]: 20dp, pointing down, so it reads as opening in
 *   place and not as going to a page, and turned up while open. Open draws no fill.
 * - The [panel] opens at once, with no height animation: its content starts on the row's title
 *   ([panelStart]: 48dp past a 20dp [leading] icon, 16dp without one), 16dp from the end, with the
 *   settings inset (12dp) under it and none above. It leaves the composition while closed.
 * - [modifier] is the row's, [panelModifier] the panel's. Screen readers get expand / collapse.
 */
@Composable
fun RaftListRowAccordionItem(
    title: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    panelModifier: Modifier = Modifier,
    divider: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    subtitleContent: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    panelStart: Dp = if (leading != null) RaftListRowAccordionIconPanelStart else RaftListRowAccordionPanelEdge,
    panel: @Composable ColumnScope.() -> Unit,
) {
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        onClick = { onExpandedChange(!expanded) },
        divider = divider,
        leading = leading,
        subtitleContent = subtitleContent,
        trailing = {
            trailing?.invoke(this)
            RaftListRowAccordionChevron(expanded)
        },
        modifier =
            modifier.semantics {
                if (expanded) {
                    collapse { onExpandedChange(false); true }
                } else {
                    expand { onExpandedChange(true); true }
                }
            },
    )
    if (expanded) {
        Column(
            panelModifier
                .raftSlot("list-row-accordion-panel")
                .fillMaxWidth()
                .padding(start = panelStart, end = RaftListRowAccordionPanelEdge, bottom = RaftListRowVariant.Plain.touchPaddingY),
            content = panel,
        )
    }
}

/** `ListRowChevron` with `ChevronDown`: 20dp ink-3, turned 180 degrees while [expanded]. */
@Composable
private fun RaftListRowAccordionChevron(expanded: Boolean) {
    val reducedMotion = rememberRaftReducedMotion()
    val turn by animateFloatAsState(if (expanded) 180f else 0f, if (reducedMotion) snap() else tween(ChevronTurnMillis))
    RaftGlyphIcon(
        RaftGlyph.ChevronDown,
        Modifier.rotate(turn),
        size = 20.dp,
        color = LocalRaftListRowInks.current?.ink3 ?: RaftTheme.colors.foregroundHint,
    )
}

/** `mb-2` under a group's heading. */
private val RaftListRowGroupHeadingGap = 8.dp

/** `--list-row-panel-start: 48px`: the row's 16dp edge, a 20dp icon and the 12dp gap. */
private val RaftListRowAccordionIconPanelStart = 48.dp

/** The panel's end inset, and its start when the row has no icon. */
private val RaftListRowAccordionPanelEdge = 16.dp

/** Tailwind `transition-transform`. */
private const val ChevronTurnMillis = 150
