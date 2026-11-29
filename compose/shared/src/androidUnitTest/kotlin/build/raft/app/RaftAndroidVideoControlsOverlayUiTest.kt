package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.PlayState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class RaftAndroidVideoControlsOverlayUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class RecordingVideoActions : RaftAndroidVideoActions {
        var togglePlayCount = 0

        override fun togglePlayOrReplay() {
            togglePlayCount += 1
        }

        override fun seekToUserTime(targetMs: Long) = Unit

        override fun seekRelative(deltaMs: Long) = Unit

        override fun toggleMuted() = Unit

        override fun cycleRate() = Unit

        override fun enterFullscreen() = Unit

        override fun exitFullscreen() = Unit

        override fun retryAfterError() = Unit
    }

    private fun readyPausedState(): RaftAndroidVideoUiState =
        RaftAndroidVideoUiState().apply {
            playState = PlayState.PAUSED
            hasFirstFrame = true
            durationMs = 16_000L
            positionMs = 0L
        }

    private fun assertInlineCardPlacement(
        width: Dp,
        height: Dp,
        expectExactCenter: Boolean,
    ) = runRobolectricComposeUiTest {
        val state = readyPausedState()
        val actions = RecordingVideoActions()
        var density = Density(1f)

        setContent {
            density = LocalDensity.current
            Box(modifier = Modifier.size(width = width, height = height).testTag("video-container")) {
                RaftAndroidVideoControlsOverlay(
                    state = state,
                    actions = actions,
                    fullscreen = false,
                    audioOnly = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitForIdle()

        val containerBounds = onNodeWithTag("video-container").fetchSemanticsNode().boundsInRoot
        val buttonBounds = onNodeWithTag(RaftAndroidVideoCenterButtonTestTag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val scrubBounds = onNodeWithTag(RaftAndroidVideoScrubBarTestTag).fetchSemanticsNode().boundsInRoot

        val expectedButtonPx = with(density) { 48.dp.toPx() }
        assertTrue(
            abs(buttonBounds.height - expectedButtonPx) <= 1.5f,
            "center button clickable/semantics height should stay 48dp (${expectedButtonPx}px), got ${buttonBounds.height}px",
        )
        assertTrue(
            abs(buttonBounds.width - expectedButtonPx) <= 1.5f,
            "center button width should stay 48dp (${expectedButtonPx}px), got ${buttonBounds.width}px",
        )
        assertTrue(
            buttonBounds.top >= containerBounds.top - 0.5f,
            "center button top (${buttonBounds.top}) must not clip above container top (${containerBounds.top})",
        )
        assertTrue(
            buttonBounds.bottom <= scrubBounds.top + 1.5f,
            "center button bottom (${buttonBounds.bottom}) must stay clear of scrub bar top (${scrubBounds.top})",
        )

        val containerCenterY = (containerBounds.top + containerBounds.bottom) / 2f
        val buttonCenterY = (buttonBounds.top + buttonBounds.bottom) / 2f
        if (expectExactCenter) {
            assertTrue(
                abs(buttonCenterY - containerCenterY) <= 1.5f,
                "inline ${width}x${height} center button should be vertically centered (buttonCenterY=$buttonCenterY, containerCenterY=$containerCenterY)",
            )
        }
    }

    @Test
    fun maxInlineCardCentersPlayButtonVerticallyWithoutExpandingHitBox() =
        assertInlineCardPlacement(width = 360.dp, height = 202.dp, expectExactCenter = true)

    @Test
    fun phoneInlineCardCentersPlayButtonVerticallyWithoutExpandingHitBox() =
        assertInlineCardPlacement(width = 338.dp, height = 190.dp, expectExactCenter = true)

    @Test
    fun compactInlineCardStaysClearOfBottomBar() =
        assertInlineCardPlacement(width = 320.dp, height = 180.dp, expectExactCenter = false)

    @Test
    fun ultraShortPanoramicInlineCardStaysClearOfBottomBar() =
        assertInlineCardPlacement(width = 360.dp, height = 120.dp, expectExactCenter = false)

    @Test
    fun fullscreenCentersPlayButtonAt56dp() = runRobolectricComposeUiTest {
        val state = readyPausedState()
        val actions = RecordingVideoActions()
        var density = Density(1f)

        setContent {
            density = LocalDensity.current
            Box(modifier = Modifier.size(width = 390.dp, height = 700.dp).testTag("video-container")) {
                RaftAndroidVideoControlsOverlay(
                    state = state,
                    actions = actions,
                    fullscreen = true,
                    audioOnly = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitForIdle()

        val containerBounds = onNodeWithTag("video-container").fetchSemanticsNode().boundsInRoot
        val buttonBounds = onNodeWithTag(RaftAndroidVideoCenterButtonTestTag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val expectedButtonPx = with(density) { 56.dp.toPx() }
        val containerCenterY = (containerBounds.top + containerBounds.bottom) / 2f
        val buttonCenterY = (buttonBounds.top + buttonBounds.bottom) / 2f

        assertTrue(abs(buttonBounds.height - expectedButtonPx) <= 1.5f)
        assertTrue(abs(buttonCenterY - containerCenterY) <= 1.5f)
    }

    @Test
    fun tapsAboveCenterButtonReachVideoSurfaceInsteadOfTriggeringPlay() = runRobolectricComposeUiTest {
        val state = readyPausedState()
        val actions = RecordingVideoActions()
        var density = Density(1f)

        setContent {
            density = LocalDensity.current
            Box(modifier = Modifier.size(width = 360.dp, height = 202.dp).testTag("video-container")) {
                RaftAndroidVideoControlsOverlay(
                    state = state,
                    actions = actions,
                    fullscreen = false,
                    audioOnly = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitForIdle()

        // Tap near the top-center of the video card (well above the centered 48dp Play button).
        // Must pass through to the video gesture surface (toggling controls off), not trigger Play.
        val tapY = with(density) { 16.dp.toPx() }
        onNodeWithTag("video-container").performTouchInput {
            click(Offset(width / 2f, tapY))
        }
        mainClock.advanceTimeBy(500L)
        waitForIdle()

        assertEquals(0, actions.togglePlayCount, "tapping above the center button must not invoke togglePlayOrReplay")
        onNodeWithTag(RaftAndroidVideoCenterButtonTestTag).assertDoesNotExist()

        // Tap surface again to bring controls back, then click the center Play button directly.
        onNodeWithTag("video-container").performTouchInput {
            click(Offset(width / 2f, tapY))
        }
        mainClock.advanceTimeBy(500L)
        waitForIdle()

        onNodeWithTag(RaftAndroidVideoCenterButtonTestTag).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, actions.togglePlayCount)
    }
}
