package build.raft.app

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies Web `AgentAvatar` (`packages/web/src/components/agent/PixelAvatar.tsx`) parity for
 * personal assistants (`pixel:ottie`): renders the waving otter artwork (`assistant_otter_wave`)
 * instead of the 8×8 fallback pixel sprite, while never showing otter art on [RaftAvatarKind.Human].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h360dp-xxhdpi")
class RaftAssistantAvatarUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun pixelOttieRendersWaveOtterArtInsteadOfFallbackSprite() = runRobolectricComposeUiTest {
        setContent {
            RaftDesignSystemTheme {
                Box(Modifier.size(48.dp).testTag("ottie-agent")) {
                    RaftAppAvatar(
                        kind = RaftAvatarKind.Agent,
                        avatarWireValue = AssistantOttieAvatarWireValue,
                        label = "Ottie",
                        avatarSize = 48.dp,
                    )
                }
            }
        }
        waitForIdle()
        val ottieBitmap = onNodeWithTag("ottie-agent").captureToImage().asAndroidBitmap()
        // `assistant_otter_wave.webp` fills the frame with warm golden-amber fur pixels; the 8×8
        // fallback `ottie` pixel sprite uses only pale-water (#DDEFF2), brown (#B07A4E), white,
        // and ink, with zero golden-amber pixels.
        val goldenFurPixels = countGoldenOtterPixels(ottieBitmap)
        assertTrue(
            goldenFurPixels > 50,
            "Expected pixel:ottie to render assistant_otter_wave golden otter art, found only $goldenFurPixels golden pixels"
        )
    }

    @Test
    fun humanKindDoesNotRenderOttieArtForPixelOttieWireValue() = runRobolectricComposeUiTest {
        setContent {
            RaftDesignSystemTheme {
                Box(Modifier.size(48.dp).testTag("ottie-human")) {
                    RaftAppAvatar(
                        kind = RaftAvatarKind.Human,
                        avatarWireValue = AssistantOttieAvatarWireValue,
                        label = "Artea",
                        avatarSize = 48.dp,
                    )
                }
            }
        }
        waitForIdle()
        val humanBitmap = onNodeWithTag("ottie-human").captureToImage().asAndroidBitmap()
        val goldenFurPixels = countGoldenOtterPixels(humanBitmap)
        assertTrue(
            goldenFurPixels == 0,
            "Expected Human avatar kind to ignore pixel:ottie and draw placeholder, found $goldenFurPixels golden pixels"
        )
    }

    private fun countGoldenOtterPixels(bitmap: Bitmap): Int {
        var count = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val r = AndroidColor.red(pixel)
                val g = AndroidColor.green(pixel)
                val b = AndroidColor.blue(pixel)
                // Warm golden-yellow otter fur in `assistant_otter_wave.webp` (high R, medium-high G, low B).
                if (r >= 220 && g in 160..225 && b <= 120) {
                    count += 1
                }
            }
        }
        return count
    }
}
