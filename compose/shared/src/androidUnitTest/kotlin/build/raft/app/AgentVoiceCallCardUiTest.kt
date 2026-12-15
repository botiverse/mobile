package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import build.raft.app.agents.AgentVoiceCallCaptionsDefaultMaxHeight
import build.raft.app.agents.AgentVoiceCallCaptionsJumpButtonTestTag
import build.raft.app.agents.AgentVoiceCallCard
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentVoiceCallEndReason
import build.raft.app.data.AgentVoiceCallPhase
import build.raft.app.data.AgentVoiceCallProblem
import build.raft.app.data.AgentVoiceCallState
import build.raft.app.data.AgentVoiceCallee
import build.raft.app.data.AgentVoiceCaption
import build.raft.app.data.AppLocale
import build.raft.app.data.CodexRealtimeAudioRoute
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The floating card of a Codex Realtime call (#wg-mobile-sync:#480): what each phase shows. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class AgentVoiceCallCardUiTest {
    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    /** The toggle itself: the test tag sits on its tooltip wrapper, which carries no enabled state. */
    private fun SemanticsNodeInteractionsProvider.toggle(tag: String): SemanticsNodeInteraction =
        onNode(hasAnyAncestor(hasTestTag(tag)) and isToggleable())

    private val agent = AgentVoiceCallee(id = "agent-lagoon", name = "Lagoon")

    private fun live(
        route: CodexRealtimeAudioRoute? = CodexRealtimeAudioRoute.Speaker,
        micLost: Boolean = false,
    ) = AgentVoiceCallState(
        agent = agent,
        serverId = "srv-1",
        callId = "call-1",
        phase = AgentVoiceCallPhase.Live,
        liveSinceEpochMs = 1_000_000L,
        audioRoute = route,
        micLost = micLost,
        captions = listOf(AgentVoiceCaption(id = "a1", mine = false, text = "Working on the build.", final = true)),
    )

    @Test
    fun liveCallShowsTheClockCaptionsMuteSpeakerAndHangUp() =
        runRobolectricComposeUiTest {
            var speakerToggles = 0
            var hangUps = 0
            setContent {
                RaftDesignSystemTheme {
                    AgentVoiceCallCard(
                        call = live(),
                        nowEpochMs = 1_045_000L,
                        onToggleMute = {},
                        onToggleSpeaker = { speakerToggles += 1 },
                        onHangUp = { hangUps += 1 },
                        onClose = {},
                    )
                }
            }
            onNodeWithTag("agent-voice-call-state").assertIsDisplayed()
            onNodeWithText("0:45").assertIsDisplayed()
            onNodeWithText("Working on the build.", substring = true).assertIsDisplayed()
            toggle("agent-voice-call-mute").assertIsEnabled()
            toggle("agent-voice-call-speaker").assertIsEnabled().performClick()
            onNodeWithTag("agent-voice-call-hang-up").performClick()
            runOnIdle {
                assertEquals(1, speakerToggles)
                assertEquals(1, hangUps)
            }
        }

    @Test
    fun aHeadsetHoldsTheRouteSoSpeakerWaitsAndALostMicSaysSo() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    AgentVoiceCallCard(
                        call = live(route = CodexRealtimeAudioRoute.Bluetooth, micLost = true),
                        nowEpochMs = 1_010_000L,
                        onToggleMute = {},
                        onToggleSpeaker = {},
                        onHangUp = {},
                        onClose = {},
                    )
                }
            }
            toggle("agent-voice-call-speaker").assertIsNotEnabled()
            toggle("agent-voice-call-mute").assertIsNotEnabled()
            onNodeWithTag("agent-voice-call-mic").assertIsDisplayed()
        }

    @Test
    fun aNetworkThatCannotReachTheCallSaysSoWithTheTraceIdAndOnlyClose() =
        runRobolectricComposeUiTest {
            var closes = 0
            setContent {
                RaftDesignSystemTheme {
                    AgentVoiceCallCard(
                        call =
                            AgentVoiceCallState(
                                agent = agent,
                                serverId = "srv-1",
                                callId = "call-1",
                                phase = AgentVoiceCallPhase.Failed,
                                problem = AgentVoiceCallProblem.ConnectFailed,
                                problemTraceId = "trace-123",
                            ),
                        nowEpochMs = 1_010_000L,
                        onToggleMute = {},
                        onToggleSpeaker = {},
                        onHangUp = {},
                        onClose = { closes += 1 },
                    )
                }
            }
            onNodeWithText("The call couldn't connect on this network. Try another network, then call again.").assertIsDisplayed()
            onNodeWithText("Trace ID trace-123").assertIsDisplayed()
            onNodeWithTag("agent-voice-call-mute").assertDoesNotExist()
            onNodeWithTag("agent-voice-call-hang-up").assertDoesNotExist()
            onNodeWithTag("agent-voice-call-close").performClick()
            runOnIdle { assertEquals(1, closes) }
        }

    @Test
    fun anInterruptedCallAtTheLimitSaysBothAndHasNoDmRecordLine() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    AgentVoiceCallCard(
                        call =
                            AgentVoiceCallState(
                                agent = agent,
                                serverId = "srv-1",
                                callId = "call-1",
                                phase = AgentVoiceCallPhase.Ended,
                                durationMs = 125_000L,
                                endReason = AgentVoiceCallEndReason.Interrupted,
                                limitReached = true,
                            ),
                        nowEpochMs = 1_010_000L,
                        onToggleMute = {},
                        onToggleSpeaker = {},
                        onHangUp = {},
                        onClose = {},
                    )
                }
            }
            onNodeWithText("Call ended · 2:05").assertIsDisplayed()
            onNodeWithText("Another call took the audio, so this call ended.").assertIsDisplayed()
            onNodeWithText("Calls end after 60 minutes.").assertIsDisplayed()
            onNodeWithText("The call's record is in your DM with Lagoon.").assertDoesNotExist()
            onNodeWithTag("agent-voice-call-close").assertIsDisplayed()
        }

    @Test
    fun scrollableMultiTurnCaptionsAutoFollowPauseOnScrollUpAndJumpBackToBottom() =
        runRobolectricComposeUiTest {
            val initialCaptions =
                (1..12).map { index ->
                    AgentVoiceCaption(
                        id = "cap-$index",
                        mine = index % 2 == 1,
                        text =
                            "Caption turn $index with enough detail to wrap onto multiple lines " +
                                "without being truncated at two lines in the scrollable transcript pane.",
                        final = index < 12,
                    )
                }
            var call by mutableStateOf(
                live().copy(
                    agentSpeaking = true,
                    captions = initialCaptions,
                ),
            )
            setContent {
                RaftDesignSystemTheme {
                    AgentVoiceCallCard(
                        call = call,
                        nowEpochMs = 1_045_000L,
                        onToggleMute = {},
                        onToggleSpeaker = {},
                        onHangUp = {},
                        onClose = {},
                    )
                }
            }
            waitForIdle()

            // Caption pane is bounded at max height, auto-follows latest turn, and hides jump button.
            val captionBounds = onNodeWithTag("agent-voice-call-captions").getBoundsInRoot()
            val captionHeight = captionBounds.bottom - captionBounds.top
            assertTrue(
                captionHeight <= AgentVoiceCallCaptionsDefaultMaxHeight + 2.dp,
                "Expected bounded caption pane <= $AgentVoiceCallCaptionsDefaultMaxHeight, got $captionHeight",
            )
            onNodeWithText("Caption turn 12", substring = true).assertIsDisplayed()
            onNodeWithTag(AgentVoiceCallCaptionsJumpButtonTestTag).assertDoesNotExist()

            // Scrolling up away from the bottom pauses auto-follow and surfaces Back to bottom.
            onNodeWithTag("agent-voice-call-captions").performTouchInput {
                swipeDown(startY = top + 16f, endY = bottom - 16f)
            }
            waitForIdle()
            onNodeWithTag(AgentVoiceCallCaptionsJumpButtonTestTag).assertIsDisplayed()

            // A newly arriving caption turn must not yank the reader back to the bottom.
            val turn13 =
                AgentVoiceCaption(
                    id = "cap-13",
                    mine = true,
                    text = "Caption turn 13 arrived while scrolled up reading earlier history.",
                    final = true,
                )
            runOnIdle { call = call.copy(captions = call.captions + turn13) }
            waitForIdle()
            onNodeWithTag(AgentVoiceCallCaptionsJumpButtonTestTag).assertIsDisplayed()

            // Tapping Back to bottom jumps to the latest caption, hides the cue, and resumes auto-follow.
            onNodeWithTag(AgentVoiceCallCaptionsJumpButtonTestTag).performClick()
            waitForIdle()
            onNodeWithText("Caption turn 13", substring = true).assertIsDisplayed()
            onNodeWithTag(AgentVoiceCallCaptionsJumpButtonTestTag).assertDoesNotExist()

            val turn14 =
                AgentVoiceCaption(
                    id = "cap-14",
                    mine = false,
                    text = "Caption turn 14 follows automatically again once pinned at bottom.",
                    final = false,
                )
            runOnIdle { call = call.copy(captions = call.captions + turn14) }
            waitForIdle()
            onNodeWithText("Caption turn 14", substring = true).assertIsDisplayed()
            onNodeWithTag(AgentVoiceCallCaptionsJumpButtonTestTag).assertDoesNotExist()
        }
}
