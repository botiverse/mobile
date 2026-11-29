package build.raft.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftMaskFadeLength
import build.raft.designsystem.components.raftMaskFadeY
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * [raftMaskFadeY] applies an offscreen `DstIn` vertical alpha mask over [RaftMaskFadeLength] (24dp)
 * at the enabled top and/or bottom edges, revealing whatever background sits underneath.
 */
@OptIn(ExperimentalTestApi::class)
class RaftMaskFadeYTest {
    private val contentColor = Color(0xFFE04020)

    private fun assertColorClose(expected: Color, actual: Color, tolerance: Float, label: String) {
        val dr = abs(expected.red - actual.red)
        val dg = abs(expected.green - actual.green)
        val db = abs(expected.blue - actual.blue)
        assertTrue(
            dr <= tolerance && dg <= tolerance && db <= tolerance,
            "$label: expected $expected (tol=$tolerance), got $actual",
        )
    }

    private fun verifyBottomFadeAgainstBackground(hostColor: Color) =
        runComposeUiTest {
            var density = Density(1f)
            setContent {
                density = LocalDensity.current
                Box(Modifier.size(80.dp, 120.dp).background(hostColor).testTag("host")) {
                    Box(Modifier.fillMaxSize().raftMaskFadeY(top = false, bottom = true).background(contentColor))
                }
            }
            waitForIdle()
            val pixels = onNodeWithTag("host").captureToImage().toPixelMap()
            val x = pixels.width / 2
            val fadePx = with(density) { RaftMaskFadeLength.toPx() }
            val aboveFadeY = (pixels.height - fadePx - with(density) { 2.dp.toPx() }).roundToInt()
            val midFadeY = (pixels.height - fadePx / 2f).roundToInt()

            assertColorClose(contentColor, pixels[x, 0], 0.02f, "top edge must stay opaque")
            assertColorClose(contentColor, pixels[x, pixels.height / 2], 0.02f, "middle must stay opaque")
            assertColorClose(contentColor, pixels[x, aboveFadeY], 0.02f, "above 24dp fade must stay opaque")

            val midPixel = pixels[x, midFadeY]
            val expectedMidRed = (contentColor.red + hostColor.red) / 2f
            assertTrue(
                abs(midPixel.red - expectedMidRed) < 0.12f,
                "midpoint of 24dp bottom fade should blend content and host ($hostColor), got $midPixel",
            )
            assertColorClose(hostColor, pixels[x, pixels.height - 1], 0.08f, "bottom edge must reveal host background ($hostColor)")
        }

    @Test
    fun bottomFadeRevealsLightAndDarkBackgroundsWithoutTouchingTop() {
        verifyBottomFadeAgainstBackground(Color.White)
        verifyBottomFadeAgainstBackground(Color(0xFF121212))
    }

    @Test
    fun topAndBottomFlagsControlEachEdgeIndependently() =
        runComposeUiTest {
            val hostColor = Color.White
            setContent {
                Box(Modifier.size(80.dp, 120.dp).background(hostColor).testTag("both")) {
                    Box(Modifier.fillMaxSize().raftMaskFadeY(top = true, bottom = true).background(contentColor))
                }
            }
            waitForIdle()
            val bothPixels = onNodeWithTag("both").captureToImage().toPixelMap()
            val x = bothPixels.width / 2
            assertColorClose(hostColor, bothPixels[x, 0], 0.08f, "top edge fades when top=true")
            assertColorClose(contentColor, bothPixels[x, bothPixels.height / 2], 0.02f, "center stays opaque")
            assertColorClose(hostColor, bothPixels[x, bothPixels.height - 1], 0.08f, "bottom edge fades when bottom=true")
        }

    @Test
    fun disabledEdgesLeaveContentUntouched() =
        runComposeUiTest {
            setContent {
                Box(Modifier.size(80.dp, 120.dp).background(Color.White).testTag("none")) {
                    Box(Modifier.fillMaxSize().raftMaskFadeY(top = false, bottom = false).background(contentColor))
                }
            }
            waitForIdle()
            val pixels = onNodeWithTag("none").captureToImage().toPixelMap()
            val x = pixels.width / 2
            assertColorClose(contentColor, pixels[x, 0], 0.02f, "top edge untouched")
            assertColorClose(contentColor, pixels[x, pixels.height / 2], 0.02f, "center untouched")
            assertColorClose(contentColor, pixels[x, pixels.height - 1], 0.02f, "bottom edge untouched")
        }

    @Test
    fun shortBoxClampsFadeLengthCleanly() {
        verifyShortBox(height = 20.dp, top = false, bottom = true)
        verifyShortBox(height = 20.dp, top = true, bottom = true)
    }

    private fun verifyShortBox(height: Dp, top: Boolean, bottom: Boolean) =
        runComposeUiTest {
            val hostColor = Color.White
            setContent {
                Box(Modifier.size(80.dp, height).background(hostColor).testTag("short")) {
                    Box(Modifier.fillMaxSize().raftMaskFadeY(top = top, bottom = bottom).background(contentColor))
                }
            }
            waitForIdle()
            val pixels = onNodeWithTag("short").captureToImage().toPixelMap()
            val x = pixels.width / 2
            if (top) {
                assertColorClose(hostColor, pixels[x, 0], 0.12f, "clamped top edge fades")
            } else {
                assertColorClose(contentColor, pixels[x, 0], 0.02f, "top edge untouched when top=false")
            }
            if (bottom) {
                assertColorClose(hostColor, pixels[x, pixels.height - 1], 0.12f, "clamped bottom edge fades")
            }
        }
}
