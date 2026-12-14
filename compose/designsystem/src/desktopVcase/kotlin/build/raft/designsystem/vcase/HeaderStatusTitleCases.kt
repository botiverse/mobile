package build.raft.designsystem.vcase

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftHeaderStatusTitle
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import dev.vcase.VCase

// [RaftHeaderStatusTitle] (#proj-mobile:#651): a header's title giving way to a connection /
// sync status, the xs spinner and the muted text on the title's line. The statuses show at once
// here (no delay) with the spinner still on its first step.

@Composable
private fun HeaderTitle(text: String) {
    RaftText(text, style = RaftTheme.typography.headline, color = RaftTheme.colors.foreground, maxLines = 1)
}

/** Outlines the slot, so the title's and the status's boxes can be compared. */
@Composable
private fun SlotOutline(): Modifier = Modifier.border(RaftStroke.Hairline, RaftTheme.colors.lineSeam)

@Composable
private fun StatusTitle(
    title: String,
    status: String?,
    width: Dp? = null,
) {
    RaftHeaderStatusTitle(
        title = { HeaderTitle(title) },
        status = status,
        modifier = SlotOutline().then(if (width != null) Modifier.width(width) else Modifier),
        showDelayMillis = 0,
    )
}

@VCase("ds.header-status-title.gallery")
@Composable
fun HeaderStatusTitleGallery() {
    CompositionLocalProvider(LocalRaftSpinnerStillStep provides 0) {
        Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Title only (status null)")
            CanvasSurface(padded = true) { StatusTitle("Raft HQ", null) }
            Caption("Connecting…")
            CanvasSurface(padded = true) { StatusTitle("Raft HQ", "Connecting…") }
            Caption("zh: 连接中…")
            CanvasSurface(padded = true) { StatusTitle("Raft 总部", "连接中…") }
            Caption("zh: 正在等待网络…")
            CanvasSurface(padded = true) { StatusTitle("Raft 总部", "正在等待网络…") }
            Caption("Long status in a 160dp slot: one line, ellipsis")
            CanvasSurface(padded = true) { StatusTitle("Raft HQ", "Waiting for network connection…", width = 160.dp) }
        }
    }
}

/** Home's head: avatar, the name and ▾ (one clickable row in the app), and an action at the end. */
@Composable
private fun MockHomeHeader(status: String?) {
    Row(
        Modifier.width(300.dp).background(RaftTheme.colors.layerCanvas).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).background(RaftTheme.colors.brand400, RoundedCornerShape(RaftRadius.Sticker)))
        Spacer(Modifier.width(10.dp))
        RaftHeaderStatusTitle(
            title = { HeaderTitle("Raft HQ") },
            status = status,
            modifier = SlotOutline().weight(1f, fill = false),
            showDelayMillis = 0,
        )
        Spacer(Modifier.width(4.dp))
        RaftGlyphIcon(RaftGlyph.ChevronDown, size = 16.dp, color = RaftTheme.colors.foregroundMuted)
        Spacer(Modifier.weight(1f))
        RaftIconButton(onClick = {}, tooltip = "Search", variant = RaftButtonVariant.Ghost) { RaftGlyphIcon(RaftGlyph.Search, size = 20.dp) }
    }
}

/** A thread's head: Back, the title taking the rest of the row, ⋯. */
@Composable
private fun MockThreadHeader(status: String?) {
    Row(
        Modifier.width(300.dp).background(RaftTheme.colors.layerCanvas).padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftIconButton(onClick = {}, tooltip = "Back", variant = RaftButtonVariant.Ghost) { RaftGlyphIcon(RaftGlyph.ArrowLeft, size = 20.dp) }
        RaftHeaderStatusTitle(
            title = { HeaderTitle("#proj-mobile") },
            status = status,
            modifier = SlotOutline().weight(1f),
            showDelayMillis = 0,
        )
        RaftIconButton(onClick = {}, tooltip = "More actions", variant = RaftButtonVariant.Ghost) { RaftGlyphIcon(RaftGlyph.Ellipsis, size = 20.dp) }
    }
}

@VCase("ds.header-status-title.header-row")
@Composable
fun HeaderStatusTitleHeaderRow() {
    CompositionLocalProvider(LocalRaftSpinnerStillStep provides 0) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Title | status, side by side: same row height, nothing else moves")
            listOf<@Composable (String?) -> Unit>(
                { MockHomeHeader(it) },
                { MockThreadHeader(it) },
            ).forEach { header ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Column {
                        header(null)
                        Box(Modifier.width(300.dp).height(RaftStroke.Hairline).background(RaftTheme.colors.lineSeam))
                    }
                    Column {
                        header("Waiting for network…")
                        Box(Modifier.width(300.dp).height(RaftStroke.Hairline).background(RaftTheme.colors.lineSeam))
                    }
                }
            }
        }
    }
}
