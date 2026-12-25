package build.raft.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette

/**
 * How raft-ui 0.120.10 `AvatarOrigin` sits on an avatar of one size: the mark's [edge], how far it
 * overhangs the avatar's outer top and left edges, and its shape. raft-ui measures its offsets
 * (`-left-1`, `left-[-3px]`) from inside the avatar's 1.5px ink border, so [overhang] is that
 * offset minus the border, as for [RaftAvatarSize.badgeOverhang].
 */
@Immutable
data class RaftAvatarOriginMetrics(
    val edge: Dp,
    val overhang: Dp,
    /** The server's initial, or null where it can't be read: a round mark is a plain dot without a logo. */
    val initialSize: TextUnit?,
) {
    /** A small avatar's mark is a circle; from `md` up it is a square tile. */
    val round: Boolean get() = initialSize == null

    /** The mark's ink edge, and the die-cut ring outside it in dark. */
    val stroke: Dp get() = if (round) RaftStroke.Hairline else RaftStroke.Control
}

/** [RaftAvatarOriginMetrics] on an avatar of [size]. With a logo ([hasLogo]) the mark is at least 10dp, so the logo can be made out. */
fun raftAvatarOriginMetrics(size: RaftAvatarSize, hasLogo: Boolean): RaftAvatarOriginMetrics =
    when (size) {
        RaftAvatarSize.Xl -> RaftAvatarOriginMetrics(19.dp, 3.5.dp, 11.sp)
        RaftAvatarSize.Lg -> RaftAvatarOriginMetrics(19.dp, 2.5.dp, 11.sp)
        RaftAvatarSize.Md -> RaftAvatarOriginMetrics(14.dp, 1.5.dp, 8.sp)
        RaftAvatarSize.Sm -> RaftAvatarOriginMetrics(10.dp, 1.5.dp, null)
        RaftAvatarSize.Xs, RaftAvatarSize.Xxs -> RaftAvatarOriginMetrics(if (hasLogo) 10.dp else 7.dp, 1.5.dp, null)
        RaftAvatarSize.Xxxs -> RaftAvatarOriginMetrics(if (hasLogo) 10.dp else 6.dp, 0.5.dp, null)
    }

/**
 * raft-ui 0.120.10 `AvatarOrigin`: the mark of someone from another server, on the top-left corner
 * of their [avatar] (the bottom-right stays the presence light or an assistant's face). It shows
 * the server's [logo] when the app has one, else its [initial]; on a small avatar, where an
 * initial can't be read, a round logo or a plain dot. [size] is the avatar's step and decides the
 * mark's size, place and shape ([raftAvatarOriginMetrics]). The mark takes no layout space.
 *
 * [logo] fills the mark; it is given the initial to show while the image loads or when it fails.
 * [markModifier] is the mark's own box, for its semantics: the mark has none, as the server's name
 * belongs in words beside the avatar.
 */
@Composable
fun RaftAvatarOriginBox(
    size: RaftAvatarSize,
    initial: String,
    modifier: Modifier = Modifier,
    markModifier: Modifier = Modifier,
    logo: (@Composable (fallback: @Composable () -> Unit) -> Unit)? = null,
    avatar: @Composable BoxScope.() -> Unit,
) {
    val metrics = raftAvatarOriginMetrics(size, hasLogo = logo != null)
    val shape = if (metrics.round) CircleShape else RoundedCornerShape(RaftRadius.Sticker)
    val radius = if (metrics.round) metrics.edge / 2 else RaftRadius.Sticker
    val fallback: @Composable () -> Unit = {
        val initialSize = metrics.initialSize
        if (initialSize != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RaftText(
                    text = initial,
                    style =
                        RaftTheme.typography.caption.copy(
                            fontSize = initialSize,
                            // `leading-none`.
                            lineHeight = initialSize,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                    color = RaftTheme.colors.brand,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
    Box(modifier) {
        avatar()
        Box(
            Modifier
                .align(Alignment.TopStart)
                .offset(x = -metrics.overhang, y = -metrics.overhang)
                .size(metrics.edge)
                .then(markModifier)
                .raftDieCutEdge(RaftTheme.colors.stickerEdge, radius, metrics.stroke)
                .background(RaftUiPalette.stickerInk, shape)
                .border(metrics.stroke, RaftUiPalette.stickerInk, shape)
                .padding(metrics.stroke),
        ) {
            val faceShape = if (metrics.round) CircleShape else RoundedCornerShape(RaftRadius.Sticker - metrics.stroke)
            Box(Modifier.fillMaxSize().clip(faceShape)) {
                if (logo != null) logo(fallback) else fallback()
            }
        }
    }
}
