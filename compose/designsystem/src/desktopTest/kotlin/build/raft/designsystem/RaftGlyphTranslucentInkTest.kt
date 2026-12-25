package build.raft.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftConversationKindGlyph
import build.raft.designsystem.components.RaftConversationKindIcon
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The gray inks are translucent, so an icon whose strokes were drawn one by one showed a dark spot
 * where two of them cross (raft-design #1740). Every glyph takes the ink once: no pixel is darker
 * than one coat of it, and some pixel has the full coat (the strokes are there).
 */
@OptIn(ExperimentalTestApi::class)
class RaftGlyphTranslucentInkTest {
    private val ink = Color.Black.copy(alpha = 0.5f)

    private fun assertOneCoat(name: String, icon: @Composable () -> Unit) =
        runComposeUiTest {
            setContent { Box(Modifier.size(96.dp).background(Color.White).testTag("icon")) { icon() } }
            waitForIdle()
            val pixels = onNodeWithTag("icon").captureToImage().toPixelMap()
            var darkest = 1f
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) darkest = minOf(darkest, pixels[x, y].red)
            assertTrue(darkest in 0.48f..0.52f, "$name: the darkest pixel is $darkest, one coat of the ink on white is 0.5")
        }

    @Test
    fun crossingStrokesOfAGlyphTakeTheInkOnce() =
        listOf(RaftGlyph.X, RaftGlyph.Plus, RaftGlyph.Hash, RaftGlyph.Search, RaftGlyph.Trash2, RaftGlyph.ArrowLeft, RaftGlyph.Private)
            .forEach { glyph -> assertOneCoat(glyph.name) { RaftGlyphIcon(glyph, size = 96.dp, color = ink) } }

    @Test
    fun crossingStrokesOfAConversationIconTakeTheInkOnce() =
        RaftConversationKindGlyph.entries
            .forEach { glyph -> assertOneCoat(glyph.name) { RaftConversationKindIcon(glyph, size = 96.dp, color = ink) } }
}
