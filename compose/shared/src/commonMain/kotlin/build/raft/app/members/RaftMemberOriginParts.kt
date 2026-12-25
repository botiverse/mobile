package build.raft.app.members

import build.raft.app.resources.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.RaftAvatarHttpImage
import build.raft.app.data.RaftAvatarCacheSubject
import build.raft.app.fill
import build.raft.app.model.MemberServerRef
import build.raft.designsystem.components.RaftAvatarOriginBox
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette

/*
 * Member labels (#wg-rbac:#46, web botiverse/slock #14535 `components/member/MemberLabelParts.tsx`):
 * the marks of someone from another server, with the app's data in them:
 *
 * - [RaftAvatarWithOriginCorner]: another server's tile on an avatar's top-left corner (the
 *   bottom-right stays the presence light or the delegated face), in the message author row,
 *   the channel member list and the @ list; drawn by the design system's [RaftAvatarOriginBox];
 * - [RaftProfilePreviewExternalRibbon]: the band across the top of the profile card with the
 *   person's servers and "External".
 *
 * Where someone is from is [build.raft.app.data.memberOrigin]; the servers passed here are its
 * `servers` (the viewed server left out), empty for anyone of the viewed server.
 */

/**
 * Fallback server logos (id → `avatarUrl`) for origin badges: the viewer's own joined servers
 * overlaid with the active external channel's `jointServers[].serverAvatarUrl` (slock #15809/#15817).
 * A member row's own `servers[].avatarUrl` ([MemberServerRef.avatarUrl]) takes precedence in
 * [raftOriginServerLogo]; anything absent still falls back to an initial tile or plain dot.
 */
internal val LocalRaftViewerServerLogos = compositionLocalOf<Map<String, String>> { emptyMap() }

/**
 * Connected servers (`jointServers[]`) of the active external channel (or parent channel for a
 * reply thread / task conversation), used to resolve bare-`serverId` external members in `@`
 * mention suggestions alongside [LocalRaftViewerServerLogos] (slock #15817).
 */
internal val LocalRaftChannelJointServers = compositionLocalOf<List<MemberServerRef>> { emptyList() }

/** [LocalRaftViewerServerLogos]'s value from the session's servers. */
internal fun raftViewerServerLogos(servers: List<Pair<String, String?>>): Map<String, String> =
    buildMap {
        for ((id, avatarUrl) in servers) {
            val cleanId = id.trim().takeIf { it.isNotEmpty() } ?: continue
            val url = avatarUrl?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            put(cleanId, url)
        }
    }

/**
 * [LocalRaftViewerServerLogos]'s value combining the viewer's joined servers with an external
 * channel's `jointServers[]` (slock #15809/#15817). A channel-sent logo wins over the viewer's
 * cached copy; a missing/null channel logo still falls back to the viewer's joined server logo.
 */
internal fun raftOriginServerLogos(
    viewerServers: List<Pair<String, String?>>,
    channelJointServers: List<MemberServerRef> = emptyList(),
): Map<String, String> =
    buildMap {
        putAll(raftViewerServerLogos(viewerServers))
        for (server in channelJointServers) {
            val cleanId = server.id.trim().takeIf { it.isNotEmpty() } ?: continue
            val url = server.avatarUrl?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            put(cleanId, url)
        }
    }

/**
 * The logo to draw on a server's origin mark (web `originServerLogo`, slock #15817): the one the
 * server sent with the person ([MemberServerRef.avatarUrl]), else [fallbackServerLogos] (the active
 * external channel's `jointServers[].serverAvatarUrl` and the viewer's joined servers), else null.
 */
internal fun raftOriginServerLogo(
    server: MemberServerRef?,
    fallbackServerLogos: Map<String, String>,
): String? {
    if (server == null) return null
    server.avatarUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val id = server.id.trim().takeIf { it.isNotEmpty() } ?: return null
    return fallbackServerLogos[id]?.trim()?.takeIf { it.isNotEmpty() }
}

/** "Acme Corp, Lumen Labs": every server's name (web `originServerNames`). */
internal fun raftOriginServerNames(servers: List<MemberServerRef>): String =
    servers.map { it.originLabel() }.filter { it.isNotEmpty() }.joinToString(", ")

internal fun MemberServerRef.originLabel(): String = name.trim().ifBlank { slug.trim() }

/** A server tile's letter: the first of its name (web AvatarSlot `serverInitial`). */
internal fun MemberServerRef.originInitial(): String = originLabel().take(1).uppercase()

internal const val RaftAvatarOriginCornerTestTag = "avatar-origin-corner"
internal const val RaftProfilePreviewExternalRibbonTestTag = "profile-card-external-ribbon"

/**
 * [avatar] (a [size] avatar) with the first of [servers]' mark on its top-left corner
 * ([RaftAvatarOriginBox]), or [avatar] alone when [servers] is empty (someone of the viewed server,
 * or an external member whose server was not named). The mark is decoration, hidden from
 * accessibility services, unless [contentDescription] is given (the author row's "From Acme Corp").
 */
@Composable
internal fun RaftAvatarWithOriginCorner(
    servers: List<MemberServerRef>,
    size: RaftAvatarSize,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    avatar: @Composable () -> Unit,
) {
    val first = servers.firstOrNull()
    if (first == null) {
        Box(modifier) { avatar() }
        return
    }
    val logo = raftOriginServerLogo(first, LocalRaftViewerServerLogos.current)
    val logoFace: (@Composable (@Composable () -> Unit) -> Unit)? =
        if (logo == null) {
            null
        } else {
            { fallback ->
                RaftAvatarHttpImage(
                    source = logo,
                    modifier = Modifier.fillMaxSize(),
                    cacheSubject = RaftAvatarCacheSubject.Server(first.id),
                    cacheServerId = first.id,
                    serverDiagnosticsId = first.id,
                    fallback = fallback,
                    placeholder = {},
                )
            }
        }
    RaftAvatarOriginBox(
        size = size,
        initial = first.originInitial(),
        modifier = modifier,
        markModifier =
            Modifier
                .testTag(RaftAvatarOriginCornerTestTag)
                .clearAndSetSemantics { if (contentDescription != null) this.contentDescription = contentDescription },
        logo = logoFace,
    ) { avatar() }
}

/**
 * A server's own tile (web AvatarSlot `type="server"`, raft-ui Avatar `server`): `sticker-ink`
 * under the server's logo when the viewer has it ([LocalRaftViewerServerLogos]), else its initial
 * in `brand`; the 1.5dp die-cut `sticker-edge` ring outside.
 */
@Composable
internal fun RaftServerOriginTile(server: MemberServerRef, edge: Dp, initialSize: TextUnit) {
    val logo = raftOriginServerLogo(server, LocalRaftViewerServerLogos.current)
    val stickerEdge = RaftTheme.colors.stickerEdge
    val shape = RoundedCornerShape(RaftRadius.Sticker)
    val initial: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            RaftText(
                text = server.originInitial(),
                style =
                    RaftTheme.typography.caption.copy(
                        fontSize = initialSize,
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
    Box(
        Modifier
            .size(edge)
            .originOuterRing(stickerEdge)
            .background(RaftUiPalette.stickerInk, shape)
            .clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        if (logo == null) {
            initial()
        } else {
            RaftAvatarHttpImage(
                source = logo,
                modifier = Modifier.fillMaxSize(),
                cacheSubject = RaftAvatarCacheSubject.Server(server.id),
                cacheServerId = server.id,
                serverDiagnosticsId = server.id,
                fallback = initial,
                placeholder = {},
            )
        }
    }
}

/** `shadow-[0_0_0_1.5px_var(--sticker-edge)]`: a 1.5dp ring outside the box; transparent in light. */
private fun Modifier.originOuterRing(color: Color): Modifier =
    if (color.alpha == 0f) {
        this
    } else {
        drawBehind {
            val width = RaftStroke.Control.toPx()
            val inset = width / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(-inset, -inset),
                size = Size(size.width + width, size.height + width),
                cornerRadius = CornerRadius(RaftRadius.Sticker.toPx() + inset),
                style = Stroke(width),
            )
        }
    }

/**
 * The profile card's mark of someone from another server (web `ExternalOriginRibbon`): a 28dp
 * `info-soft` band across the card's top, 16dp in from its sides, with every server's 14dp tile and
 * their names (`·` between, truncated) in caption medium `foreground`, and "External" at its end
 * in `foreground-muted`. Read out as one sentence, "External: Acme Corp, Lumen Labs". Nothing for
 * someone of the viewed server.
 */
@Composable
internal fun RaftProfilePreviewExternalRibbon(external: Boolean, servers: List<MemberServerRef>, modifier: Modifier = Modifier) {
    if (!external) return
    val colors = RaftTheme.colors
    val style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.Medium)
    val externalLabel = stringResource(Res.string.profile_preview_external)
    val names = raftOriginServerNames(servers)
    val spoken = if (names.isNotEmpty()) stringResource(Res.string.profile_preview_external_from, names) else externalLabel
    Row(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .background(colors.infoSoft)
            .padding(horizontal = 16.dp)
            .testTag(RaftProfilePreviewExternalRibbonTestTag)
            .clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            servers.forEach { server -> RaftServerOriginTile(server, 14.dp, 8.sp) }
            RaftText(
                text = servers.map { it.originLabel() }.filter { it.isNotEmpty() }.joinToString(" · "),
                modifier = Modifier.weight(1f, fill = false),
                style = style,
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        RaftText(text = externalLabel, style = style, color = colors.foregroundMuted, maxLines = 1)
    }
}
