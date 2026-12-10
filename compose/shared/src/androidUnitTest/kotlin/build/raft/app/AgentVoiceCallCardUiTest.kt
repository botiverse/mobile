package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
}
