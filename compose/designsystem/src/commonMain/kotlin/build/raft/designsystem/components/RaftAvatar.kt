package build.raft.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.RaftTypography
import build.raft.designsystem.tokens.RaftElevation
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette

/** raft-ui Avatar `type`: the fill under the face. Agents and people share the square. */
enum class RaftAvatarType {
    /** `inactive` (stone) until the agent's pixel avatar, which brings its own fill, covers it. */
    Agent,

    /** `palette-lavender`, under a photo or 1–2 initials. */
    Human,

    /** `sticker-ink`, under the server's image or its initial in `brand`. */
    Server,
}

/**
 * raft-ui Avatar `size`: multiples of 8 plus two 1.5px edges, so a face's pixels stay
 * even. [Xxs] is raft `2xs`, [Xxxs] `3xs` (14dp, outside the scale).
 */
enum class RaftAvatarSize(
    val edge: Dp,
    val initialsSize: TextUnit,
    val iconSize: Dp,
    val badgeEdge: Dp,
    /**
     * How far the presence light overhangs the right and bottom outer edges. raft-ui's
     * `-right-2` / `right-[-5px]` / `-right-1` / `right-[-3px]` / `-right-0.5` are measured
     * from the avatar's padding edge, inside its 1.5px ink border, so the overhang past the
     * outer edge is the offset minus that border.
     */
    val badgeOverhang: Dp,
    val badgeBorder: Dp,
    /** The outline cut out of the surface around the light. */
    val badgeCutout: Dp,
) {
    /** 99dp: the profile of an agent or a person; carries the hard sticker shadow. */
    Xl(99.dp, 40.sp, 48.dp, 20.dp, 6.5.dp, RaftStroke.Strong, 2.dp),

    /** 51dp: your own row in settings, profile cards. */
    Lg(51.dp, 22.sp, 24.dp, 14.dp, 3.5.dp, RaftStroke.Control, 2.dp),

    /** 35dp: messages and lists. */
    Md(35.dp, 15.sp, 18.dp, 11.dp, 2.5.dp, RaftStroke.Control, 2.dp),

    /** 27dp: search results, top bars. */
    Sm(27.dp, 13.sp, 14.dp, 9.dp, 1.5.dp, RaftStroke.Control, 2.dp),

    /** 19dp: the sidebar, chips, avatar stacks. */
    Xs(19.dp, 11.sp, 12.dp, 7.dp, 0.5.dp, RaftStroke.Hairline, 1.dp),

    /** 19dp (raft `2xs`): sidebar and DM rows. */
    Xxs(19.dp, 11.sp, 12.dp, 7.dp, 0.5.dp, RaftStroke.Hairline, 1.dp),

    /** 14dp (raft `3xs`): inline preview chips; outside the scale. */
    Xxxs(14.dp, 8.sp, 8.dp, 6.dp, 0.5.dp, RaftStroke.Hairline, 1.dp),
    ;

    /** raft-ui writes only one initial at `xs`, `2xs` and `sm`, where two don't fit. */
    val maxInitials: Int get() = if (this == Xl || this == Lg || this == Md) 2 else 1
}

/**
 * raft-ui 0.8.0 Avatar: the square sticker that stands for one agent or one person. A
 * `sticker-radius` square with a 1.5dp `sticker-ink` edge and a 1.5dp `sticker-edge` ring
 * outside (the die-cut edge in dark). [hardShadow] adds the 4dp hard sticker shadow (web
 * `shadow-sticker`): on at [RaftAvatarSize.Xl], and for a page that passes it at a smaller size,
 * as the web does for the `lg` avatar that heads the Agent profile. It takes no layout space.
 *
 * The face is, in order: [image] (the agent's pixel avatar or the person's photo, filling
 * the inside of the edge, 2dp corners) when given; else [initials] (Space Grotesk bold,
 * `sticker-ink`, sized by [size]; see [raftAvatarInitials]); else the placeholder person
 * icon. raft-ui hides a loading or failed image behind the fallback; here the caller
 * passes [image] only once it has loaded.
 *
 * This is raft-ui's Avatar frame, as generic as the web's: it does not know whose face it holds.
 * An agent's or a person's face, and what it falls back to (the default pixel robot, the
 * placeholder person; never initials), belong to the app's identity adapter, web `AvatarSlot`'s
 * counterpart (`RaftAppAvatar` / `RaftAppAvatarSticker` in `:shared`, keyed by `RaftAvatarKind`),
 * which fills [image]; pages do not choose a fallback through [initials].
 *
 * [presence] adds the presence light in the bottom-right corner, overhanging the edge, cut
 * out of [presenceCutoutColor]: the surface the avatar sits on, by default
 * [RaftTheme.surfaceColor] (`layer-card` in a card or list row). [contentDescription] names
 * the avatar when no name is next to it.
 */
@Composable
fun RaftAvatar(
    type: RaftAvatarType,
    size: RaftAvatarSize,
    modifier: Modifier = Modifier,
    initials: String? = null,
    presence: RaftPresence? = null,
    presenceCutoutColor: Color = RaftTheme.surfaceColor,
    contentDescription: String? = null,
    fillOverride: Color? = null,
    showFallbackBehindImage: Boolean = false,
    hardShadow: Boolean = size == RaftAvatarSize.Xl,
    image: (@Composable () -> Unit)? = null,
) {
    val fill =
        fillOverride
            ?: when (type) {
                RaftAvatarType.Agent -> RaftUiPalette.inactive
                RaftAvatarType.Human -> RaftUiPalette.paletteLavender
                RaftAvatarType.Server -> RaftUiPalette.stickerInk
            }
    RaftAvatarFrame(
        size = size,
        fill = fill,
        edge = RaftUiPalette.stickerInk,
        hardShadow = hardShadow,
        modifier =
            modifier.raftSlot("avatar").semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                    role = Role.Image
                }
            },
        badge =
            presence?.let { light ->
                { RaftAvatarPresenceLight(light, size, presenceCutoutColor) }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(RaftRadius.Xs))
                .then(raftAvatarTriggerFace())
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) {
            if (image == null || showFallbackBehindImage) {
                if (!initials.isNullOrBlank()) {
                    RaftAvatarInitialsText(initials, type, size)
                } else {
                    RaftAvatarPlaceholderIcon(Modifier.size(size.iconSize))
                }
            }
            if (image != null) {
                image()
            }
        }
    }
}

/**
 * [RaftAvatar]'s initials face on its own, for an [RaftAvatar] `image` that falls back to the
 * initials when it fails to load (a server's image): the same text the avatar draws without an
 * image, so a failed image never puts a second sticker inside the first.
 */
@Composable
fun RaftAvatarInitialsText(initials: String, type: RaftAvatarType, size: RaftAvatarSize) {
    RaftText(
        text = initials,
        style = raftAvatarInitialsStyle(size, RaftTheme.typography),
        color = if (type == RaftAvatarType.Server) RaftTheme.colors.brand else RaftUiPalette.stickerInk,
        maxLines = 1,
        softWrap = false,
    )
}

private fun raftAvatarInitialsStyle(size: RaftAvatarSize, typography: RaftTypography): TextStyle =
    typography.callout.copy(
        fontSize = size.initialsSize,
        // `leading-none`.
        lineHeight = size.initialsSize,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.01).em,
        textAlign = TextAlign.Center,
    )

/** The sticker frame shared by [RaftAvatar] and [RaftAvatarGroupCount]. */
@Composable
private fun RaftAvatarFrame(
    size: RaftAvatarSize,
    fill: Color,
    edge: Color,
    modifier: Modifier,
    hardShadow: Boolean = size == RaftAvatarSize.Xl,
    badge: (@Composable () -> Unit)? = null,
    face: @Composable () -> Unit,
) {
    val dark = RaftTheme.isDark
    val shape = RoundedCornerShape(RaftRadius.Sticker)
    Box(
        modifier
            .size(size.edge)
            // Paint order is bottom-up: the hard shadow, then the die-cut ring.
            .then(if (hardShadow) Modifier.raftHardShadow(RaftElevation.sticker(dark), RaftRadius.Sticker) else Modifier)
            .raftDieCutEdge(RaftTheme.colors.stickerEdge, RaftRadius.Sticker),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(fill, shape)
                .border(RaftStroke.Control, edge, shape)
                .padding(RaftStroke.Control),
            contentAlignment = Alignment.Center,
        ) { face() }
        if (badge != null) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = size.badgeOverhang, y = size.badgeOverhang),
            ) { badge() }
        }
    }
}

/**
 * raft-ui `AvatarBadge` drawn as the attention pixel (the web's `AttentionDot`): `attention`
 * pink with the sticker-ink edge, in the corner an avatar of [size] gives its badge, cut out of
 * [cutout] (the surface the avatar sits on). "Something here waits for you": the server
 * switcher's avatar when another server has unread. Place it with [RaftAvatarBadgeBox], named by
 * [contentDescription].
 */
@Composable
fun RaftAvatarAttentionLight(size: RaftAvatarSize, cutout: Color, contentDescription: String? = null) {
    val shape = RoundedCornerShape(RaftRadius.Xs)
    Box(
        Modifier
            .size(size.badgeEdge)
            .raftOuterRing(cutout, size.badgeCutout, RaftRadius.Xs)
            .background(RaftUiPalette.attention, shape)
            .border(size.badgeBorder, RaftUiPalette.stickerInk, shape)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics {
                        this.contentDescription = contentDescription
                        role = Role.Image
                    }
                } else {
                    Modifier
                },
            ),
    )
}

/**
 * raft-ui empty identity (`rf-avatar--empty`): the place a new member would take, at an
 * avatar [size] — a `sticker-radius` square with a 1.5dp dashed `foreground-hint` edge and a
 * `plus` in `foreground-hint`, no fill. Web ChannelOverflowMenu ends its members strip with
 * it ("Add Member"). With [onClick] it is a button named [contentDescription]: press and a
 * mouse / trackpad hover lay `fill-medium` inside (web `hover:bg-fill-medium`); disabled ([enabled] = false) draws the
 * edge in `line-hairline` and the plus in `foreground-disabled`.
 */
@Composable
fun RaftAvatarEmpty(
    size: RaftAvatarSize,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    val colors = RaftTheme.colors
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    // `enabled:hover:bg-fill-medium enabled:active:bg-fill-medium`.
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Medium, enabled = onClick != null && enabled)
    val edge = if (enabled) colors.foregroundHint else colors.lineHairline
    val ink = if (enabled) colors.foregroundHint else colors.foregroundDisabled
    val radius = RaftRadius.Sticker
    val stroke = RaftStroke.Control
    val click =
        if (onClick != null) {
            Modifier.raftPointerHover(source).clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
        } else {
            Modifier
        }
    Box(
        modifier
            .size(size.edge)
            .then(click)
            .semantics { this.contentDescription = contentDescription }
            .raftStateOverlay(overlay, radius)
            .drawBehind {
                val inset = stroke.toPx() / 2f
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
                drawRoundRect(
                    color = edge,
                    topLeft = Offset(inset, inset),
                    size = Size(this.size.width - inset * 2f, this.size.height - inset * 2f),
                    cornerRadius = CornerRadius((radius.toPx() - inset).coerceAtLeast(0f)),
                    style = Stroke(width = stroke.toPx(), pathEffect = dash),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        RaftGlyphIcon(RaftGlyph.Plus, size = size.iconSize + 2.dp, color = ink)
    }
}

/** The corner light: a status pixel with a [cutout]-coloured outline around it. */
@Composable
private fun RaftAvatarPresenceLight(presence: RaftPresence, size: RaftAvatarSize, cutout: Color) {
    val shape = RoundedCornerShape(RaftRadius.Xs)
    Box(
        Modifier
            .size(size.badgeEdge)
            .raftOuterRing(cutout, size.badgeCutout, RaftRadius.Xs)
            .background(presence.color, shape)
            .border(size.badgeBorder, RaftUiPalette.stickerInk, shape)
            .semantics {
                contentDescription = presence.word
                role = Role.Image
            },
    )
}

private val PlaceholderHead = PathParser().parsePathString(
    "M9,16.25c1.407,0,2.716-.407,3.827-1.101-.481-1.67-2.003-2.899-3.827-2.899" +
        "s-3.347,1.229-3.827,2.899c1.112,.694,2.42,1.101,3.827,1.101Z",
).toPath()

/** The dots ringing the placeholder person (raft-ui `AvatarFallbackIcon`, 18x18 grid). */
private val PlaceholderDots =
    listOf(
        1.889f to 10.414f, 2.971f to 4.972f, 2.972f to 13.027f, 1.89f to 7.586f,
        4.973f to 2.972f, 7.586f to 1.889f, 15.029f to 13.028f, 16.111f to 7.586f,
        13.028f to 2.971f, 16.11f to 10.414f, 15.028f to 4.973f, 10.414f to 1.89f,
    )

/** raft-ui's placeholder person, drawn from its 18x18 SVG in `sticker-ink`. */
@Composable
private fun RaftAvatarPlaceholderIcon(modifier: Modifier) {
    val ink = RaftUiPalette.stickerInk
    Canvas(modifier) {
        val unit = size.minDimension / 18f
        scale(unit, unit, pivot = Offset.Zero) {
            val stroke = Stroke(width = 1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawCircle(ink, radius = 2f, center = Offset(9f, 7.75f), style = stroke)
            drawPath(PlaceholderHead, ink, style = stroke)
            PlaceholderDots.forEach { (x, y) -> drawCircle(ink, radius = 0.75f, center = Offset(x, y)) }
        }
    }
}

/**
 * raft-ui 0.61.0 AvatarGroup: an overlapping stack of avatars, each lying 5dp over the one
 * before with nothing between them: no ring of the surface, no gap. Each sticker's own ink
 * edge (and its die-cut edge in dark) parts it from the face beneath, and 5dp clears the
 * 4dp sticker corner, so the seam sits on the straight edge. The faces are opaque, so the
 * stack looks the same on any surface. End with [RaftAvatarGroupCount] for the rest.
 * Give the stack an accessible name with the full count ("5 agents working").
 */
@Composable
fun RaftAvatarGroup(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy((-5).dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * raft-ui AvatarGroupCount: the trailing "+N" chip of a stack at the [size] of the avatars
 * beside it: the avatar frame with the faces' ink edge (and die-cut edge in dark) on
 * `fill-muted`, so it reads as one more sticker in the stack; Space Mono 12 bold tabular
 * in `foreground-muted`.
 */
@Composable
fun RaftAvatarGroupCount(
    text: String,
    size: RaftAvatarSize,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    RaftAvatarFrame(size = size, fill = colors.fillMuted, edge = RaftUiPalette.stickerInk, modifier = modifier) {
        RaftText(
            text = text,
            style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            color = colors.foregroundMuted,
            maxLines = 1,
            softWrap = false,
        )
    }
}
