package build.raft.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/**
 * One group of a [RaftChoiceListMetaLine] (raft-ui 0.115.0 ChoiceList `meta: { groups }`,
 * botiverse/slock#18260): a node of the caller's ([Content], a computer's runtime marks) or
 * [Facts] ("4 agents", "RAM 69% used") drawn with " · " between them. A group stays whole on a
 * line; only a [Facts] group wider than the row on its own breaks, and then only between facts.
 */
@Immutable
sealed interface RaftChoiceListMetaGroup {
    /** On the group's own node (a test tag). */
    val modifier: Modifier

    /**
     * Facts, each kept whole on one line (raft-ui `whitespace-nowrap`), " · " after all but the
     * last. A blank fact is left out; with none left, the group is.
     */
    class Facts(
        val facts: List<AnnotatedString>,
        override val modifier: Modifier = Modifier,
    ) : RaftChoiceListMetaGroup

    /** The caller's node, given the line's ink (`foreground-muted`, or `foreground-hint` on a disabled row). */
    class Content(
        override val modifier: Modifier = Modifier,
        val content: @Composable (color: Color) -> Unit,
    ) : RaftChoiceListMetaGroup
}

/** The groups a [RaftChoiceListMetaLine] draws: blank facts and empty [RaftChoiceListMetaGroup.Facts] dropped. */
internal fun List<RaftChoiceListMetaGroup>.drawnMetaGroups(): List<RaftChoiceListMetaGroup> =
    mapNotNull { group ->
        when (group) {
            is RaftChoiceListMetaGroup.Content -> group
            is RaftChoiceListMetaGroup.Facts -> {
                val facts = group.facts.filter { it.isNotBlank() }
                when {
                    facts.isEmpty() -> null
                    facts.size == group.facts.size -> group
                    else -> RaftChoiceListMetaGroup.Facts(facts, group.modifier)
                }
            }
        }
    }

/** Test tags of a [RaftChoiceListMetaLine]'s parts (raft-ui `data-slot`s). */
object RaftChoiceListMetaTestTags {
    /** `choice-list-meta` with `data-grouped`. */
    const val Line = "raft-choice-list-meta-grouped"

    /** The "·" before a group: drawn only where the group does not start a line. */
    const val Separator = "raft-choice-list-meta-separator"

    /** `choice-list-meta-fact`: one fact's text (its " ·" after it is not read), never broken inside. */
    const val Fact = "raft-choice-list-meta-fact"
}

/**
 * raft-ui 0.115.0 ChoiceList meta line in groups (`{ groups: [marks, ["4 agents", "RAM 69%
 * used"]] }`; web use botiverse/slock#18260, the Move Agent target rows): for a row where people
 * compare every fact, so no fact may be hidden by a cut.
 *
 * - The [groups] are laid out on one line that wraps by groups: when the next group does not
 *   fit, the whole group moves to the next line and the "·" before it is not shown. A group
 *   wider than the row on its own breaks only between its facts, never inside one.
 * - Recipe: `text-footnote` `foreground-muted` (`foreground-hint` unless [enabled], raft-ui 0.116.2), each
 *   group after the first behind a "·" centred in 0.65em.
 * - Blank facts and empty groups are dropped; with nothing left, nothing is drawn.
 *
 * In a [RaftChoiceListItem] it is [RaftChoiceListItem.metaGroups]; a bespoke row draws it as its
 * last line.
 */
@Composable
fun RaftChoiceListMetaLine(
    groups: List<RaftChoiceListMetaGroup>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val drawn = groups.drawnMetaGroups()
    if (drawn.isEmpty()) return
    val style = RaftTheme.typography.footnote
    val color = if (enabled) RaftTheme.colors.foregroundMuted else RaftTheme.colors.foregroundHint
    val density = LocalDensity.current
    val separatorWidth = with(density) { (style.fontSize * 0.65f).toDp() }
    // The space between two facts (after the first's "·"): about a space's width.
    val factGap = with(density) { (style.fontSize * 0.25f).roundToPx() }
    Layout(
        modifier = modifier.testTag(RaftChoiceListMetaTestTags.Line),
        content = {
            drawn.forEach { group ->
                RaftText(
                    "·",
                    modifier = Modifier.width(separatorWidth).clearAndSetSemantics { testTag = RaftChoiceListMetaTestTags.Separator },
                    style = style,
                    color = color,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
                when (group) {
                    is RaftChoiceListMetaGroup.Content ->
                        Box(group.modifier, contentAlignment = Alignment.CenterStart) { group.content(color) }
                    is RaftChoiceListMetaGroup.Facts ->
                        MetaFacts(group.facts, factGap, group.modifier) { fact, last ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RaftText(fact, Modifier.testTag(RaftChoiceListMetaTestTags.Fact), style = style, color = color, maxLines = 1, softWrap = false)
                                if (!last) {
                                    RaftText("\u00A0·", Modifier.clearAndSetSemantics {}, style = style, color = color, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                }
            }
        },
    ) { measurables, constraints ->
        val maxWidth = constraints.maxWidth
        val bounded = constraints.hasBoundedWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        // (line, x, placeable) for each drawn part; a separator is placed only inside a line.
        val parts = mutableListOf<Triple<Int, Int, Placeable>>()
        val lineHeights = mutableListOf<Int>()
        var line = 0
        var x = 0
        var widest = 0
        measurables.chunked(2).forEachIndexed { index, (separator, group) ->
            var startsLine = index == 0 || x == 0
            if (!startsLine && bounded) {
                val needed = separator.maxIntrinsicWidth(Constraints.Infinity) + group.maxIntrinsicWidth(Constraints.Infinity)
                if (x + needed > maxWidth) {
                    line += 1
                    x = 0
                    startsLine = true
                }
            }
            if (lineHeights.size <= line) lineHeights += 0
            if (!startsLine) {
                val separatorPlaceable = separator.measure(loose)
                parts += Triple(line, x, separatorPlaceable)
                x += separatorPlaceable.width
                lineHeights[line] = maxOf(lineHeights[line], separatorPlaceable.height)
            }
            val available = if (bounded) (maxWidth - x).coerceAtLeast(0) else Constraints.Infinity
            val groupPlaceable = group.measure(loose.copy(maxWidth = available))
            parts += Triple(line, x, groupPlaceable)
            x += groupPlaceable.width
            widest = maxOf(widest, x)
            lineHeights[line] = maxOf(lineHeights[line], groupPlaceable.height)
        }
        val lineTops = lineHeights.runningFold(0) { top, height -> top + height }
        val width = constraints.constrainWidth(widest)
        val height = constraints.constrainHeight(lineTops.last())
        layout(width, height) {
            // `items-center`: each part centred on its line.
            parts.forEach { (partLine, partX, placeable) ->
                placeable.placeRelative(partX, lineTops[partLine] + (lineHeights[partLine] - placeable.height) / 2)
            }
        }
    }
}

/** A [RaftChoiceListMetaGroup.Facts] group: facts left to right, a fact moving whole to the next line when it does not fit. */
@Composable
private fun MetaFacts(
    facts: List<AnnotatedString>,
    gap: Int,
    modifier: Modifier,
    fact: @Composable (AnnotatedString, last: Boolean) -> Unit,
) {
    Layout(
        modifier = modifier,
        content = { facts.forEachIndexed { index, text -> fact(text, index == facts.lastIndex) } },
    ) { measurables, constraints ->
        val maxWidth = constraints.maxWidth
        val bounded = constraints.hasBoundedWidth
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val positions = mutableListOf<Pair<Int, Int>>()
        var x = 0
        var y = 0
        var lineHeight = 0
        var widest = 0
        placeables.forEach { placeable ->
            if (x > 0 && bounded && x + gap + placeable.width > maxWidth) {
                y += lineHeight
                x = 0
                lineHeight = 0
            }
            val left = if (x == 0) 0 else x + gap
            positions += left to y
            x = left + placeable.width
            widest = maxOf(widest, x)
            lineHeight = maxOf(lineHeight, placeable.height)
        }
        layout(constraints.constrainWidth(widest), constraints.constrainHeight(y + lineHeight)) {
            placeables.forEachIndexed { index, placeable ->
                val (left, top) = positions[index]
                placeable.placeRelative(left, top)
            }
        }
    }
}
