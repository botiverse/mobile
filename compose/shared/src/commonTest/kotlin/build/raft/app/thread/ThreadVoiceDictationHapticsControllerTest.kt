package build.raft.app.thread

import build.raft.app.data.RaftVoiceDictationAudioRecorder
import build.raft.app.data.VoiceDictationAudioStartResult
import build.raft.app.data.VoiceDictationV2Controller
import build.raft.app.data.VoiceDictationV2Error
import build.raft.app.data.VoiceDictationV2Phase
import build.raft.app.data.VoiceDictationV2PermitApi
import build.raft.app.data.VoiceDictationV2PermitFailure
import build.raft.app.data.VoiceDictationV2PermitOutcome
import build.raft.app.data.VoiceDictationV2StreamClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Dictation haptics driven by the real [VoiceDictationV2Controller] (#proj-mobile #467): each frame
 * feeds the controller's state to [ThreadVoiceDictationHaptics] the way the button's SideEffect does.
 * The start buzz waits for the mic to be confirmed live (Listening); a start that fails before that
 * plays only result(false).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThreadVoiceDictationHapticsControllerTest {
    private class Rig(
        scope: CoroutineScope,
        recorder: RaftVoiceDictationAudioRecorder,
        permitApi: VoiceDictationV2PermitApi = GatedPermitApi(),
    ) {
        val haptics = RecordingRaftHaptics()
        private val dictation = ThreadVoiceDictationHaptics(haptics)
        val controller =
            VoiceDictationV2Controller(
                permitApi = permitApi,
                streamConnector = VoiceDictationV2StreamClient { _, _ -> error("no socket in these tests") },
                scope = scope,
                audioRecorderProvider = { recorder },
            )

        fun frame() {
            val state = controller.state.value
            dictation.update(phase = state.phase, keptRecordings = state.keptRecordings)
            dictation.errorShown(state.error)
        }

        fun start() {
            controller.start(serverId = "srv-1", onComposerUpdate = {})
            frame()
        }
    }

    private class FixedRecorder(private val result: VoiceDictationAudioStartResult) : RaftVoiceDictationAudioRecorder {
        override suspend fun start(
            onPcmChunk: (ByteArray) -> Unit,
            onAudioLevel: (Float) -> Unit,
        ): VoiceDictationAudioStartResult = result

        override suspend fun stop() = Unit
    }

    /** A permit API whose answer the test releases. */
    private class GatedPermitApi : VoiceDictationV2PermitApi {
        val gate = CompletableDeferred<VoiceDictationV2PermitOutcome>()

        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome = gate.await()
    }

    private fun assertFailedStartPlaysOnlyTheFailureBuzz(
        micResult: VoiceDictationAudioStartResult,
        expectedError: VoiceDictationV2Error,
    ) = runTest {
        val rig = Rig(backgroundScope, FixedRecorder(micResult))
        rig.start()
        // Press-down: the session is connecting, the mic not yet confirmed. Nothing plays.
        assertEquals(VoiceDictationV2Phase.Connecting, rig.controller.state.value.phase)
        assertEquals(emptyList(), rig.haptics.played)

        runCurrent()
        rig.frame()
        assertEquals(VoiceDictationV2Phase.Idle, rig.controller.state.value.phase)
        assertEquals(expectedError, rig.controller.state.value.error)
        assertEquals(listOf("result(false)"), rig.haptics.played)
        // Later frames play nothing more.
        rig.frame()
        assertEquals(listOf("result(false)"), rig.haptics.played)
    }

    @Test
    fun permissionDeniedPlaysNoStartBuzzOnlyAFailure() =
        assertFailedStartPlaysOnlyTheFailureBuzz(
            VoiceDictationAudioStartResult.PermissionDenied,
            VoiceDictationV2Error.PermissionDenied,
        )

    @Test
    fun deviceUnavailablePlaysNoStartBuzzOnlyAFailure() =
        assertFailedStartPlaysOnlyTheFailureBuzz(
            VoiceDictationAudioStartResult.DeviceUnavailable,
            VoiceDictationV2Error.DeviceUnavailable,
        )

    @Test
    fun audioCaptureFailedPlaysNoStartBuzzOnlyAFailure() =
        assertFailedStartPlaysOnlyTheFailureBuzz(
            VoiceDictationAudioStartResult.Failed("hal_busy"),
            VoiceDictationV2Error.AudioCaptureFailed("hal_busy"),
        )

    @Test
    fun aPermitRefusedAfterListeningPlaysTheStartThenAFailure() = runTest {
        val permitApi = GatedPermitApi()
        val rig = Rig(backgroundScope, FixedRecorder(VoiceDictationAudioStartResult.Started), permitApi)
        rig.start()
        assertEquals(VoiceDictationV2Phase.Connecting, rig.controller.state.value.phase)
        assertEquals(emptyList(), rig.haptics.played)

        // The mic comes up: Listening, the waveform shows, the start buzz on that frame.
        runCurrent()
        rig.frame()
        assertEquals(VoiceDictationV2Phase.Listening, rig.controller.state.value.phase)
        assertEquals(listOf("threshold"), rig.haptics.played)

        // The permit is refused: it started, then failed. No stop buzz, since nothing was kept.
        val quota = VoiceDictationV2PermitFailure.QuotaExceeded(usedSeconds = 7200, limitSeconds = 7200)
        permitApi.gate.complete(VoiceDictationV2PermitOutcome.Refused(quota))
        runCurrent()
        rig.frame()
        assertEquals(VoiceDictationV2Phase.Idle, rig.controller.state.value.phase)
        assertEquals(VoiceDictationV2Error.PermitRefused(quota), rig.controller.state.value.error)
        assertEquals(listOf("threshold", "result(false)"), rig.haptics.played)
    }
}
