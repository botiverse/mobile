package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import build.raft.app.RaftCachedImage
import build.raft.app.thread.ConnectedAppLogoImageState
import build.raft.app.thread.RaftConnectedAppLogo
import build.raft.app.thread.initialConnectedAppLogoImageState
import build.raft.app.thread.reduceConnectedAppLogoImageState
import build.raft.designsystem.components.RaftAvatarSize

/** How an App's place is drawn where Raft draws its own places as single-colour glyphs. */
internal enum class RaftAppPlaceIconPresentation {
    /** The App's `monochromeIconUrl` has loaded: tinted in the item's colour like a built-in glyph. */
    Glyph,

    /**
     * The monochrome icon is still loading: the coloured logo stays drawn (with its own initials
     * while it loads) and the glyph loads above it, so a cold cache never shows an empty box.
     */
    LogoWhileGlyphLoads,

    /** The App's coloured logo ([RaftConnectedAppLogo]): no monochrome icon, or it failed to load. */
    Logo,
}

/**
 * raft-design AppRail "An App's monochrome icon" (#proj-apps:#152, raft-design#1646): the glyph
 * once the App's monochrome icon has loaded; the logo while it loads, when the field is
 * null/blank, or when the image failed, so neither a slow nor a failed load leaves an empty box.
 */
internal fun raftAppPlaceIconPresentation(
    monochromeIconUrl: String?,
    glyphState: ConnectedAppLogoImageState,
): RaftAppPlaceIconPresentation =
    if (monochromeIconUrl.isNullOrBlank() ||
        glyphState == ConnectedAppLogoImageState.None ||
        glyphState == ConnectedAppLogoImageState.Failed
    ) {
        RaftAppPlaceIconPresentation.Logo
    } else if (glyphState == ConnectedAppLogoImageState.Loaded) {
        RaftAppPlaceIconPresentation.Glyph
    } else {
        RaftAppPlaceIconPresentation.LogoWhileGlyphLoads
    }

/**
 * An App's icon in a places list (phone bar / More / Edit navigation bar, the wide-layout rail):
 * its monochrome icon drawn as a glyph in [ink] (`ColorFilter.tint`, the same colour source as the
 * built-in place glyphs, so it follows hover / selected / disabled like them) at [glyphSize], with
 * no plate and no corner radius: the server bakes the padding into the 96×96 image. With no
 * monochrome icon, or once it fails to load, the coloured logo at [logoSize] as before.
 */
@Composable
internal fun RaftAppPlaceIcon(
    name: String,
    logoUrl: String?,
    monochromeIconUrl: String?,
    ink: Color,
    glyphSize: Dp,
    logoSize: RaftAvatarSize,
    modifier: Modifier = Modifier,
) {
    val glyphUrl = monochromeIconUrl?.trim()?.takeIf { it.isNotEmpty() }
    var glyphState by remember(glyphUrl) { mutableStateOf(initialConnectedAppLogoImageState(glyphUrl)) }
    when (raftAppPlaceIconPresentation(glyphUrl, glyphState)) {
        RaftAppPlaceIconPresentation.Logo ->
            RaftConnectedAppLogo(
                name = name,
                logoUrl = logoUrl,
                modifier = modifier,
                size = logoSize,
            )
        RaftAppPlaceIconPresentation.Glyph,
        RaftAppPlaceIconPresentation.LogoWhileGlyphLoads,
        ->
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                // The logo stays underneath until the glyph has loaded; the glyph image keeps its
                // slot (same group, keyed by URL) so finishing the load does not restart it.
                if (glyphState != ConnectedAppLogoImageState.Loaded) {
                    RaftConnectedAppLogo(name = name, logoUrl = logoUrl, size = logoSize)
                }
                key(glyphUrl) {
                    RaftCachedImage(
                        source = glyphUrl,
                        contentDescription = null,
                        modifier = Modifier.size(glyphSize),
                        contentScale = ContentScale.Fit,
                        colorFilter = ColorFilter.tint(ink),
                        onImageStateChange = { state ->
                            glyphState = reduceConnectedAppLogoImageState(glyphUrl, state)
                        },
                    )
                }
            }
    }
}
