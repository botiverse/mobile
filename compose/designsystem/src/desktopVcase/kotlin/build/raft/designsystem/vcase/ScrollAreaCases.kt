package build.raft.designsystem.vcase

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftScrollbarSize
import build.raft.designsystem.components.RaftScrollbarTrigger
import build.raft.designsystem.components.raftMaskFadeX
import build.raft.designsystem.components.raftMaskFadeY
import build.raft.designsystem.components.raftScrollbar
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiPalette
import dev.vcase.VCase

// raft-ui 0.60 ScrollArea's overlay scrollbar, drawn at rest (`trigger = None`, as it shows while
// scrolling), light and dark: a scroll at its top, one scrolled down, a small one and a lazy list
// scrolled into its middle. The thumb is `foreground` at 42%, 3dp from the edge, with no track.
// These replace ScrollAreaScreenshotTest (scroll_area_scrollbar, scroll_area_mask_fade_x, each _light/_dark).

@VCase("ds.scroll-area.scrollbar")
@Composable
fun ScrollAreaScrollbar() {
    val colors = RaftTheme.colors
    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(0 to RaftScrollbarSize.Medium, 400 to RaftScrollbarSize.Medium, 200 to RaftScrollbarSize.Small).forEach { (start, size) ->
            val scroll = rememberScrollState(start)
            Column(
                Modifier
                    .width(110.dp)
                    .height(240.dp)
                    .background(colors.layerCard)
                    .raftScrollbar(scroll, trigger = RaftScrollbarTrigger.None, size = size)
                    .verticalScroll(scroll)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(24) { RaftText("Row ${it + 1}", style = RaftTheme.typography.callout) }
            }
        }
        val list = rememberLazyListState(initialFirstVisibleItemIndex = 40)
        LazyColumn(
            Modifier
                .width(110.dp)
                .height(240.dp)
                .background(colors.layerCard)
                .raftScrollbar(list, trigger = RaftScrollbarTrigger.None),
            state = list,
        ) {
            items(100) { RaftText("Item ${it + 1}", Modifier.padding(8.dp), style = RaftTheme.typography.callout) }
        }
    }
}

/**
 * raft-ui `mask-fade-x` on a sideways strip of dots, light and dark: at its start (the end
 * fades), scrolled into its middle (both fade) and at its end (the start fades).
 */
@VCase("ds.scroll-area.mask-fade-x")
@Composable
fun ScrollAreaMaskFadeX() {
    val colors = RaftTheme.colors
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(0, 120, 10_000).forEach { start ->
            val scroll = rememberScrollState(start)
            Row(
                Modifier
                    .width(220.dp)
                    .background(colors.layerCard)
                    .raftMaskFadeX(scroll)
                    .horizontalScroll(scroll)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                repeat(16) { Row(Modifier.size(28.dp).clip(CircleShape).background(RaftUiPalette.info)) {} }
            }
        }
    }
}

/**
 * raft-ui `mask-fade-y` / `mask-fade-b-edge` on vertical strips of dots, light and dark: bottom
 * edge only (`top = false, bottom = true`), both edges (`top = true, bottom = true`) and top edge
 * only (`top = true, bottom = false`).
 */
@VCase("ds.scroll-area.mask-fade-y")
@Composable
fun ScrollAreaMaskFadeY() {
    val colors = RaftTheme.colors
    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(false to true, true to true, true to false).forEach { (top, bottom) ->
            Column(
                Modifier
                    .height(132.dp)
                    .background(colors.layerCard)
                    .raftMaskFadeY(top = top, bottom = bottom)
                    .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                repeat(4) { Row(Modifier.size(28.dp).clip(CircleShape).background(RaftUiPalette.info)) {} }
            }
        }
    }
}
