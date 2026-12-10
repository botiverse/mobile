import AVFAudio
import Foundation
import WebRTC
import shared

// The iOS half of a Codex Realtime voice call (#wg-mobile-sync:#480): the microphone, one WebRTC peer connection
// (WebRTC-SDK pod), the `oai-events` DataChannel, the audio session (interruptions end the call, route changes
// are reported) and the speaker toggle. Mirrors slock packages/web/src/features/agent/codexRealtimeCallClient.ts:
// the microphone first (open -> onMicReady), then, with the ICE servers the shared store fetched, the peer
// connection and the whole offer (createOffer -> onOfferReady; no trickle ICE). Everything runs on one serial
// queue, in order.

enum RaftIosCodexRealtime {
    /** The data channel Codex Realtime requires in the offer (web `oai-events`). */
    static let dataChannelLabel = "oai-events"

    /** The server-supplied TURN/STUN list as WebRTC ICE servers; empty stays empty (direct). */
    static func webRtcIceServers(_ servers: [CodexRealtimeIceServer]) -> [RTCIceServer] {
        servers.compactMap { server in
            guard !server.urls.isEmpty else { return nil }
            return RTCIceServer(urlStrings: server.urls, username: server.username, credential: server.credential)
        }
    }

    /** Unified Plan, gather once (no trickle), one bundle, as a browser peer connection. */
    static func configuration(_ servers: [CodexRealtimeIceServer]) -> RTCConfiguration {
        let configuration = RTCConfiguration()
        configuration.iceServers = webRtcIceServers(servers)
        configuration.sdpSemantics = .unifiedPlan
        configuration.continualGatheringPolicy = .gatherOnce
        configuration.bundlePolicy = .maxBundle
        configuration.rtcpMuxPolicy = .require
        return configuration
    }

    /** `connectionState` as far as the call cares; the in-between states say nothing. */
    static func connectionState(_ state: RTCPeerConnectionState) -> CodexRealtimeConnectionState? {
        switch state {
        case .connected: return .connected
        case .disconnected: return .disconnected
        case .failed: return .failed
        default: return nil
        }
    }

    /** Where the agent's voice plays, from the session's current outputs. */
    static func route(outputs: [AVAudioSession.Port]) -> CodexRealtimeAudioRoute {
        if outputs.contains(where: { [.bluetoothHFP, .bluetoothA2DP, .bluetoothLE].contains($0) }) { return .bluetooth }
        if outputs.contains(where: { [.headphones, .usbAudio, .lineOut].contains($0) }) { return .wiredheadset }
        if outputs.contains(.builtInReceiver) { return .earpiece }
        return .speaker
    }

    /** An interruption ends the call when it begins (a phone call, Siri, an alarm). */
    static func endsCall(interruption type: AVAudioSession.InterruptionType) -> Bool {
        type == .began
    }
}

/// Registered at launch (`iOSApp.init`) via `RaftIosCodexRealtimeTransport.install()`. One call at a time: a new
/// `open` closes the one before.
final class RaftIosCodexRealtimeTransport: NSObject, CodexRealtimeTransport, @unchecked Sendable {
    static let shared = RaftIosCodexRealtimeTransport()

    static func install() {
        CodexRealtimeTransportRegistry.shared.register(transport: shared)
    }

    fileprivate let queue = DispatchQueue(label: "build.raft.codex-realtime")
    private let lock = NSLock()
    private var active: RaftIosCodexRealtimeCall?
    fileprivate lazy var factory: RTCPeerConnectionFactory = {
        RTCInitializeSSL()
        return RTCPeerConnectionFactory()
    }()

    var isSupported: Bool { true }

    /// A call holds the microphone: the realtime socket stays up in the background (the server ends a call
    /// 5 s after its caller has no socket).
    var hasActiveCall: Bool {
        lock.lock()
        defer { lock.unlock() }
        return active != nil
    }

    func open(
        config: CodexRealtimeTransportConfig,
        listener: CodexRealtimeTransportListener
    ) -> CodexRealtimeTransportSession {
        let call = RaftIosCodexRealtimeCall(transport: self, config: config, listener: listener)
        lock.lock()
        let previous = active
        active = call
        lock.unlock()
        previous?.close()
        queue.async { call.takeMicrophone() }
        return call
    }

    /// Posted (on the transport's queue) when the active call is released, so the realtime lifecycle policy
    /// can close a socket it kept up in the background for the call.
    static let callEndedNotification = Notification.Name("build.raft.codex-realtime.call-ended")

    fileprivate func ended(_ call: RaftIosCodexRealtimeCall) {
        lock.lock()
        let wasActive = active === call
        if wasActive { active = nil }
        lock.unlock()
        if wasActive {
            NotificationCenter.default.post(name: Self.callEndedNotification, object: self)
        }
    }
}

private final class RaftIosCodexRealtimeCall: NSObject, CodexRealtimeTransportSession, RTCPeerConnectionDelegate,
    @unchecked Sendable
{
    private unowned let transport: RaftIosCodexRealtimeTransport
    private let config: CodexRealtimeTransportConfig
    private let listener: CodexRealtimeTransportListener

    // All on transport.queue.
    private var closed = false
    private var micReady = false
    private var offerSent = false
    private var muted: Bool
    private var speakerOn: Bool
    private var peerConnection: RTCPeerConnection?
    private var audioTrack: RTCAudioTrack?
    private var dataChannel: RTCDataChannel?
    private var gatherDone: (() -> Void)?
    private var observers: [NSObjectProtocol] = []
    private var lastRoute: CodexRealtimeAudioRoute?

    init(
        transport: RaftIosCodexRealtimeTransport,
        config: CodexRealtimeTransportConfig,
        listener: CodexRealtimeTransportListener
    ) {
        self.transport = transport
        self.config = config
        self.listener = listener
        self.muted = config.muted
        self.speakerOn = config.speakerOn
    }

    // MARK: Step 1 (web getUserMedia): permission and the audio session.

    func takeMicrophone() {
        guard !closed else { return }
        let session = AVAudioSession.sharedInstance()
        switch session.recordPermission {
        case .granted:
            activateAudio()
        case .denied:
            fail(.micpermission)
        default:
            session.requestRecordPermission { [weak self] granted in
                guard let self else { return }
                self.transport.queue.async {
                    guard !self.closed else { return }
                    if granted { self.activateAudio() } else { self.fail(.micpermission) }
                }
            }
        }
    }

    private func activateAudio() {
        let rtcSession = RTCAudioSession.sharedInstance()
        let configuration = RTCAudioSessionConfiguration.webRTC()
        configuration.category = AVAudioSession.Category.playAndRecord.rawValue
        configuration.mode = AVAudioSession.Mode.voiceChat.rawValue
        configuration.categoryOptions = [.allowBluetooth, .allowBluetoothA2DP]
        // The audio unit reconfigures the session with this when media starts.
        RTCAudioSessionConfiguration.setWebRTC(configuration)
        rtcSession.lockForConfiguration()
        var activated = true
        do {
            try rtcSession.setConfiguration(configuration, active: true)
        } catch {
            activated = false
        }
        rtcSession.unlockForConfiguration()
        guard activated else {
            // Another call (or app) holds the audio session.
            fail(.micbusy)
            return
        }
        guard AVAudioSession.sharedInstance().isInputAvailable else {
            fail(.micnone)
            return
        }
        observeAudioSession()
        applySpeaker()
        micReady = true
        listener.onMicReady()
    }

    // MARK: Step 2: the peer connection with the server's ICE servers, and the whole offer.

    func createOffer(iceServers: [CodexRealtimeIceServer], iceGatherTimeoutMs: Int64) {
        transport.queue.async { [self] in
            guard !closed else { return }
            guard micReady else {
                fail(.failed)
                return
            }
            let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
            guard let pc = transport.factory.peerConnection(
                with: RaftIosCodexRealtime.configuration(iceServers),
                constraints: constraints,
                delegate: self
            ) else {
                fail(.failed)
                return
            }
            peerConnection = pc
            let source = transport.factory.audioSource(with: constraints)
            let track = transport.factory.audioTrack(with: source, trackId: "raft-mic")
            track.isEnabled = !muted
            audioTrack = track
            let initial = RTCRtpTransceiverInit()
            initial.direction = .sendRecv
            guard pc.addTransceiver(with: track, init: initial) != nil else {
                fail(.failed)
                return
            }
            dataChannel = pc.dataChannel(forLabel: RaftIosCodexRealtime.dataChannelLabel, configuration: RTCDataChannelConfiguration())
            pc.offer(for: constraints) { [weak self] description, _ in
                guard let self else { return }
                self.transport.queue.async {
                    guard !self.closed else { return }
                    guard let description else {
                        self.fail(.failed)
                        return
                    }
                    pc.setLocalDescription(description) { [weak self] error in
                        guard let self else { return }
                        self.transport.queue.async {
                            guard !self.closed else { return }
                            if error != nil {
                                self.fail(.failed)
                            } else {
                                self.awaitGathering(timeoutMs: iceGatherTimeoutMs, servers: iceServers.count)
                            }
                        }
                    }
                }
            }
        }
    }

    /// Whole offer, no trickle: gathering complete, or what is there after the timeout (2 s; 3 s with TURN).
    private func awaitGathering(timeoutMs: Int64, servers: Int) {
        var finished = false
        let finish: (String) -> Void = { [weak self] how in
            guard let self, !finished, !self.closed else { return }
            finished = true
            self.gatherDone = nil
            guard let sdp = self.peerConnection?.localDescription?.sdp, !sdp.isEmpty else {
                self.fail(.failed)
                return
            }
            NSLog("[RaftCodexRealtime] offer_ready gathering=%@ iceServers=%ld", how, servers)
            self.offerSent = true
            self.listener.onOfferReady(sdp: sdp)
        }
        if peerConnection?.iceGatheringState == .complete {
            finish("complete")
            return
        }
        gatherDone = { finish("complete") }
        transport.queue.asyncAfter(deadline: .now() + .milliseconds(Int(timeoutMs))) { finish("timeout") }
    }

    func applyAnswer(sdp: String) {
        transport.queue.async { [self] in
            guard !closed, let pc = peerConnection else { return }
            pc.setRemoteDescription(RTCSessionDescription(type: .answer, sdp: sdp)) { [weak self] error in
                guard let self, error != nil else { return }
                self.transport.queue.async {
                    guard !self.closed else { return }
                    NSLog("[RaftCodexRealtime] answer_rejected")
                    self.listener.onConnectionState(state: .failed)
                }
            }
        }
    }

    func setMuted(muted: Bool) {
        transport.queue.async { [self] in
            self.muted = muted
            audioTrack?.isEnabled = !muted
        }
    }

    func setSpeakerOn(speakerOn: Bool) {
        transport.queue.async { [self] in
            self.speakerOn = speakerOn
            guard !closed, micReady else { return }
            applySpeaker()
        }
    }

    func close() {
        transport.queue.async { [self] in
            guard !closed else { return }
            closed = true
            release()
        }
    }

    // MARK: Audio session

    private func applySpeaker() {
        let rtcSession = RTCAudioSession.sharedInstance()
        rtcSession.lockForConfiguration()
        // A headset always wins: overriding to the speaker only applies to the built-in receiver route.
        try? rtcSession.overrideOutputAudioPort(speakerOn ? .speaker : .none)
        rtcSession.unlockForConfiguration()
        reportRoute()
    }

    private func reportRoute() {
        let outputs = AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portType)
        let route = RaftIosCodexRealtime.route(outputs: outputs)
        guard route != lastRoute else { return }
        lastRoute = route
        listener.onAudioRoute(route: route)
    }

    private func observeAudioSession() {
        let center = NotificationCenter.default
        let session = AVAudioSession.sharedInstance()
        observers = [
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: nil) {
                [weak self] note in
                guard
                    let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                    let type = AVAudioSession.InterruptionType(rawValue: raw),
                    RaftIosCodexRealtime.endsCall(interruption: type)
                else { return }
                guard let self else { return }
                self.transport.queue.async {
                    guard !self.closed else { return }
                    NSLog("[RaftCodexRealtime] audio_interrupted")
                    self.listener.onInterrupted()
                }
            },
            center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: nil) {
                [weak self] _ in
                guard let self else { return }
                self.transport.queue.async {
                    guard !self.closed else { return }
                    self.reportRoute()
                }
            },
            center.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: session, queue: nil) {
                [weak self] _ in
                guard let self else { return }
                self.transport.queue.async {
                    guard !self.closed else { return }
                    self.listener.onInterrupted()
                }
            },
        ]
    }

    // MARK: Ending

    private func fail(_ failure: CodexRealtimeOfferFailure) {
        guard !closed else { return }
        closed = true
        release()
        listener.onOfferFailed(failure: failure)
    }

    private func release() {
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
        gatherDone = nil
        dataChannel?.close()
        dataChannel = nil
        audioTrack?.isEnabled = false
        audioTrack = nil
        peerConnection?.close()
        peerConnection = nil
        if micReady {
            micReady = false
            let rtcSession = RTCAudioSession.sharedInstance()
            rtcSession.lockForConfiguration()
            try? rtcSession.overrideOutputAudioPort(.none)
            try? rtcSession.setActive(false)
            rtcSession.unlockForConfiguration()
        }
        transport.ended(self)
    }

    // MARK: RTCPeerConnectionDelegate (WebRTC's signaling thread; hop to the queue)

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCPeerConnectionState) {
        guard let mapped = RaftIosCodexRealtime.connectionState(newState) else { return }
        transport.queue.async { [self] in
            guard !closed, offerSent else { return }
            listener.onConnectionState(state: mapped)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {
        guard newState == .complete else { return }
        transport.queue.async { [self] in gatherDone?() }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {}
}
