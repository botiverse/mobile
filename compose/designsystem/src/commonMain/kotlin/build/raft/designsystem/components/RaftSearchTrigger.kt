package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/** Metrics of [RaftSearchTrigger] (raft-ui `SearchTrigger`). */
object RaftSearchTriggerDefaults {
    /**
     * The trigger with a finger: the top bar's 36dp item. Under a fine pointer it is the bar's
     * 32dp item (sizing v12, raft-ui 0.65 desktop density): the trigger reads
     * [RaftTopBarDefaults.itemSize].
     */
    val Height: Dp = 36.dp

    /** `w-[clamp(360px,32vw,520px)]`. */
    val MinWidth: Dp = 360.dp
    val MaxWidth: Dp = 520.dp
    const val WindowFraction: Float = 0.32f

    internal val PaddingX: Dp = 12.dp
    internal val Gap: Dp = 8.dp
    internal val GlyphSize: Dp = 18.dp

    /** The trigger's width in a window [windowWidth] wide: clamp(360, 32% of it, 520). */
    fun width(windowWidth: Dp): Dp = (windowWidth * WindowFraction).coerceIn(MinWidth, MaxWidth)
}

/**
 * raft-ui `SearchTrigger`, the web top bar's search box: a button drawn as a field. It is
 * [RaftSearchTriggerDefaults.Height] tall with the field's 1.5dp `line-field` edge on
 * `layer-card`, an 18dp search glyph, [label] (the placeholder, "Search") in `foreground-hint`,
 * and an optional [shortcut] (raft-ui `Kbd`) at its end. It opens search rather than taking
 * input. Like every field it doesn't hover; a press lays the medium overlay (`fill-pressed`).
 *
 * Its width is [RaftSearchTriggerDefaults.width] of [windowWidth] (raft-ui
 * `clamp(360px, 32vw, 520px)`), never more than the room it is given. On a [RaftTopBar] it grows,
 * up to 520, into the room the bar's side regions leave over (web AppTopBar useElasticSearch).
 */
@Composable
fun RaftSearchTrigger(
    label: String,
    onClick: () -> Unit,
    windowWidth: Dp,
    modifier: Modifier = Modifier,
    shortcut: String? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    val colors = RaftTheme.colors
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val pressed = raftIsPressed(source)
    val focused = raftIsFocused(source)
    val shape = RoundedCornerShape(RaftRadius.Control)
    val baseWidth = RaftSearchTriggerDefaults.width(windowWidth)
    // On the top bar it grows into the room both side regions leave over, up to 520 (web
    // useElasticSearch); elsewhere it keeps the clamp.
    val topBarRoom = LocalRaftTopBarRoom.current
    val density = LocalDensity.current
    val growPx =
        if (topBarRoom == null) {
            0
        } else {
            with(density) {
                topBarRoom.centerGrowPx(
                    maxGrowPx = (RaftSearchTriggerDefaults.MaxWidth - baseWidth).coerceAtLeast(0.dp).toPx().toInt(),
                    trailingPaddingPx = (RaftTopBarDefaults.TrailingStartPadding + RaftTopBarDefaults.TrailingEndPadding).roundToPx(),
                )
            }
        }
    if (topBarRoom != null) SideEffect { topBarRoom.appliedGrowPx = growPx }
    val width = baseWidth + with(density) { growPx.toDp() }
    Box(
        // raft-ui's `search-trigger` slot, for the visual-testing component comparison.
        modifier
            .raftDefaultSlot("search-trigger")
            .width(width)
            .height(RaftTopBarDefaults.itemSize)
            .raftFocusRing(focused, RaftRadius.Control, colors)
            .background(colors.layerCard, shape)
            .raftPressOverlay(pressed, raftPressOverlayColor(RaftPressSurface.Paper, colors), RaftRadius.Control)
            .border(RaftStroke.Control, colors.lineField, shape)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                this.onClick(label = null) { onClick(); true }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier.padding(horizontal = RaftSearchTriggerDefaults.PaddingX),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftGlyphIcon(RaftGlyph.Search, size = RaftSearchTriggerDefaults.GlyphSize, color = colors.foregroundHint)
            Spacer(Modifier.width(RaftSearchTriggerDefaults.Gap))
            RaftText(
                text = label,
                style = RaftTheme.typography.body,
                color = colors.foregroundHint,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (shortcut != null) {
                Spacer(Modifier.width(RaftSearchTriggerDefaults.Gap))
                RaftKbd(shortcut)
            }
        }
    }
}

/**
 * raft-ui `Kbd`: a keyboard shortcut, `text-mono-meta` in `foreground-hint` inside a 1dp
 * `line-hairline` ring on a 3dp radius, at least 16dp wide, 4dp each side. The Return key
 * ([RaftKeyGlyph.Return], ↵) is drawn as the 12dp corner-down-left glyph (Kbd's `size-3` svg):
 * the mono face has no ↵, and the fallback font's drew a clipped mark on Android.
 */
@Composable
fun RaftKbd(text: String, modifier: Modifier = Modifier) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier
            .widthIn(min = 16.dp)
            .border(RaftStroke.Hairline, colors.lineHairline, shape)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (text == RaftKeyGlyph.Return) {
            // A blank line of the key's type keeps its height; the glyph sits on it.
            RaftText(text = " ", style = RaftTheme.typography.monoMeta, color = colors.foregroundHint, maxLines = 1, softWrap = false)
            RaftGlyphIcon(RaftGlyph.CornerDownLeft, size = 12.dp, color = colors.foregroundHint)
        } else {
            RaftText(text = text, style = RaftTheme.typography.monoMeta, color = colors.foregroundHint, maxLines = 1, softWrap = false)
        }
    }
}
