package build.raft.designsystem.vcase

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftTagFilter
import build.raft.designsystem.components.RaftTagFilterMaxTagCount
import dev.vcase.VCase

private val People = listOf("Kirby", "Tenny", "Lagoon", "Scout", "Artea", "huxijin")
private val LongNames =
    listOf("proj-raft-ui-design-review", "Lagoon’s very long private chat with Scout", "triage-and-incident-response")

@Composable
private fun Filter(
    name: String,
    labels: List<String>,
    modifier: Modifier = Modifier,
    glyph: RaftGlyph? = RaftGlyph.AtSign,
    maxTagCount: RaftTagFilterMaxTagCount = RaftTagFilterMaxTagCount.Responsive,
    clearable: Boolean = true,
    expanded: Boolean = false,
) {
    RaftTagFilter(
        name = name,
        labels = labels,
        onOpen = {},
        onRemove = {},
        onClear = {},
        modifier = modifier,
        leadingIcon = glyph?.let { { RaftGlyphIcon(it, size = 14.dp) } },
        maxTagCount = maxTagCount,
        clearable = clearable,
        expanded = expanded,
    )
}

/**
 * [RaftTagFilter] (raft-ui 0.111.0 TagFilter, raft-design #1579): unset; one value; two; many
 * values folded into `+N` by width (`maxTagCount` responsive, in the 320dp cap); a fixed count;
 * `clearable` off; the list open; long names cut with an ellipsis.
 */
@VCase("ds.tag-filter.gallery")
@Composable
fun TagFilterGallery() {
    Column(Modifier.width(400.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("Unset")
        Filter("Assignee", emptyList())
        Caption("One value")
        Filter("Assignee", listOf("Kirby"))
        Caption("Two values")
        Filter("Assignee", listOf("Kirby", "Tenny"))
        Caption("Many values: responsive +N (320dp cap)")
        Filter("Assignee", People)
        Caption("maxTagCount = Count(2)")
        Filter("Assignee", People, maxTagCount = RaftTagFilterMaxTagCount.Count(2))
        Caption("clearable = false")
        Filter("Status", listOf("In progress", "Done"), glyph = RaftGlyph.CircleCheck, clearable = false)
        Caption("List open (expanded)")
        Filter("Assignee", listOf("Kirby", "Tenny"), expanded = true)
        Caption("No icon")
        Filter("Channel", listOf("#proj-chat", "#triage"), glyph = null)
        Caption("Long names: one tag, name and tag cut")
        Filter("Destinations of this forward", LongNames, glyph = RaftGlyph.Forward)
        Caption("Long names: responsive")
        Filter("Channel", LongNames, glyph = RaftGlyph.Hash)
    }
}

/** `maxTagCount` none: every tag, the group wrapping onto more lines inside its 320dp cap and in a narrower parent. */
@VCase("ds.tag-filter.wrap")
@Composable
fun TagFilterWrap() {
    Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("None: fits on one line")
        Filter("Assignee", listOf("Kirby", "Tenny"), maxTagCount = RaftTagFilterMaxTagCount.None)
        Caption("None: wraps (320dp cap)")
        Filter("Assignee", People, maxTagCount = RaftTagFilterMaxTagCount.None)
        Caption("None: wraps in a 240dp parent, long names")
        Column(Modifier.width(240.dp)) {
            Filter("Channel", LongNames, glyph = RaftGlyph.Hash, maxTagCount = RaftTagFilterMaxTagCount.None)
        }
        Caption("None, clearable = false")
        Filter("Assignee", People, maxTagCount = RaftTagFilterMaxTagCount.None, clearable = false)
    }
}

/**
 * A toolbar's filters on a 360dp phone (raft-ui `tag-filter/compositions/toolbar`): Status and
 * Assignee applied, Channel unset, wrapping as the web's `flex-wrap gap-2`; then one filter given
 * the whole 360dp less the page's 16dp sides.
 */
@OptIn(ExperimentalLayoutApi::class)
@VCase("ds.tag-filter.narrow-360")
@Composable
fun TagFilterNarrow() {
    Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("Toolbar at 360dp")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Filter("Status", listOf("In progress", "Done"), glyph = RaftGlyph.CircleCheck)
            Filter("Assignee", listOf("Kirby", "Tenny", "Lagoon", "Scout"))
            Filter("Channel", emptyList(), glyph = RaftGlyph.Hash)
        }
        Caption("328dp row (360 less 16dp sides)")
        Column(Modifier.width(328.dp)) {
            Filter("Destinations", listOf("#proj-chat", "Kirby", "#triage", "Lagoon", "#proj-mobile"), glyph = RaftGlyph.Forward)
        }
        Caption("200dp row")
        Column(Modifier.width(200.dp)) {
            Filter("Assignee", People)
        }
    }
}
