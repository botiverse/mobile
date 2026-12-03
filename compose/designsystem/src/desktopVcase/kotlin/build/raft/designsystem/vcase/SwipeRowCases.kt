package build.raft.designsystem.vcase

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftPullToRefreshPulledPreview
import build.raft.designsystem.components.RaftPullToRefreshStyle
import build.raft.designsystem.components.RaftSwipeAction
import build.raft.designsystem.components.RaftSwipeRow
import build.raft.designsystem.components.RaftSwipeSide
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiPalette
import dev.vcase.VCase

/**
 * [RaftSwipeRow] (#proj-mobile:#540, extracted from the Activity list) on a 375dp phone row, 72dp tall:
 * at rest; open on its two trailing actions (the full-swipe one solid `success` with ink at the outer
 * edge, the other `fill-muted`); pulled 70% of the row toward the start, past the 60% full swipe, where
 * the first action has grown over the whole uncovered area with its icon and word beside the row; and
 * open on its leading action. Settle frames let the full-swipe growth (140ms) finish.
 */
@VCase("ds.swipe-row.gallery", settleFrames = 14, frameIntervalMs = 16)
@Composable
fun SwipeRowGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Caption("At rest")
        SwipeRowSample(openSide = null)
        Caption("Open on the trailing actions")
        SwipeRowSample(openSide = RaftSwipeSide.End)
        Caption("Pulled past 60%: the full-swipe action covers the row")
        SwipeRowSample(openSide = null, previewRevealFraction = 0.7f)
        Caption("Open on the leading action")
        SwipeRowSample(openSide = RaftSwipeSide.Start)
    }
}

@Composable
private fun SwipeRowSample(openSide: RaftSwipeSide?, previewRevealFraction: Float = 0f) {
    val colors = RaftTheme.colors
    val done =
        RaftSwipeAction(
            key = "done",
            label = "Done",
            background = RaftUiPalette.success,
            foreground = RaftUiPalette.stickerInk,
            icon = { tint -> RaftGlyphIcon(RaftGlyph.Check, size = 18.dp, color = tint) },
        )
    val later =
        RaftSwipeAction(
            key = "later",
            label = "Later",
            background = colors.fillMuted,
            foreground = colors.foreground,
            icon = { tint -> RaftGlyphIcon(RaftGlyph.Clock, size = 18.dp, color = tint) },
        )
    val read =
        RaftSwipeAction(
            key = "read",
            label = "Read",
            background = colors.fillMuted,
            foreground = colors.foreground,
            icon = { tint -> RaftGlyphIcon(RaftGlyph.Check, size = 18.dp, color = tint) },
        )
    Box(Modifier.width(375.dp).border(1.dp, colors.lineSeam)) {
        RaftSwipeRow(
            gestureKey = "sample",
            trailingActions = listOf(done, later),
            openSide = openSide,
            onOpenChange = {},
            rowColor = colors.layerCanvas,
            fullSwipe = true,
            leadingAction = read,
            modifier = Modifier.fillMaxWidth(),
            previewRevealFraction = previewRevealFraction,
        ) {
            Column(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 16.dp), verticalArrangement = Arrangement.Center) {
                RaftText("#design", style = RaftTheme.typography.headline, color = colors.foreground)
                RaftText("Swipe toward the start for Done or Later", style = RaftTheme.typography.footnote, color = colors.foregroundMuted)
            }
        }
    }
}

/**
 * [RaftPullToRefresh][build.raft.designsystem.components.RaftPullToRefresh] in each platform's feel, a
 * 375 x 200dp list pulled 60% of the way to its threshold: Android's Material 3 indicator sliding in
 * over the list with its arc drawn to the pull; iOS's list moved down by the rubber band, the pixel
 * spinner in the gap lighting up with the pull (UIRefreshControl). Desktop has no pull.
 */
@VCase("ds.pull-to-refresh.gallery", settleFrames = 3, frameIntervalMs = 0)
@Composable
fun PullToRefreshGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Caption("Android (Material 3 indicator), pulled 60%")
        PulledList(RaftPullToRefreshStyle.Material)
        Caption("iOS (rubber band + spinner), pulled 60%")
        PulledList(RaftPullToRefreshStyle.Cupertino)
    }
}

@Composable
private fun PulledList(style: RaftPullToRefreshStyle) {
    val colors = RaftTheme.colors
    Box(Modifier.width(375.dp).height(200.dp).border(1.dp, colors.lineSeam)) {
        RaftPullToRefreshPulledPreview(style = style, pullFraction = 0.6f, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                listOf("#design", "#mobile", "#releases").forEach { name ->
                    Box(Modifier.height(56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                        RaftText(name, style = RaftTheme.typography.body, color = colors.foreground)
                    }
                }
            }
        }
    }
}
