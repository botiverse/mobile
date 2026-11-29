package build.raft.app

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.VideoPlayControl
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Regression guard for Hands `e604b56b` (iOS 1.31.0 / 13100006): `return@key` inside the dormant
 * branches of `RaftVideoPlayer` / `RaftIosVlcVideoSurface` compiled into a Kotlin/Native
 * `IrLinkageError` stub, crashing every thread with an inline audio attachment on first frame.
 */
@OptIn(ExperimentalTestApi::class)
class RaftVideoPlayerDormantIosTest {
    @AfterTest
    fun tearDown() {
        RaftIosVlcVideoHost.factory = null
    }

    @Test
    fun dormantInlineAudioComposesAndRecomposesWithoutIrLinkageErrorOnAvPlayer() = runComposeUiTest {
        var muted by mutableStateOf(false)
        var rate by mutableFloatStateOf(1f)

        setContent {
            CompositionLocalProvider(
                LocalRaftVideoPlayerRole provides RaftMediaPlayerRole.InlineAudio,
                LocalRaftVideoPlayerAudioOnly provides true,
                LocalRaftVideoPlaybackEngine provides RaftVideoPlaybackEngine.Platform,
            ) {
                RaftVideoPlayer(
                    source = "https://example.invalid/audio.m4a",
                    playControl = VideoPlayControl.PREPLAY,
                    seekRequestId = null,
                    seekTimeMs = 0,
                    muted = muted,
                    rate = rate,
                    onPlayStateChanged = {},
                    onPlayTimeChanged = { _, _ -> },
                    onFirstFrame = {},
                    modifier = Modifier.size(48.dp).testTag("dormant-avplayer-audio"),
                )
            }
        }

        onNodeWithTag("dormant-avplayer-audio").assertIsDisplayed()
        muted = true
        rate = 1.5f
        waitForIdle()
        onNodeWithTag("dormant-avplayer-audio").assertIsDisplayed()
    }

    @Test
    fun dormantInlineAudioComposesAndRecomposesWithoutIrLinkageErrorOnVlc() = runComposeUiTest {
        var createPlayerCalls = 0
        RaftIosVlcVideoHost.factory =
            object : RaftIosVlcVideoPlayerFactory {
                override fun createPlayer(url: String, labels: RaftIosVlcVideoLabels): RaftIosVlcVideoPlayer {
                    createPlayerCalls += 1
                    error("dormant inline audio must not allocate a VLC player")
                }
            }

        var muted by mutableStateOf(false)
        var rate by mutableFloatStateOf(1f)

        setContent {
            CompositionLocalProvider(
                LocalRaftVideoPlayerRole provides RaftMediaPlayerRole.InlineAudio,
                LocalRaftVideoPlayerAudioOnly provides true,
                LocalRaftVideoPlaybackEngine provides RaftVideoPlaybackEngine.Vlc,
            ) {
                RaftVideoPlayer(
                    source = "https://example.invalid/audio.webm",
                    playControl = VideoPlayControl.PREPLAY,
                    seekRequestId = null,
                    seekTimeMs = 0,
                    muted = muted,
                    rate = rate,
                    onPlayStateChanged = {},
                    onPlayTimeChanged = { _, _ -> },
                    onFirstFrame = {},
                    modifier = Modifier.size(48.dp).testTag("dormant-vlc-audio"),
                )
            }
        }

        onNodeWithTag("dormant-vlc-audio").assertIsDisplayed()
        muted = true
        rate = 1.25f
        waitForIdle()
        onNodeWithTag("dormant-vlc-audio").assertIsDisplayed()
        assertEquals(0, createPlayerCalls)
    }
}
