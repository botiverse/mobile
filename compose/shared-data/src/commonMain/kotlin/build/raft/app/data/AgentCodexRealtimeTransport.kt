package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.concurrent.Volatile

// The platform half of a Codex Realtime voice call (#wg-mobile-sync:#480): microphone, WebRTC peer
// connection, audio session/routing and interruptions. Android (webrtc-sdk) and iOS (Swift, WebRTC-SDK pod)
// register an implementation at startup; desktop registers none, so it never offers a call. Mirrors what
// packages/web/src/features/agent/codexRealtimeCallClient.ts does in the browser. Plain callbacks (no
// suspend) so Swift can implement it.

/** Why no offer could be made: the microphone (web `MicBlocked`) or anything else. */
@RaftCoreInternalApi
enum class CodexRealtimeOfferFailure {
    /** The person or the system refused the microphone. */
    MicPermission,
    /** Another app holds the microphone. */
    MicBusy,
    /** No microphone (or no audio track). */
    MicNone,
    /** The peer connection or the offer failed. */
    Failed,
}

/** The peer connection's `connectionState`, as far as the call cares. */
@RaftCoreInternalApi
enum class CodexRealtimeConnectionState {
    Connected,
    /** Media stopped flowing; ICE may still recover. */
    Disconnected,
    /** ICE gave up (or the answer could not be applied). */
    Failed,
}

/** Where the agent's voice plays. */
@RaftCoreInternalApi
enum class CodexRealtimeAudioRoute {
    Speaker,
    Earpiece,
    WiredHeadset,
    Bluetooth,
}

/** How the microphone and the audio start. */
@RaftCoreInternalApi
data class CodexRealtimeTransportConfig(
    val muted: Boolean = false,
    val speakerOn: Boolean = true,
)

/**
 * Callbacks from the transport, on any thread, in order. After [CodexRealtimeTransportSession.close] none
 * matter (the store ignores them).
 */
@RaftCoreInternalApi
interface CodexRealtimeTransportListener {
    /** The microphone is granted and the audio session is the call's: ask for ICE servers, then [CodexRealtimeTransportSession.createOffer]. */
    fun onMicReady()

    /** The whole offer (ICE gathered, or the gather timeout passed) is ready. */
    fun onOfferReady(sdp: String)

    /** No microphone, or no offer: nothing was sent anywhere. */
    fun onOfferFailed(failure: CodexRealtimeOfferFailure)

    fun onConnectionState(state: CodexRealtimeConnectionState)

    /** The microphone stopped sending during the call (the call goes on). */
    fun onMicLost()

    fun onAudioRoute(route: CodexRealtimeAudioRoute)

    /** A phone call or another app took the audio session / focus: the call ends. */
    fun onInterrupted()

    /** The person hung up outside the call card (the ongoing-call notification's Hang up). */
    fun onHangUpRequested()
}

/** One call's media. */
@RaftCoreInternalApi
interface CodexRealtimeTransportSession {
    /**
     * After [CodexRealtimeTransportListener.onMicReady]: builds the peer connection with [iceServers] (empty: no
     * `iceServers` at all, direct), the microphone track and the `oai-events` DataChannel (Codex Realtime requires
     * it in the offer), waits for gathering (at most [iceGatherTimeoutMs]) and reports the offer.
     */
    fun createOffer(iceServers: List<CodexRealtimeIceServer>, iceGatherTimeoutMs: Long)

    /** Applies the OpenAI answer; a failure is reported as [CodexRealtimeConnectionState.Failed]. */
    fun applyAnswer(sdp: String)

    fun setMuted(muted: Boolean)

    /** Speaker on, or back to the earpiece (a connected headset always wins). */
    fun setSpeakerOn(speakerOn: Boolean)

    /** Stops the microphone, closes the peer connection, gives back the audio session. Idempotent. */
    fun close()
}

/** A platform's WebRTC call transport. */
@RaftCoreInternalApi
interface CodexRealtimeTransport {
    val isSupported: Boolean

    /**
     * Asks for the microphone and takes the audio session, then reports [CodexRealtimeTransportListener.onMicReady]
     * (or [CodexRealtimeTransportListener.onOfferFailed]). Returns at once. The web does the same: getUserMedia,
     * then the ICE servers, then the peer connection.
     */
    fun open(config: CodexRealtimeTransportConfig, listener: CodexRealtimeTransportListener): CodexRealtimeTransportSession
}

/** The transport the app registered at startup (none on desktop). */
@RaftCoreInternalApi
object CodexRealtimeTransportRegistry {
    @Volatile
    private var current: CodexRealtimeTransport? = null

    fun register(transport: CodexRealtimeTransport) {
        current = transport
    }

    fun unregister() {
        current = null
    }

    fun currentOrNull(): CodexRealtimeTransport? = current

    /** The client gate for the Call button: a supported transport is registered. */
    fun isSupported(): Boolean = current?.isSupported == true
}
