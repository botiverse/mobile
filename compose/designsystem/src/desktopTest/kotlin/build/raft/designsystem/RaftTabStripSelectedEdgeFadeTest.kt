package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftTab
import build.raft.designsystem.components.RaftTabStrip
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiPalette
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A selected tab revealed inside an overflowing [RaftTabStrip] must sit completely clear of the
 * 24dp edge fade, both when more tabs follow (middle tab) and when it is the last tab (including
 * at non-integer display densities where `localPositionOf().x` can truncate a pixel short of max).
 */
@OptIn(ExperimentalTestApi::class)
class RaftTabStripSelectedEdgeFadeTest {
    private val tabs = listOf("Profile", "Activity", "Usage", "Chat", "Reminders", "Workspace", "Apps")

    private fun assertRightEdgeUnfaded(
        appearance: RaftAppearance,
        systemDark: Boolean,
        scaleDensity: Float,
        initialIndex: Int,
        targetIndex: Int,
    ) = runComposeUiTest {
        var selected by mutableStateOf(initialIndex)
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(scaleDensity)) {
                RaftTheme(appearance = appearance, systemDark = systemDark) {
                    Box(Modifier.width(320.dp)) {
                        RaftTabStrip {
                            tabs.forEachIndexed { index, label ->
                                RaftTab(label, selected = index == selected, onClick = { selected = index })
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        if (targetIndex != initialIndex) {
            selected = targetIndex
            waitForIdle()
        }
        val label = tabs[targetIndex]
        val bounds = onNodeWithText(label).fetchSemanticsNode().boundsInRoot
        val image = onRoot().captureToImage().toPixelMap()
        // Inside the 1.5dp right border and right of the label (12dp horizontal padding inside the border).
        val sampleX = (bounds.right - 4f * scaleDensity).toInt().coerceIn(0, image.width - 1)
        val sampleY = bounds.center.y.toInt().coerceIn(0, image.height - 1)
        val pixel = image[sampleX, sampleY]
        val expected = RaftUiPalette.selected
        val maxDiff = maxOf(abs(pixel.red - expected.red), abs(pixel.green - expected.green), abs(pixel.blue - expected.blue))
        assertTrue(
            maxDiff < 0.02f,
            "Selected tab '$label' ($appearance, density=$scaleDensity) right edge was faded at ($sampleX,$sampleY): " +
                "got (${pixel.red}, ${pixel.green}, ${pixel.blue}), expected (${expected.red}, ${expected.green}, ${expected.blue})",
        )
    }

    @Test
    fun middleSelectedTabClearsRightEdgeFadeInLightAndDark() {
        assertRightEdgeUnfaded(RaftAppearance.Light, systemDark = false, scaleDensity = 1f, initialIndex = 0, targetIndex = 4)
        assertRightEdgeUnfaded(RaftAppearance.Dark, systemDark = true, scaleDensity = 1f, initialIndex = 0, targetIndex = 4)
    }

    @Test
    fun lastSelectedTabClearsRightEdgeFadeIncludingFractionalDensity() {
        assertRightEdgeUnfaded(RaftAppearance.Light, systemDark = false, scaleDensity = 1f, initialIndex = 0, targetIndex = 6)
        assertRightEdgeUnfaded(RaftAppearance.Light, systemDark = false, scaleDensity = 2.625f, initialIndex = 6, targetIndex = 6)
        assertRightEdgeUnfaded(RaftAppearance.Dark, systemDark = true, scaleDensity = 2.625f, initialIndex = 0, targetIndex = 6)
    }

    @Test
    fun scrollingBackToMiddleTabClearsLeftEdgeFade() =
        runComposeUiTest {
            var selected by mutableStateOf(6)
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    Box(Modifier.width(320.dp)) {
                        RaftTabStrip {
                            tabs.forEachIndexed { index, label ->
                                RaftTab(label, selected = index == selected, onClick = { selected = index })
                            }
                        }
                    }
                }
            }
            waitForIdle()
            selected = 2
            waitForIdle()
            val bounds = onNodeWithText(tabs[2]).fetchSemanticsNode().boundsInRoot
            val image = onRoot().captureToImage().toPixelMap()
            val sampleX = (bounds.left + 4f * density.density).toInt().coerceIn(0, image.width - 1)
            val sampleY = bounds.center.y.toInt().coerceIn(0, image.height - 1)
            val pixel = image[sampleX, sampleY]
            val expected = RaftUiPalette.selected
            val maxDiff = maxOf(abs(pixel.red - expected.red), abs(pixel.green - expected.green), abs(pixel.blue - expected.blue))
            assertTrue(
                maxDiff < 0.02f,
                "Selected tab '${tabs[2]}' left edge was faded at ($sampleX,$sampleY): " +
                    "got (${pixel.red}, ${pixel.green}, ${pixel.blue}), expected (${expected.red}, ${expected.green}, ${expected.blue})",
            )
        }
}
