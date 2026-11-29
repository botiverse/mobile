package build.raft.designsystem.vcase

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.designsystem.components.LocalRaftPressedPreview
import build.raft.designsystem.components.RaftMobileNavDefaults
import build.raft.designsystem.components.RaftMobileNavItem
import build.raft.designsystem.components.RaftMobileNavLabelFit
import build.raft.designsystem.components.RaftMobileNavServerPopoverItem
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import build.raft.designsystem.components.rememberRaftMobileNavLabelFit
import build.raft.designsystem.screenshot.AppIcon
import build.raft.designsystem.screenshot.AppIconImage
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import dev.vcase.VCase

// Android's 6-slot phone bar (5 places + the server; Kirby, design v12 §7, #proj-mobile:#465):
// the whole row at one label size from rememberRaftMobileNavLabelFit, or icon-only when the
// longest label does not fit even at 9sp; the pills narrow with cells under 60dp (2dp each side).
// Home selected, Activity with the attention dot.

@VCase("ds.mobile-nav-server.six-slot")
@Composable
fun MobileNavSixSlot() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SixSlotRow(360.dp, listOf("Home", "Activity", "Tasks", "Search", "Members"))
        SixSlotRow(360.dp, listOf("Home", "Activity", "Tasks", "Search", "Computers"))
        SixSlotRow(320.dp, listOf("Home", "Activity", "Tasks", "Search", "Notifications"))
        SixSlotRow(280.dp, listOf("Home", "Activity", "Tasks", "Search", "Members"))
    }
}

@Composable
private fun SixSlotRow(width: Dp, labels: List<String>) {
    val cell = (width - RaftMobileNavDefaults.SidePadding * 2) / 6
    val fit = rememberRaftMobileNavLabelFit(labels, cell)
    val described =
        when (fit) {
            is RaftMobileNavLabelFit.Text -> "labels at ${fit.fontSize.value}sp"
            RaftMobileNavLabelFit.IconOnly -> "icon-only"
        }
    Caption("${width.value.toInt()}dp, longest \"${labels.maxBy { it.length }}\": $described")
    SixSlotBar(width, labels, fit)
}

@Composable
private fun SixSlotBar(width: Dp, labels: List<String>, fit: RaftMobileNavLabelFit) {
    val icons = listOf(AppIcon.House, AppIcon.Activity, AppIcon.SquareCheckBig, AppIcon.Bell, AppIcon.Users)
    Box(Modifier.width(width).height(RaftMobileNavDefaults.height()).background(RaftTheme.colors.layerCard)) {
        Row(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = RaftMobileNavDefaults.SidePadding)
                .padding(top = RaftStroke.Hairline + RaftMobileNavDefaults.TopPadding, bottom = RaftMobileNavDefaults.MinBottomPadding),
        ) {
            CompositionLocalProvider(LocalRaftPressedPreview provides false) {
                labels.zip(icons).forEachIndexed { index, (label, icon) ->
                    RaftMobileNavItem(
                        label = label,
                        selected = index == 0,
                        onClick = {},
                        icon = { ink -> AppIconImage(icon, RaftMobileNavDefaults.IconSize, ink) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        attention = index == 1,
                        showLabel = fit.showLabel,
                        labelFontSize = fit.labelFontSize,
                    )
                }
                RaftMobileNavServerPopoverItem(
                    label = "Botiverse",
                    state = RaftMobileNavServerPopoverState(),
                    avatar = { size -> SixSlotServerFace(size) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    showLabel = fit.showLabel,
                    labelFontSize = fit.labelFontSize,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(RaftTheme.colors.lineSeam))
    }
}

/** The app's server avatar fallback: the initial in brand yellow on an ink tile. */
@Composable
private fun SixSlotServerFace(size: Dp) {
    Box(
        Modifier.size(size).background(RaftUiPalette.stickerInk, RoundedCornerShape(RaftRadius.Sticker)),
        contentAlignment = Alignment.Center,
    ) {
        RaftText(
            "B",
            style = RaftTheme.typography.callout.copy(fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold),
            color = RaftUiPalette.selected,
            maxLines = 1,
        )
    }
}
