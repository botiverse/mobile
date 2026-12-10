@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import android.content.Context
import android.content.pm.PackageManager
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.CodexRealtimeConnectionState
import build.raft.app.data.CodexRealtimeIceServer
import build.raft.app.data.CodexRealtimeOfferFailure
import build.raft.app.data.CodexRealtimeTransport
import build.raft.app.data.CodexRealtimeTransportConfig
import build.raft.app.data.CodexRealtimeTransportListener
import build.raft.app.data.CodexRealtimeTransportRegistry
import build.raft.app.data.CodexRealtimeTransportSession
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CandidatePairChangeEvent
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.IceCandidateErrorEvent
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule

// The Android half of a Codex Realtime voice call (#wg-mobile-sync:#480): the microphone, one WebRTC peer
// connection (webrtc-sdk), the `oai-events` DataChannel, audio focus and routing, and the ongoing-call
// foreground service. Mirrors slock packages/web/src/features/agent/codexRealtimeCallClient.ts: no trickle
// ICE (the whole offer once gathering completes or times out), and with no ICE servers the offer carries
// host candidates only, as on the web. Two steps, as the web: the microphone (open -> onMicReady), then, with
// the ICE servers the store fetched, the peer connection and the offer (createOffer -> onOfferReady). Everything
// WebRTC runs on one thread, in order.

/** The data channel Codex Realtime requires in the offer (web `oai-events`). */
internal const val CODEX_REALTIME_DATA_CHANNEL_LABEL = "oai-events"

private const val LOG_TAG = "RaftCodexRealtime"

/** The permission bridge's answer, as the call store's offer failure. */
internal fun codexRealtimeOfferFailureOf(outcome: AndroidRecordAudioPermissionOutcome): CodexRealtimeOfferFailure? =
    when (outcome) {
        AndroidRecordAudioPermissionOutcome.Granted -> null
        AndroidRecordAudioPermissionOutcome.Denied,
        AndroidRecordAudioPermissionOutcome.NoForegroundActivity -> CodexRealtimeOfferFailure.MicPermission
    }

/** `connectionState` as far as the call cares; the in-between states say nothing. */
internal fun codexRealtimeConnectionStateOf(state: PeerConnection.PeerConnectionState?): CodexRealtimeConnectionState? =
    when (state) {
        PeerConnection.PeerConnectionState.CONNECTED -> CodexRealtimeConnectionState.Connected
        PeerConnection.PeerConnectionState.DISCONNECTED -> CodexRealtimeConnectionState.Disconnected
        PeerConnection.PeerConnectionState.FAILED -> CodexRealtimeConnectionState.Failed
        else -> null
    }

/** The server-supplied TURN/STUN list as WebRTC ICE servers; empty stays empty (direct). */
internal fun codexRealtimeWebRtcIceServers(servers: List<CodexRealtimeIceServer>): List<PeerConnection.IceServer> =
    servers.filter { it.urls.isNotEmpty() }.map { server ->
        PeerConnection.IceServer.builder(server.urls)
            .apply {
                server.username?.let { setUsername(it) }
                server.credential?.let { setPassword(it) }
            }
            .createIceServer()
    }

/** Unified Plan, gather once (no trickle, so later candidates go nowhere), as a browser peer connection. */
internal fun codexRealtimeRtcConfiguration(servers: List<CodexRealtimeIceServer>): PeerConnection.RTCConfiguration =
    PeerConnection.RTCConfiguration(codexRealtimeWebRtcIceServers(servers)).apply {
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
    }

/** Registers the transport; nothing loads until the first call. */
internal fun installAndroidCodexRealtimeTransport(context: Context) {
    CodexRealtimeTransportRegistry.register(AndroidCodexRealtimeTransport(context))
}

/**
 * Registered at app start ([RaftApplication]); WebRTC's native library loads on the first call only. One call
 * at a time: a new [open] closes the one before.
 */
internal class AndroidCodexRealtimeTransport(context: Context) : CodexRealtimeTransport {
    private val appContext = context.applicationContext
    private val webrtcThread = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "raft-codex-realtime") }
    private val scope = CoroutineScope(SupervisorJob() + webrtcThread.asCoroutineDispatcher())

    @Volatile
    private var active: Call? = null

    private var initialized = false

    override val isSupported: Boolean = true

    override fun open(
        config: CodexRealtimeTransportConfig,
        listener: CodexRealtimeTransportListener,
    ): CodexRealtimeTransportSession {
        val call = Call(config, listener)
        val previous = synchronized(this) { active.also { active = call } }
        previous?.close()
        call.step = scope.launch { call.takeMicrophone() }
        return call
    }

    /** The ongoing-call notification's Hang up. */
    fun requestHangUp() {
        active?.requestHangUp()
    }

    private fun ensureInitialized() {
        if (initialized) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
        )
        initialized = true
    }

    private inner class Call(
        private val config: CodexRealtimeTransportConfig,
        private val listener: CodexRealtimeTransportListener,
    ) : CodexRealtimeTransportSession {
        @Volatile
        private var closed = false

        @Volatile
        private var offerSent = false

        @Volatile
        private var muted = config.muted

        private var micReady = false
        private var audio: AndroidCodexRealtimeAudio? = null
        private var audioDeviceModule: JavaAudioDeviceModule? = null
        private var factory: PeerConnectionFactory? = null
        private var peerConnection: PeerConnection? = null
        private var audioSource: AudioSource? = null
        private var audioTrack: AudioTrack? = null
        private var dataChannel: DataChannel? = null
        private var serviceStarted = false
        private val gatheringComplete = CompletableDeferred<Unit>()

        /** The step in progress; cancelled by [close] so no WebRTC callback is waited on after release. */
        @Volatile
        var step: Job? = null

        /** Step 1 (web getUserMedia): the permission, the audio session and the foreground service. */
        suspend fun takeMicrophone() {
            val failure =
                runCatching { acquireMicrophone() }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    RaftAppLog.w(LOG_TAG, "mic_failed errorType=${error::class.simpleName}")
                    CodexRealtimeOfferFailure.Failed
                }
            when {
                closed -> release()
                failure != null -> fail(failure)
                else -> {
                    micReady = true
                    listener.onMicReady()
                }
            }
        }

        private suspend fun acquireMicrophone(): CodexRealtimeOfferFailure? {
            if (!appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) {
                return CodexRealtimeOfferFailure.MicNone
            }
            codexRealtimeOfferFailureOf(
                AndroidRecordAudioPermissionBridge.requestRecordAudioPermissionOutcome(appContext)
            )?.let { return it }
            if (closed) return null
            val router = AndroidCodexRealtimeAudio(appContext, listener)
            audio = router
            if (!router.start(config.speakerOn)) return CodexRealtimeOfferFailure.MicBusy
            serviceStarted = AndroidCodexRealtimeCallService.start(appContext)
            return null
        }

        override fun createOffer(iceServers: List<CodexRealtimeIceServer>, iceGatherTimeoutMs: Long) {
            step = scope.launch { offer(iceServers, iceGatherTimeoutMs) }
        }

        /** Step 2: the peer connection with the server's ICE servers, and the whole offer. */
        private suspend fun offer(iceServers: List<CodexRealtimeIceServer>, iceGatherTimeoutMs: Long) {
            if (closed) return
            if (!micReady) {
                fail(CodexRealtimeOfferFailure.Failed)
                return
            }
            val failure =
                runCatching { buildOffer(iceServers, iceGatherTimeoutMs) }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    RaftAppLog.w(LOG_TAG, "offer_failed errorType=${error::class.simpleName}")
                    CodexRealtimeOfferFailure.Failed
                }
            if (closed) {
                release()
                return
            }
            if (failure != null) {
                fail(failure)
                return
            }
            val sdp = peerConnection?.localDescription?.description
            if (sdp.isNullOrBlank()) {
                fail(CodexRealtimeOfferFailure.Failed)
                return
            }
            offerSent = true
            listener.onOfferReady(sdp)
        }

        /** Null when the offer is ready on [peerConnection]; otherwise why not. */
        private suspend fun buildOffer(
            iceServers: List<CodexRealtimeIceServer>,
            iceGatherTimeoutMs: Long,
        ): CodexRealtimeOfferFailure? {
            ensureInitialized()
            val adm =
                JavaAudioDeviceModule.builder(appContext)
                    .setUseHardwareAcousticEchoCanceler(true)
                    .setUseHardwareNoiseSuppressor(true)
                    .setAudioRecordErrorCallback(recordErrors)
                    .createAudioDeviceModule()
            audioDeviceModule = adm
            val createdFactory = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory()
            factory = createdFactory
            val pc =
                createdFactory.createPeerConnection(codexRealtimeRtcConfiguration(iceServers), observer)
                    ?: return CodexRealtimeOfferFailure.Failed
            peerConnection = pc
            val source = createdFactory.createAudioSource(MediaConstraints())
            audioSource = source
            val track = createdFactory.createAudioTrack("raft-mic", source)
            audioTrack = track
            track.setEnabled(!muted)
            pc.addTransceiver(
                track,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV),
            ) ?: return CodexRealtimeOfferFailure.Failed
            dataChannel = pc.createDataChannel(CODEX_REALTIME_DATA_CHANNEL_LABEL, DataChannel.Init())
            val offer = pc.awaitSdp { observer -> this.createOffer(observer, MediaConstraints()) }
                ?: return CodexRealtimeOfferFailure.Failed
            if (!pc.awaitSet { observer -> this.setLocalDescription(observer, offer) }) {
                return CodexRealtimeOfferFailure.Failed
            }
            // Whole offer, no trickle: gathering complete, or what is there after the timeout (web: 2 s; 3 s
            // with TURN, so relay candidates make it in).
            val complete = withTimeoutOrNull(iceGatherTimeoutMs) { gatheringComplete.await() } != null
            RaftAppLog.d(
                LOG_TAG,
                "offer_ready gathering=${if (complete) "complete" else "timeout"} iceServers=${iceServers.size}"
            )
            return null
        }

        private fun fail(failure: CodexRealtimeOfferFailure) {
            release()
            listener.onOfferFailed(failure)
        }

        override fun applyAnswer(sdp: String) {
            scope.launch {
                val pc = peerConnection ?: return@launch
                if (closed) return@launch
                val applied =
                    runCatching {
                        pc.awaitSet { observer ->
                            setRemoteDescription(observer, SessionDescription(SessionDescription.Type.ANSWER, sdp))
                        }
                    }.getOrDefault(false)
                if (!applied && !closed) {
                    RaftAppLog.w(LOG_TAG, "answer_rejected")
                    listener.onConnectionState(CodexRealtimeConnectionState.Failed)
                }
            }
        }

        override fun setMuted(muted: Boolean) {
            this.muted = muted
            scope.launch { if (!closed) audioTrack?.setEnabled(!muted) }
        }

        override fun setSpeakerOn(speakerOn: Boolean) {
            scope.launch { if (!closed) audio?.setSpeakerOn(speakerOn) }
        }

        override fun close() {
            if (closed) return
            closed = true
            synchronized(this@AndroidCodexRealtimeTransport) {
                if (active === this) active = null
            }
            scope.launch {
                step?.cancel()
                release()
            }
        }

        fun requestHangUp() {
            if (!closed) listener.onHangUpRequested()
        }

        private fun release() {
            runCatching { dataChannel?.unregisterObserver() }
            runCatching { dataChannel?.dispose() }
            dataChannel = null
            runCatching { peerConnection?.dispose() }
            peerConnection = null
            runCatching { audioTrack?.dispose() }
            audioTrack = null
            runCatching { audioSource?.dispose() }
            audioSource = null
            runCatching { factory?.dispose() }
            factory = null
            runCatching { audioDeviceModule?.release() }
            audioDeviceModule = null
            audio?.stop()
            audio = null
            if (serviceStarted) {
                serviceStarted = false
                AndroidCodexRealtimeCallService.stop(appContext)
            }
        }

        private val recordErrors =
            object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(message: String?) = micFailed("init")

                override fun onWebRtcAudioRecordStartError(
                    code: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                    message: String?,
                ) = micFailed("start_${code?.name?.lowercase() ?: "unknown"}")

                override fun onWebRtcAudioRecordError(message: String?) = micFailed("record")
            }

        private fun micFailed(kind: String) {
            RaftAppLog.w(LOG_TAG, "mic_error kind=$kind offerSent=$offerSent")
            // The recorder starts once media connects, after the offer: the call goes on without the mic.
            if (!closed) listener.onMicLost()
        }

        private val observer =
            object : PeerConnection.Observer {
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    RaftAppLog.d(LOG_TAG, "connection_state state=${newState?.name?.lowercase()}")
                    val mapped = codexRealtimeConnectionStateOf(newState) ?: return
                    if (!closed && offerSent) listener.onConnectionState(mapped)
                }

                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                    if (state == PeerConnection.IceGatheringState.COMPLETE) gatheringComplete.complete(Unit)
                }

                override fun onIceCandidateError(event: IceCandidateErrorEvent?) {
                    RaftAppLog.d(LOG_TAG, "ice_candidate_error code=${event?.errorCode}")
                }

                override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit

                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit

                override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

                override fun onIceCandidate(candidate: IceCandidate?) = Unit

                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit

                override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent?) = Unit

                override fun onAddStream(stream: MediaStream?) = Unit

                override fun onRemoveStream(stream: MediaStream?) = Unit

                override fun onDataChannel(channel: DataChannel?) = Unit

                override fun onRenegotiationNeeded() = Unit

                override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) = Unit
            }
    }
}

private suspend fun PeerConnection.awaitSdp(
    start: PeerConnection.(SdpObserver) -> Unit,
): SessionDescription? =
    suspendCancellableCoroutine { continuation ->
        start(
            object : SdpObserver {
                override fun onCreateSuccess(description: SessionDescription?) {
                    if (continuation.isActive) continuation.resume(description)
                }

                override fun onCreateFailure(error: String?) {
                    RaftAppLog.w(LOG_TAG, "create_offer_failed")
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onSetSuccess() = Unit

                override fun onSetFailure(error: String?) = Unit
            }
        )
    }

private suspend fun PeerConnection.awaitSet(start: PeerConnection.(SdpObserver) -> Unit): Boolean =
    suspendCancellableCoroutine { continuation ->
        start(
            object : SdpObserver {
                override fun onSetSuccess() {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onSetFailure(error: String?) {
                    RaftAppLog.w(LOG_TAG, "set_description_failed")
                    if (continuation.isActive) continuation.resume(false)
                }

                override fun onCreateSuccess(description: SessionDescription?) = Unit

                override fun onCreateFailure(error: String?) = Unit
            }
        )
    }
