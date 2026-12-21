@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftPrivacyMode
import build.raft.app.data.RaftTelemetryPrivacy
import build.raft.app.data.RaftVoiceDictationAudioRecorder
import build.raft.app.data.VOICE_DICTATION_CLOSE_REASON_SUBMIT
import build.raft.app.data.VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS
import build.raft.app.data.VoiceDictationAudioStartResult
import build.raft.app.data.VoiceDictationOutcomeReport
import build.raft.app.data.VoiceDictationSessionMode
import build.raft.app.data.VoiceDictationV2Controller
import build.raft.app.data.VoiceDictationV2Permit
import build.raft.app.data.VoiceDictationV2PermitApi
import build.raft.app.data.VoiceDictationV2PermitOutcome
import build.raft.app.data.VoiceDictationV2Phase
import build.raft.app.data.VoiceDictationV2Quota
import build.raft.app.data.VoiceDictationV2ServerFrame
import build.raft.app.data.VoiceDictationV2StreamConnection
import build.raft.app.data.VoiceDictationV2StreamConnector
import build.raft.app.data.VoiceDictationV2StreamEvent
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadVoiceDictationHost
import build.raft.app.thread.ThreadVoiceDictationHost
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class VoiceDictationOutcomeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftTelemetryPrivacy.publish(RaftPrivacyMode.Unknown)
    }

    @AfterTest
    fun tearDown() {
        RaftTelemetryPrivacy.publish(RaftPrivacyMode.Unknown)
        StringDesc.localeType = previousLocale
    }

    @Test
    fun composerSendReportsSubmittedTextAndEmitsImplicitEditMetrics() =
        runRobolectricComposeUiTest {
            RaftTelemetryPrivacy.publish(RaftPrivacyMode.Off)
            val firstConnection = FakeStreamConnection()
            val secondConnection = FakeStreamConnection()
            val thirdConnection = FakeStreamConnection()
            var permitIndex = 0
            var connectIndex = 0
            var admission by mutableStateOf(ThreadComposerSendAdmission.Rejected)
            val reports = mutableListOf<VoiceDictationOutcomeReport>()
            val sentTexts = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                var commandNonce by remember { mutableStateOf(0) }
                var clearCommand by remember { mutableStateOf<ThreadComposerEditorCommand?>(null) }
                val controller =
                    remember {
                        VoiceDictationV2Controller(
                            permitApi =
                                FakePermitApi {
                                    val sessionId =
                                        when (permitIndex) {
                                            0 -> "jti_send_1"
                                            1 -> "jti_send_2"
                                            else -> "jti_send_3"
                                        }
                                    permitIndex += 1
                                    samplePermit(sessionId = sessionId)
                                },
                            streamConnector =
                                FakeStreamConnector {
                                    val next =
                                        when (connectIndex) {
                                            0 -> firstConnection
                                            1 -> secondConnection
                                            else -> thirdConnection
                                        }
                                    connectIndex += 1
                                    next
                                },
                            scope = scope,
                            audioRecorderProvider = { FakeRecorder() },
                            onOutcomeReport = { reports += it },
                        ).also { controllerRef = it }
                    }
                val host =
                    remember(controller) {
                        ThreadVoiceDictationHost(
                            flagEnabled = true,
                            viewerIsGuest = false,
                            recorderAvailable = true,
                            serverId = "srv-1",
                            channelId = "550e8400-e29b-41d4-a716-446655440000",
                            threadId = null,
                            languageHint = "en",
                            controller = controller,
                        )
                    }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-send-report"),
                            state =
                                ThreadComposerUiState(
                                    instanceId = "voice-send-report",
                                    enabled = true,
                                    editorCommand = clearCommand,
                                ),
                            onEvent = { _, _, _, _ -> },
                            onSendRequest = { request ->
                                if (admission != ThreadComposerSendAdmission.Rejected) {
                                    sentTexts += request.value.text
                                    commandNonce += 1
                                    clearCommand =
                                        ThreadComposerEditorCommand(
                                            id = commandNonce,
                                            kind = ThreadComposerEditorCommandKind.Clear,
                                            expectedText = request.value.text,
                                        )
                                }
                                admission
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            // Dictate and finish cleanly.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            firstConnection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            firstConnection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Ship it", stableLen = 7, refined = true))
            firstConnection.emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            // Rejected send must NOT report submitted yet.
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertTrue(reports.isEmpty())

            // Edit slightly and allow send -> reports edited implicit metrics;
            // subsequent Clear command must NOT emit a spurious abandoned report.
            onNode(hasSetTextAction()).performTextInput(" now")
            runOnIdle { admission = ThreadComposerSendAdmission.Started }
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()

            assertEquals(listOf("Ship it now"), sentTexts)
            assertEquals(1, reports.size)
            assertEquals("jti_send_1", reports[0].sessionId)
            assertEquals(false, reports[0].clientMetrics.abandoned)
            assertEquals(false, reports[0].clientMetrics.sentAsIs)
            assertEquals(false, reports[0].clientMetrics.sentBeforeRefineDone)

            // Second dictation sent while still actively listening (within 600 ms of text update) ->
            // enters short-wait flush; when server does not send Done within 700 ms, ceiling aborts
            // cleanly with `submit`, dispatches visible text, and reports sentBeforeRefineDone = true.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            secondConnection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            secondConnection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Quick send", stableLen = 10, refined = false))
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Listening, assertNotNull(controllerRef).state.value.phase)

            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertTrue(assertNotNull(controllerRef).state.value.awaitingSubmitFinal)
            mainClock.advanceTimeBy(VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS + 32L)
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Idle, assertNotNull(controllerRef).state.value.phase)
            assertFalse(assertNotNull(controllerRef).state.value.awaitingSubmitFinal)
            assertEquals(VOICE_DICTATION_CLOSE_REASON_SUBMIT, secondConnection.closeReason)
            assertEquals(listOf("Ship it now", "Quick send"), sentTexts)
            assertEquals(2, reports.size)
            assertEquals("jti_send_2", reports[1].sessionId)
            assertEquals(true, reports[1].clientMetrics.sentBeforeRefineDone)
            assertEquals(true, reports[1].clientMetrics.sentAsIs)

            // Third dictation under RAFT_PRIVACY_MODE = On -> zero outcome report emitted on send.
            runOnIdle { RaftTelemetryPrivacy.publish(RaftPrivacyMode.On) }
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            thirdConnection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            thirdConnection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Private msg", stableLen = 11, refined = true))
            thirdConnection.emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf("Ship it now", "Quick send", "Private msg"), sentTexts)
            assertEquals(2, reports.size, "implicit edit metrics must be suppressed under privacy mode")
        }

    private fun samplePermit(sessionId: String): VoiceDictationV2Permit =
        VoiceDictationV2Permit(
            permit = "hv2.kid.body.sig",
            url = "wss://live.holt.botiverse.build/v1/stream",
            expiresAtIso = "2026-11-26T20:01:00Z",
            expiresAtEpochMs = 1_795_723_260_000L,
            maxDurationSeconds = 600,
            quota =
                VoiceDictationV2Quota(
                    usedSeconds = 60,
                    limitSeconds = 7_200,
                    remainingSeconds = 7_140,
                    resetsAtIso = "2026-11-27T00:00:00Z",
                    resetsAtEpochMs = 1_795_737_600_000L,
                ),
            sessionId = sessionId,
        )

    private class FakePermitApi(
        private val handler: suspend () -> VoiceDictationV2Permit,
    ) : VoiceDictationV2PermitApi {
        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome = VoiceDictationV2PermitOutcome.Issued(handler())
    }

    private class FakeStreamConnector(
        private val factory: () -> FakeStreamConnection,
    ) : VoiceDictationV2StreamConnector {
        override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection = factory()
    }

    private class FakeStreamConnection : VoiceDictationV2StreamConnection {
        private val channel = Channel<VoiceDictationV2StreamEvent>(Channel.UNLIMITED)
        var closeReason: String? = null
        override val events: Flow<VoiceDictationV2StreamEvent> = channel.receiveAsFlow()

        override suspend fun sendStart(
            sampleRateHz: Int,
            mode: VoiceDictationSessionMode,
        ): Boolean = true

        override suspend fun sendAudio(pcm16LeMonoBytes: ByteArray): Boolean = true

        override suspend fun sendStop(): Boolean = true

        override suspend fun close(code: Int, reason: String) {
            closeReason = reason
            channel.close()
        }

        fun emitFrame(frame: VoiceDictationV2ServerFrame) {
            channel.trySend(VoiceDictationV2StreamEvent.Frame(frame))
        }
    }

    private class FakeRecorder : RaftVoiceDictationAudioRecorder {
        override suspend fun start(
            onPcmChunk: (ByteArray) -> Unit,
            onAudioLevel: (Float) -> Unit,
        ): VoiceDictationAudioStartResult = VoiceDictationAudioStartResult.Started

        override suspend fun stop() = Unit
    }
}
