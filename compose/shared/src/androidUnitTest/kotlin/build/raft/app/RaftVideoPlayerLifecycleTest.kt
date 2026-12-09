package build.raft.app

import android.content.pm.ActivityInfo
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RaftVideoPlayerLifecycleTest {
    @Test
    fun playbackPausesOnlyWhenTheHostGoesToTheBackground() {
        val pausing = Lifecycle.Event.values().filter(::raftVideoPausesOnLifecycleEvent)
        assertEquals(listOf(Lifecycle.Event.ON_STOP), pausing)
    }

    @Test
    fun fullscreenOrientationFollowsVideoAspectRatio() {
        // Portrait phone screen recording (9:16) stays portrait instead of forcing landscape.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
            raftAndroidVideoFullscreenOrientation(width = 1080, height = 1920),
        )
        // Landscape video (16:9) rotates to sensor landscape.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            raftAndroidVideoFullscreenOrientation(width = 1920, height = 1080),
        )
        // Square or unknown dimensions do not force a rotation.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            raftAndroidVideoFullscreenOrientation(width = 1080, height = 1080),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            raftAndroidVideoFullscreenOrientation(width = 0, height = 0),
        )
        // Anamorphic pixel ratio flips effective display orientation when display width > height.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            raftAndroidVideoFullscreenOrientation(width = 720, height = 1080, pixelWidthHeightRatio = 2f),
        )
    }

    @Test
    fun scrubFractionAndTargetClampCleanlyAcrossTrackInsets() {
        assertEquals(0f, raftAndroidVideoScrubFraction(xPx = 0f, widthPx = 220f, insetPx = 10f))
        assertEquals(0f, raftAndroidVideoScrubFraction(xPx = 10f, widthPx = 220f, insetPx = 10f))
        assertEquals(0.5f, raftAndroidVideoScrubFraction(xPx = 110f, widthPx = 220f, insetPx = 10f))
        assertEquals(1f, raftAndroidVideoScrubFraction(xPx = 210f, widthPx = 220f, insetPx = 10f))
        assertEquals(1f, raftAndroidVideoScrubFraction(xPx = 300f, widthPx = 220f, insetPx = 10f))
        assertEquals(0f, raftAndroidVideoScrubFraction(xPx = 50f, widthPx = 10f, insetPx = 10f))
        assertEquals(0f, raftAndroidVideoScrubFraction(xPx = Float.NaN, widthPx = 220f, insetPx = 10f))

        assertEquals(0L, raftAndroidVideoScrubTargetMs(fraction = -0.2f, durationMs = 60_000L))
        assertEquals(30_000L, raftAndroidVideoScrubTargetMs(fraction = 0.5f, durationMs = 60_000L))
        assertEquals(60_000L, raftAndroidVideoScrubTargetMs(fraction = 1.5f, durationMs = 60_000L))
        assertEquals(0L, raftAndroidVideoScrubTargetMs(fraction = 0.5f, durationMs = 0L))
        assertEquals(0L, raftAndroidVideoScrubTargetMs(fraction = Float.NaN, durationMs = 60_000L))
    }

    @Test
    fun horizontalSurfaceDragUsesFullDurationForShortClipsAndCapsLongVideos() {
        // Short 20s clip: half-width swipe right advances 10s.
        assertEquals(
            15_000L,
            raftAndroidVideoHorizontalDragTargetMs(
                startPositionMs = 5_000L,
                dragDeltaPx = 200f,
                surfaceWidthPx = 400f,
                durationMs = 20_000L,
            ),
        )
        // Long 30m video: full-width sweep caps at 90s so half-width moves 45s.
        assertEquals(
            145_000L,
            raftAndroidVideoHorizontalDragTargetMs(
                startPositionMs = 100_000L,
                dragDeltaPx = 200f,
                surfaceWidthPx = 400f,
                durationMs = 1_800_000L,
            ),
        )
        // Never underflows 0 or overflows duration.
        assertEquals(
            0L,
            raftAndroidVideoHorizontalDragTargetMs(
                startPositionMs = 4_000L,
                dragDeltaPx = -400f,
                surfaceWidthPx = 400f,
                durationMs = 20_000L,
            ),
        )
    }

    @Test
    fun horizontalSurfaceDragArbitrationYieldsVerticalScrollsToMessageList() {
        val slop = 24f
        assertTrue(raftAndroidVideoHorizontalDragShouldClaim(dx = 40f, dy = 10f, touchSlopPx = slop))
        assertTrue(raftAndroidVideoHorizontalDragShouldClaim(dx = -40f, dy = 20f, touchSlopPx = slop))
        assertFalse(raftAndroidVideoHorizontalDragShouldClaim(dx = 20f, dy = 0f, touchSlopPx = slop))
        assertFalse(raftAndroidVideoHorizontalDragShouldClaim(dx = 40f, dy = 35f, touchSlopPx = slop))

        assertTrue(raftAndroidVideoHorizontalDragShouldRelease(dx = 10f, dy = 30f, touchSlopPx = slop))
        assertTrue(raftAndroidVideoHorizontalDragShouldRelease(dx = 30f, dy = 30f, touchSlopPx = slop))
        assertFalse(raftAndroidVideoHorizontalDragShouldRelease(dx = 40f, dy = 10f, touchSlopPx = slop))
    }

    @Test
    fun doubleTapZonesAndRelativeSeekAccumulationBehavePredictably() {
        assertEquals(RaftAndroidVideoTapZone.Rewind, raftAndroidVideoDoubleTapZone(xPx = 50f, widthPx = 300f))
        assertEquals(RaftAndroidVideoTapZone.Center, raftAndroidVideoDoubleTapZone(xPx = 150f, widthPx = 300f))
        assertEquals(RaftAndroidVideoTapZone.Forward, raftAndroidVideoDoubleTapZone(xPx = 250f, widthPx = 300f))

        assertEquals(20_000L, raftAndroidVideoAccumulateDoubleTapDelta(10_000L, 10_000L))
        assertEquals(-20_000L, raftAndroidVideoAccumulateDoubleTapDelta(-10_000L, -10_000L))
        assertEquals(-10_000L, raftAndroidVideoAccumulateDoubleTapDelta(20_000L, -10_000L))

        assertEquals(0L, raftAndroidVideoResolveRelativeSeekTarget(basePositionMs = 4_000L, deltaMs = -10_000L, durationMs = 30_000L))
        assertEquals(30_000L, raftAndroidVideoResolveRelativeSeekTarget(basePositionMs = 25_000L, deltaMs = 10_000L, durationMs = 30_000L))
    }

    @Test
    fun speedCycleTimeFormattingAndAutoHideRules() {
        assertEquals(1.25f, raftAndroidVideoNextSpeed(1.0f))
        assertEquals(1.5f, raftAndroidVideoNextSpeed(1.25f))
        assertEquals(2.0f, raftAndroidVideoNextSpeed(1.5f))
        assertEquals(3.0f, raftAndroidVideoNextSpeed(2.0f))
        assertEquals(0.5f, raftAndroidVideoNextSpeed(3.0f))
        assertEquals(1.0f, raftAndroidVideoNextSpeed(0.5f))
        assertEquals(1.0f, raftAndroidVideoNextSpeed(0.75f))
        assertEquals(RaftVideoPlaybackSpeedOptions.sorted(), RaftAndroidVideoPlaybackSpeeds.sorted())

        assertEquals("1x", raftAndroidVideoSpeedLabel(1.0f))
        assertEquals("1.25x", raftAndroidVideoSpeedLabel(1.25f))
        assertEquals("1.5x", raftAndroidVideoSpeedLabel(1.5f))
        assertEquals("2x", raftAndroidVideoSpeedLabel(2.0f))
        assertEquals("3x", raftAndroidVideoSpeedLabel(3.0f))
        assertEquals("0.5x", raftAndroidVideoSpeedLabel(0.5f))

        assertEquals("0:05", raftAndroidVideoFormatTime(5_000L, 45_000L))
        assertEquals("1:02:05", raftAndroidVideoFormatTime(3_725_000L, 3_725_000L))
        assertEquals("0:05:09", raftAndroidVideoFormatTime(309_000L, 4_000_000L))
        assertEquals("+10s", raftAndroidVideoFormatSeekDelta(10_000L))
        assertEquals("-10s", raftAndroidVideoFormatSeekDelta(-10_000L))
        assertEquals("+1:05", raftAndroidVideoFormatSeekDelta(65_000L))
        assertEquals("0s", raftAndroidVideoFormatSeekDelta(0L))

        assertTrue(raftAndroidVideoShouldAutoHideControls(isPlaying = true, isScrubbing = false, isAudioOnly = false, hasError = false))
        assertFalse(raftAndroidVideoShouldAutoHideControls(isPlaying = false, isScrubbing = false, isAudioOnly = false, hasError = false))
        assertFalse(raftAndroidVideoShouldAutoHideControls(isPlaying = true, isScrubbing = true, isAudioOnly = false, hasError = false))
        assertFalse(raftAndroidVideoShouldAutoHideControls(isPlaying = true, isScrubbing = false, isAudioOnly = true, hasError = false))
        assertFalse(raftAndroidVideoShouldAutoHideControls(isPlaying = true, isScrubbing = false, isAudioOnly = false, hasError = true))
        assertFalse(
            raftAndroidVideoShouldAutoHideControls(
                isPlaying = true,
                isScrubbing = false,
                isAudioOnly = false,
                hasError = false,
                isLongPressSpeeding = true,
            ),
        )

        assertFalse(raftAndroidVideoShouldShowInlineControls(widthDp = 1f, heightDp = 1f))
        assertTrue(raftAndroidVideoShouldShowInlineControls(widthDp = 320f, heightDp = 180f))
    }

    @Test
    fun longPressSpeedZoneTargetRateAndEligibilityContract() {
        // Right half (including exact midpoint) qualifies; left half and invalid inputs do not.
        assertFalse(raftAndroidVideoIsInLongPressSpeedZone(xPx = 0f, widthPx = 400f))
        assertFalse(raftAndroidVideoIsInLongPressSpeedZone(xPx = 199.9f, widthPx = 400f))
        assertTrue(raftAndroidVideoIsInLongPressSpeedZone(xPx = 200f, widthPx = 400f))
        assertTrue(raftAndroidVideoIsInLongPressSpeedZone(xPx = 399f, widthPx = 400f))
        assertFalse(raftAndroidVideoIsInLongPressSpeedZone(xPx = 200f, widthPx = 0f))
        assertFalse(raftAndroidVideoIsInLongPressSpeedZone(xPx = 200f, widthPx = -100f))
        assertFalse(raftAndroidVideoIsInLongPressSpeedZone(xPx = Float.NaN, widthPx = 400f))
        assertFalse(raftAndroidVideoIsInLongPressSpeedZone(xPx = 200f, widthPx = Float.POSITIVE_INFINITY))

        // Temporary hold rate jumps to at least 2x without slowing down faster base speeds.
        assertEquals(2.0f, raftAndroidVideoLongPressTargetRate(0.5f))
        assertEquals(2.0f, raftAndroidVideoLongPressTargetRate(1.0f))
        assertEquals(2.0f, raftAndroidVideoLongPressTargetRate(1.25f))
        assertEquals(2.0f, raftAndroidVideoLongPressTargetRate(1.5f))
        assertEquals(2.0f, raftAndroidVideoLongPressTargetRate(2.0f))
        assertEquals(2.5f, raftAndroidVideoLongPressTargetRate(2.5f))
        assertEquals(3.0f, raftAndroidVideoLongPressTargetRate(3.0f))
        assertEquals(2.0f, raftAndroidVideoLongPressTargetRate(Float.NaN))

        // Slide-to-pick while holding: one 1.5x / 2x / 3x step per full step of travel, mirrored in RTL.
        assertEquals(2.0f, raftAndroidVideoLongPressSlideRate(startRate = 2.0f, dragDeltaXPx = 39f, stepPx = 40f))
        assertEquals(3.0f, raftAndroidVideoLongPressSlideRate(startRate = 2.0f, dragDeltaXPx = 40f, stepPx = 40f))
        assertEquals(1.5f, raftAndroidVideoLongPressSlideRate(startRate = 2.0f, dragDeltaXPx = -40f, stepPx = 40f))
        assertEquals(1.5f, raftAndroidVideoLongPressSlideRate(startRate = 2.0f, dragDeltaXPx = 40f, stepPx = 40f, rtl = true))
        assertEquals(3.0f, raftAndroidVideoLongPressSlideRate(startRate = 2.0f, dragDeltaXPx = -40f, stepPx = 40f, rtl = true))

        // Eligible only during active non-scrubbing video playback without error/end/dormancy.
        assertTrue(
            raftAndroidVideoCanLongPressSpeed(
                audioOnly = false,
                isPlaying = true,
                hasError = false,
                isEnded = false,
                isDormant = false,
                isScrubbing = false,
            ),
        )
        assertFalse(
            raftAndroidVideoCanLongPressSpeed(
                audioOnly = true,
                isPlaying = true,
                hasError = false,
                isEnded = false,
                isDormant = false,
                isScrubbing = false,
            ),
        )
        assertFalse(
            raftAndroidVideoCanLongPressSpeed(
                audioOnly = false,
                isPlaying = false,
                hasError = false,
                isEnded = false,
                isDormant = false,
                isScrubbing = false,
            ),
        )
        assertFalse(
            raftAndroidVideoCanLongPressSpeed(
                audioOnly = false,
                isPlaying = true,
                hasError = true,
                isEnded = false,
                isDormant = false,
                isScrubbing = false,
            ),
        )
        assertFalse(
            raftAndroidVideoCanLongPressSpeed(
                audioOnly = false,
                isPlaying = true,
                hasError = false,
                isEnded = true,
                isDormant = false,
                isScrubbing = false,
            ),
        )
        assertFalse(
            raftAndroidVideoCanLongPressSpeed(
                audioOnly = false,
                isPlaying = true,
                hasError = false,
                isEnded = false,
                isDormant = true,
                isScrubbing = false,
            ),
        )
        assertFalse(
            raftAndroidVideoCanLongPressSpeed(
                audioOnly = false,
                isPlaying = true,
                hasError = false,
                isEnded = false,
                isDormant = false,
                isScrubbing = true,
            ),
        )
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun inlineBufferPolicyStaysFarBelowMedia3DefaultsAndBuildsValidLoadControls() {
        val inlineVideo = raftAndroidVideoBufferPolicy(RaftMediaPlayerRole.InlineVideo, audioOnly = false)
        val inlineAudio = raftAndroidVideoBufferPolicy(RaftMediaPlayerRole.InlineAudio, audioOnly = true)
        val filePreview = raftAndroidVideoBufferPolicy(RaftMediaPlayerRole.FilePreview, audioOnly = false)

        assertTrue(inlineVideo.maxBufferMs < DefaultLoadControl.DEFAULT_MAX_BUFFER_MS)
        assertTrue(inlineVideo.maxBufferMs <= 5_000)
        assertTrue(inlineVideo.targetBufferBytes <= 2 * 1024 * 1024)
        assertEquals(0, inlineVideo.backBufferDurationMs)

        assertTrue(inlineAudio.targetBufferBytes < inlineVideo.targetBufferBytes)
        assertTrue(inlineVideo.maxBufferMs < filePreview.maxBufferMs)
        assertTrue(filePreview.maxBufferMs < DefaultLoadControl.DEFAULT_MAX_BUFFER_MS)

        assertNotNull(buildRaftAndroidLoadControl(inlineVideo))
        assertNotNull(buildRaftAndroidLoadControl(inlineAudio))
        assertNotNull(buildRaftAndroidLoadControl(filePreview))
    }

    @Test
    fun centerButtonVerticalPlacementCentersInlineCardsAndClampsCompactCards() {
        val density = 3
        val inlineBtnPx = 48 * density
        val fullscreenBtnPx = 56 * density
        val clearancePx = RaftAndroidVideoInlineBottomBarClearanceDp.toInt() * density

        // Fullscreen always stays at exact vertical center regardless of bottom clearance.
        assertEquals(
            (720 * density - fullscreenBtnPx) / 2,
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = 720 * density,
                buttonHeightPx = fullscreenBtnPx,
                fullscreen = true,
                bottomBarClearancePx = clearancePx,
            ),
        )
        assertEquals(
            (360 * density - fullscreenBtnPx) / 2,
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = 360 * density,
                buttonHeightPx = fullscreenBtnPx,
                fullscreen = true,
                bottomBarClearancePx = clearancePx,
            ),
        )

        // Normal inline 16:9 cards (188dp on ~405dp phones up to 200dp/220dp/240dp) sit at exact vertical center.
        for (heightDp in listOf(188, 200, 220, 240)) {
            val containerPx = heightDp * density
            val expectedCenterTopPx = (containerPx - inlineBtnPx) / 2
            val actualTopPx =
                raftAndroidVideoCenterButtonTopPx(
                    containerHeightPx = containerPx,
                    buttonHeightPx = inlineBtnPx,
                    fullscreen = false,
                    bottomBarClearancePx = clearancePx,
                )
            assertEquals(expectedCenterTopPx, actualTopPx, "inline height=${heightDp}dp should center vertically")
            assertTrue(actualTopPx + inlineBtnPx <= containerPx - clearancePx)
        }

        // Compact 16:9 card (180dp, ~320dp wide): nudged just 2dp above exact center (64dp vs 66dp)
        // so it never collides with the 68dp bottom control bar.
        val compact180Px = 180 * density
        val compactTopPx =
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = compact180Px,
                buttonHeightPx = inlineBtnPx,
                fullscreen = false,
                bottomBarClearancePx = clearancePx,
            )
        assertEquals(64 * density, compactTopPx)
        assertEquals(compact180Px - clearancePx, compactTopPx + inlineBtnPx)

        // Short / ultra-short panoramic cards clamp cleanly above the bottom bar and never go negative.
        assertEquals(
            24 * density,
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = 140 * density,
                buttonHeightPx = inlineBtnPx,
                fullscreen = false,
                bottomBarClearancePx = clearancePx,
            ),
        )
        assertEquals(
            4 * density,
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = 120 * density,
                buttonHeightPx = inlineBtnPx,
                fullscreen = false,
                bottomBarClearancePx = clearancePx,
            ),
        )
        assertEquals(
            0,
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = 100 * density,
                buttonHeightPx = inlineBtnPx,
                fullscreen = false,
                bottomBarClearancePx = clearancePx,
            ),
        )
        assertEquals(
            0,
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = 0,
                buttonHeightPx = inlineBtnPx,
                fullscreen = false,
                bottomBarClearancePx = clearancePx,
            ),
        )
        assertEquals(
            (200 * density - inlineBtnPx) / 2,
            raftAndroidVideoCenterButtonTopPx(
                containerHeightPx = 200 * density,
                buttonHeightPx = inlineBtnPx,
                fullscreen = false,
                bottomBarClearancePx = -20,
            ),
        )
    }
}
