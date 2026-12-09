package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
    /** The App's `monochromeIconUrl`, tinted in the item's colour like a built-in glyph. */
    Glyph,

    /** The App's coloured logo ([RaftConnectedAppLogo]): no monochrome icon, or it failed to load. */
    Logo,
}

/**
 * raft-design AppRail "An App's monochrome icon" (#proj-apps:#152, raft-design#1646): the glyph
 * while the App has a monochrome icon that has not failed; the logo when the field is null/blank
 * or the image failed, so a failed load never leaves an empty box.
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
    } else {
        RaftAppPlaceIconPresentation.Glyph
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
        RaftAppPlaceIconPresentation.Glyph ->
            Box(modifier = modifier.size(glyphSize), contentAlignment = Alignment.Center) {
                key(glyphUrl) {
                    RaftCachedImage(
                        source = glyphUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        colorFilter = ColorFilter.tint(ink),
                        onImageStateChange = { state ->
                            glyphState = reduceConnectedAppLogoImageState(glyphUrl, state)
                        },
                    )
                }
            }
        RaftAppPlaceIconPresentation.Logo ->
            RaftConnectedAppLogo(
                name = name,
                logoUrl = logoUrl,
                modifier = modifier,
                size = logoSize,
            )
    }
}
