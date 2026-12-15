package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.PlayState
import build.raft.app.compat.ui.VideoPlayControl
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.thread.LocalThreadInlineVideoPlayer
import build.raft.app.thread.LocalThreadInlineVideoPreviewHost
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadInlineVideoAttachmentCard
import build.raft.app.thread.ThreadInlineVideoPreviewHost
import build.raft.app.thread.ThreadInlineVideoPreviewStatus
import build.raft.app.thread.ThreadInlineVideoPreviewUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Web #19153 (#wg-mobile-sync:#541): opening a video preview from the inline card pauses the
 * inline video, resumes in preview at the handed-off timestamp (playing only if the inline video
 * was playing), and returns the closing preview position back to the inline video paused — across
 * both live stay-mounted cards and phone-style unmount/remount transitions.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadInlineVideoHandoffUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val attachment =
        RaftThreadAttachmentItem(id = "vid-handoff-1", name = "clip.mp4", mimeType = "video/mp4", sizeLabel = "4.2 MB")

    private val host =
        ThreadInlineVideoPreviewHost(
            states =
                mapOf(
                    "vid-handoff-1" to
                        ThreadInlineVideoPreviewUiState(
                            status = ThreadInlineVideoPreviewStatus.Ready,
                            url = "https://cdn.example/vid-handoff-1.mp4",
                        ),
                ),
            requestPreview = { _, _ -> },
        )

    @Test
    fun playingInlineVideoHandsOffTimeAndAutoplayToPreviewAndReturnsPausedAcrossRemount() =
        runRobolectricComposeUiTest {
            val coordinator = RaftInlineVideoHandoffCoordinator()
            var pageActive by mutableStateOf(true)
            var previewOpen by mutableStateOf(false)
            val inlineControls = mutableListOf<VideoPlayControl>()
            val inlineSeeks = mutableListOf<Int>()
            val previewControls = mutableListOf<VideoPlayControl>()
            val previewSeeks = mutableListOf<Int>()
            var previewTickMs by mutableStateOf<Int?>(null)
            var simulatedInitialInlinePlay = false

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftInlineVideoHandoff provides coordinator,
                    LocalThreadInlineVideoPreviewHost provides host,
                    LocalThreadInlineVideoPlayer provides { source, control, seekRequest, onState, onTime, onFirstFrame, modifier ->
                        LaunchedEffect(source, control) {
                            inlineControls += control
                            if (control == VideoPlayControl.PREPLAY && !simulatedInitialInlinePlay) {
                                simulatedInitialInlinePlay = true
                                // Simulate inline video playing to 18.5s via native controls.
                                onFirstFrame()
                                onState(PlayState.PLAYING)
                                onTime(18_500, 60_000)
                            } else if (control == VideoPlayControl.PREPLAY) {
                                onFirstFrame()
                                onState(PlayState.PAUSED)
                            } else if (control == VideoPlayControl.PAUSE) {
                                onState(PlayState.PAUSED)
                            }
                        }
                        LaunchedEffect(source, seekRequest?.id) {
                            seekRequest?.let { req ->
                                inlineSeeks += req.timeMs
                                onTime(req.timeMs, 60_000)
                            }
                        }
                        Box(modifier)
                    },
                    LocalRaftFilePreviewVideoPlayer provides { source, control, seekRequest, onState, onTime, onFirstFrame, modifier ->
                        LaunchedEffect(source, control) {
                            previewControls += control
                            onFirstFrame()
                            if (control == VideoPlayControl.PLAY) {
                                onState(PlayState.PLAYING)
                            } else {
                                onState(PlayState.PAUSED)
                            }
                        }
                        LaunchedEffect(source, seekRequest?.id) {
                            seekRequest?.let { req ->
                                previewSeeks += req.timeMs
                                onTime(req.timeMs, 60_000)
                            }
                        }
                        LaunchedEffect(source, previewTickMs) {
                            previewTickMs?.let { onTime(it, 60_000) }
                        }
                        Box(modifier)
                    },
                ) {
                    RaftDesignSystemTheme {
                        CompositionLocalProvider(LocalRaftPageActive provides pageActive) {
                            ThreadInlineVideoAttachmentCard(
                                attachment = attachment,
                                onDownload = {},
                                onOpenPreview = {
                                    // Phone-style navigation: thread page deactivates and preview mounts.
                                    pageActive = false
                                    previewOpen = true
                                },
                            )
                        }
                        if (previewOpen) {
                            RaftFilePreviewVideoPanel(
                                source = "https://cdn.example/vid-handoff-1.mp4",
                                playbackIdentityKey = attachment.id,
                                handoffAttachmentId = attachment.id,
                                name = attachment.name,
                                meta = attachment.sizeLabel,
                                fallbackMessage = "",
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // Tap Eye ("Open in preview"): inline pauses, preview opens playing from 18.5s.
            onNodeWithContentDescription("Open clip.mp4 in preview").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(VideoPlayControl.PLAY, previewControls.first(), "preview must continue playing from inline handoff")
            assertEquals(listOf(18_500), previewSeeks)
            assertNull(coordinator.takeHandoff(attachment.id), "handoff is consumed once")

            // Preview advances to 34s, then closes and thread page becomes active again.
            previewTickMs = 34_000
            waitForIdle()
            previewOpen = false
            waitForIdle()
            pageActive = true
            waitForIdle()

            assertEquals(listOf(34_000), inlineSeeks, "remounted inline card must seek to preview's closing position")
            assertEquals(VideoPlayControl.PREPLAY, inlineControls.last(), "returned inline video must stay paused")
        }

    @Test
    fun pausedInlineVideoHandsOffPausedAndClosingBeforeLoadKeepsOriginalPosition() =
        runRobolectricComposeUiTest {
            val coordinator = RaftInlineVideoHandoffCoordinator()
            var previewOpen by mutableStateOf(false)
            val inlineControls = mutableListOf<VideoPlayControl>()
            val inlineSeeks = mutableListOf<Int>()
            val previewControls = mutableListOf<VideoPlayControl>()
            val previewSeeks = mutableListOf<Int>()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftInlineVideoHandoff provides coordinator,
                    LocalThreadInlineVideoPreviewHost provides host,
                    LocalThreadInlineVideoPlayer provides { source, control, seekRequest, onState, onTime, onFirstFrame, modifier ->
                        LaunchedEffect(source, control) {
                            inlineControls += control
                            if (control == VideoPlayControl.PREPLAY) {
                                onFirstFrame()
                                onState(PlayState.PAUSED)
                                onTime(12_000, 60_000)
                            }
                        }
                        LaunchedEffect(source, seekRequest?.id) {
                            seekRequest?.let { req -> inlineSeeks += req.timeMs }
                        }
                        Box(modifier)
                    },
                    LocalRaftFilePreviewVideoPlayer provides { source, control, seekRequest, onState, onTime, _, modifier ->
                        LaunchedEffect(source, control) {
                            previewControls += control
                            onState(PlayState.PAUSED)
                            // Early pre-seek 0ms callback before metadata/seek completes.
                            onTime(0, 60_000)
                        }
                        LaunchedEffect(source, seekRequest?.id) {
                            seekRequest?.let { req -> previewSeeks += req.timeMs }
                        }
                        Box(modifier)
                    },
                ) {
                    RaftDesignSystemTheme {
                        // Tablet/desktop style: inline card stays mounted while preview opens and closes.
                        ThreadInlineVideoAttachmentCard(
                            attachment = attachment,
                            onDownload = {},
                            onOpenPreview = { previewOpen = true },
                        )
                        if (previewOpen) {
                            RaftFilePreviewVideoPanel(
                                source = "https://cdn.example/vid-handoff-1.mp4",
                                playbackIdentityKey = attachment.id,
                                handoffAttachmentId = attachment.id,
                                name = attachment.name,
                                meta = attachment.sizeLabel,
                                fallbackMessage = "",
                            )
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithContentDescription("Open clip.mp4 in preview").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(VideoPlayControl.PREPLAY, previewControls.first(), "paused inline video must stay paused in preview")
            assertEquals(listOf(12_000), previewSeeks)

            // Closing preview before seek settles returns the handed-off 12s rather than rewinding to 0.
            previewOpen = false
            waitForIdle()
            assertEquals(listOf(12_000), inlineSeeks)
            assertEquals(VideoPlayControl.PAUSE, inlineControls.last())
        }

    @Test
    fun directPreviewOpenWithoutInlineHandoffStartsAtZeroPausedAndAudioPreviewIgnoresVideoHandoff() =
        runRobolectricComposeUiTest {
            val coordinator = RaftInlineVideoHandoffCoordinator()
            coordinator.handOff(attachment.id, positionMs = 25_000, wasPlaying = true)
            val audioPreviewControls = mutableListOf<VideoPlayControl>()
            val audioPreviewSeeks = mutableListOf<Int>()
            val directVideoControls = mutableListOf<VideoPlayControl>()
            val directVideoSeeks = mutableListOf<Int>()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftInlineVideoHandoff provides coordinator,
                    LocalRaftFilePreviewVideoPlayer provides { source, control, seekRequest, _, _, onFirstFrame, modifier ->
                        LaunchedEffect(source, control) {
                            onFirstFrame()
                            if (source.endsWith(".m4a")) {
                                audioPreviewControls += control
                            } else {
                                directVideoControls += control
                            }
                        }
                        LaunchedEffect(source, seekRequest?.id) {
                            seekRequest?.let { req ->
                                if (source.endsWith(".m4a")) {
                                    audioPreviewSeeks += req.timeMs
                                } else {
                                    directVideoSeeks += req.timeMs
                                }
                            }
                        }
                        Box(modifier)
                    },
                ) {
                    RaftDesignSystemTheme {
                        // Audio preview must never consume a pending video handoff.
                        RaftFilePreviewVideoPanel(
                            source = "https://cdn.example/audio.m4a",
                            playbackIdentityKey = attachment.id,
                            handoffAttachmentId = attachment.id,
                            name = "audio.m4a",
                            meta = "1 MB",
                            fallbackMessage = "",
                            audioOnly = true,
                        )
                        // Direct video open (e.g. from Files tab for another id) starts at 0, paused.
                        RaftFilePreviewVideoPanel(
                            source = "https://cdn.example/other.mp4",
                            playbackIdentityKey = "other-vid",
                            handoffAttachmentId = "other-vid",
                            name = "other.mp4",
                            meta = "2 MB",
                            fallbackMessage = "",
                        )
                    }
                }
            }
            waitForIdle()

            assertEquals(listOf(VideoPlayControl.PREPLAY), audioPreviewControls)
            assertEquals(emptyList(), audioPreviewSeeks)
            assertEquals(listOf(VideoPlayControl.PREPLAY), directVideoControls)
            assertEquals(emptyList(), directVideoSeeks)
            // Pending video handoff for attachment.id is still untouched.
            assertEquals(
                RaftInlineVideoHandoffState(attachment.id, 25_000, wasPlaying = true),
                coordinator.takeHandoff(attachment.id),
            )
        }

    @Test
    fun previewSourceUpgradeToLocalPreservesPositionAndRewindToZeroReturnsZero() =
        runRobolectricComposeUiTest {
            val coordinator = RaftInlineVideoHandoffCoordinator()
            coordinator.handOff(attachment.id, positionMs = 15_000, wasPlaying = true)
            var previewSource by mutableStateOf("https://cdn.example/vid-handoff-1.mp4")
            var previewOpen by mutableStateOf(true)
            var previewTickMs by mutableStateOf<Int?>(null)
            val previewSeeksBySource = mutableListOf<Pair<String, Int>>()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftInlineVideoHandoff provides coordinator,
                    LocalRaftFilePreviewVideoPlayer provides { source, control, seekRequest, onState, onTime, onFirstFrame, modifier ->
                        LaunchedEffect(source, control) {
                            onFirstFrame()
                            onState(if (control == VideoPlayControl.PLAY) PlayState.PLAYING else PlayState.PAUSED)
                            // Every fresh source reports an early pre-seek 0ms callback before seek settles.
                            onTime(0, 60_000)
                        }
                        LaunchedEffect(source, seekRequest?.id) {
                            seekRequest?.let { req ->
                                previewSeeksBySource += source to req.timeMs
                                if (source.startsWith("https://")) {
                                    onTime(req.timeMs, 60_000)
                                }
                            }
                        }
                        LaunchedEffect(source, previewTickMs) {
                            previewTickMs?.let { onTime(it, 60_000) }
                        }
                        Box(modifier)
                    },
                ) {
                    RaftDesignSystemTheme {
                        if (previewOpen) {
                            RaftFilePreviewVideoPanel(
                                source = previewSource,
                                playbackIdentityKey = attachment.id,
                                handoffAttachmentId = attachment.id,
                                name = attachment.name,
                                meta = attachment.sizeLabel,
                                fallbackMessage = "",
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // Advance remote preview to 28s, then upgrade to a local file:// URI whose seek hasn't settled yet.
            previewTickMs = 28_000
            waitForIdle()
            previewTickMs = null
            previewSource = "file:///cache/vid-handoff-1.mp4"
            waitForIdle()
            assertEquals(
                listOf("https://cdn.example/vid-handoff-1.mp4" to 15_000, "file:///cache/vid-handoff-1.mp4" to 28_000),
                previewSeeksBySource,
            )

            // Closing before the local source's seek settles preserves 28s despite the early 0ms callback.
            previewOpen = false
            waitForIdle()
            assertEquals(28_000, coordinator.takeReturnPosition(attachment.id))

            // Opening again and actively rewinding back to 0s after landing returns 0s cleanly.
            coordinator.handOff(attachment.id, positionMs = 28_000, wasPlaying = false)
            previewSource = "https://cdn.example/vid-handoff-1.mp4"
            previewOpen = true
            waitForIdle()
            previewTickMs = 0
            waitForIdle()
            previewOpen = false
            waitForIdle()
            assertEquals(0, coordinator.takeReturnPosition(attachment.id))
        }

    @Test
    fun unplayedPreplayNudgeHandsOffZeroAndDoesNotLockOutSubsequentUpdates() =
        runRobolectricComposeUiTest {
            val coordinator = RaftInlineVideoHandoffCoordinator()
            var previewOpen by mutableStateOf(false)
            val previewSeeks = mutableListOf<Int>()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftInlineVideoHandoff provides coordinator,
                    LocalThreadInlineVideoPreviewHost provides host,
                    LocalThreadInlineVideoPlayer provides { source, control, _, onState, onTime, onFirstFrame, modifier ->
                        LaunchedEffect(source, control) {
                            onFirstFrame()
                            onState(PlayState.PAUSED)
                            // Simulate iOS AVPlayer PREPLAY 40ms first-frame nudge on an unplayed video.
                            onTime(40, 60_000)
                        }
                        Box(modifier)
                    },
                    LocalRaftFilePreviewVideoPlayer provides { source, _, seekRequest, onState, onTime, onFirstFrame, modifier ->
                        LaunchedEffect(source) {
                            onFirstFrame()
                            onState(PlayState.PAUSED)
                            onTime(0, 60_000)
                        }
                        LaunchedEffect(source, seekRequest?.id) {
                            seekRequest?.let { previewSeeks += it.timeMs }
                        }
                        Box(modifier)
                    },
                ) {
                    RaftDesignSystemTheme {
                        ThreadInlineVideoAttachmentCard(
                            attachment = attachment,
                            onDownload = {},
                            onOpenPreview = { previewOpen = true },
                        )
                        if (previewOpen) {
                            RaftFilePreviewVideoPanel(
                                source = "https://cdn.example/vid-handoff-1.mp4",
                                playbackIdentityKey = attachment.id,
                                handoffAttachmentId = attachment.id,
                                name = attachment.name,
                                meta = attachment.sizeLabel,
                                fallbackMessage = "",
                            )
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithContentDescription("Open clip.mp4 in preview").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(emptyList(), previewSeeks, "unplayed 40ms iOS PREPLAY nudge must hand off 0ms, not seek to 40ms")
        }
}
