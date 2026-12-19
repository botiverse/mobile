package build.raft.app.shell

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout

/**
 * Places the content at (0, 0) only while [placed] is true; an unplaced subtree stays composed and
 * measured (its state kept) but is neither drawn nor hit-tested. Used by the kept-alive hosts:
 * [RaftChildPage] (a page that is inactive and not fading out), [AppShellTabFadeThroughStack]
 * (a tab that is not selected and not the outgoing one), [AppShellBuiltInContentLayer] (the
 * built-in tabs while an App tab is shown), [AppShellMobileAppTabHostContent] (an App tab slot that
 * is not active) and the stack's root page (the shell while a settled page covers it).
 *
 * [placed] is read in the MEASURE block on purpose, not only in the placement block (iOS 1.41.1
 * crash "LayoutNode should be attached to an owner", Lagoon d180): read in placement only, a flip
 * re-ran just this node's placement, which replays the host's cached MeasureResult -- and a child
 * the page dropped in the same pass (a thread notification tap after ~100 s in the background:
 * the page goes active -> placed while its content swaps) could still be in that result, already
 * detached, so placing it threw in requireOwner. Read in measure, the flip remeasures the host
 * node: its measure policy runs once more and builds a fresh result from the children it has
 * now. Children whose constraints did not change are not remeasured and nothing recomposes, so
 * the only cost is that one host measure per flip; what is drawn is unchanged.
 */
internal fun Modifier.raftPlacedWhen(placed: () -> Boolean): Modifier =
    this.layout { measurable, constraints ->
        val isPlaced = placed()
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            if (isPlaced) placeable.place(0, 0)
        }
    }
