package build.raft.app

import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A server's initial sits in the middle of its tile at every tile size and font size. The top bar's
 * 19dp tiles drew it low once the font was larger than default (dm:@artin:#238).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h360dp-xxhdpi")
class ServerTileLetterCenteringUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun smallTopBarTileAtDefaultFontSize() = assertCentered(tileDp = 19, fontScale = 1f)

    @Test
    fun smallTopBarTileAtLargerFontSize() = assertCentered(tileDp = 19, fontScale = 1.15f)

    @Test
    fun smallTopBarTileAtLargestFontSize() = assertCentered(tileDp = 19, fontScale = 1.3f)

    @Test
    fun workspaceButtonTileAtLargerFontSize() = assertCentered(tileDp = 27, fontScale = 1.15f)

    private fun assertCentered(tileDp: Int, fontScale: Float) = runRobolectricComposeUiTest {
        val server = RaftServerSwitcherItem(id = "s1", name = "Raft", slug = "raft", activityUnreadCount = 0L)
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalDensity provides Density(TEST_DENSITY, fontScale)) {
                    Box(Modifier.size(tileDp.dp).testTag("tile")) { ServerSwitcherAvatarTile(server, size = tileDp.dp) }
                }
            }
        }
        waitForIdle()
        val bitmap = onNodeWithTag("tile").captureToImage().asAndroidBitmap()
        val letterRows =
            (0 until bitmap.height).filter { y ->
                (0 until bitmap.width).any { x ->
                    val pixel = bitmap.getPixel(x, y)
                    Color.red(pixel) > 200 && Color.green(pixel) > 150 && Color.blue(pixel) < 110
                }
            }
        assertTrue(letterRows.isNotEmpty(), "no initial drawn")
        val offsetDp = ((letterRows.first() + letterRows.last()) / 2f - (bitmap.height - 1) / 2f) / TEST_DENSITY
        assertTrue(abs(offsetDp) <= 0.75f, "initial is ${offsetDp}dp off the middle ($tileDp dp tile, font x$fontScale)")
    }

    private companion object {
        const val TEST_DENSITY = 3f
    }
}
