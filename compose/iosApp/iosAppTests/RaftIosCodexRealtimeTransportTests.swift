import AVFAudio
import UIKit
import WebRTC
import XCTest
import shared

/// The iOS Codex Realtime call transport's pure parts and registration (#wg-mobile-sync:#480).
final class RaftIosCodexRealtimeTransportTests: XCTestCase {
    func testNoIceServersStaysDirectAndTurnCredentialsCarryOver() {
        XCTAssertTrue(RaftIosCodexRealtime.configuration([]).iceServers.isEmpty)

        let configuration = RaftIosCodexRealtime.configuration([
            CodexRealtimeIceServer(
                urls: ["turn:turn.example.test:3478?transport=udp", "turns:turn.example.test:443"],
                username: "u1",
                credential: "c1"
            ),
            CodexRealtimeIceServer(urls: ["stun:stun.example.test:3478"], username: nil, credential: nil),
            CodexRealtimeIceServer(urls: [], username: nil, credential: nil),
        ])
        XCTAssertEqual(configuration.sdpSemantics, .unifiedPlan)
        XCTAssertEqual(configuration.continualGatheringPolicy, .gatherOnce)
        XCTAssertEqual(configuration.iceServers.count, 2)
        XCTAssertEqual(
            configuration.iceServers[0].urlStrings,
            ["turn:turn.example.test:3478?transport=udp", "turns:turn.example.test:443"]
        )
        XCTAssertEqual(configuration.iceServers[0].username, "u1")
        XCTAssertEqual(configuration.iceServers[0].credential, "c1")
        XCTAssertEqual(configuration.iceServers[1].urlStrings, ["stun:stun.example.test:3478"])
    }

    func testOnlyConnectedDisconnectedAndFailedReachTheCall() {
        XCTAssertEqual(RaftIosCodexRealtime.connectionState(.connected), .connected)
        XCTAssertEqual(RaftIosCodexRealtime.connectionState(.disconnected), .disconnected)
        XCTAssertEqual(RaftIosCodexRealtime.connectionState(.failed), .failed)
        XCTAssertNil(RaftIosCodexRealtime.connectionState(.new))
        XCTAssertNil(RaftIosCodexRealtime.connectionState(.connecting))
        XCTAssertNil(RaftIosCodexRealtime.connectionState(.closed))
    }

    func testAHeadsetWinsAndTheReceiverIsTheEarpiece() {
        XCTAssertEqual(RaftIosCodexRealtime.route(outputs: [.builtInSpeaker]), .speaker)
        XCTAssertEqual(RaftIosCodexRealtime.route(outputs: [.builtInReceiver]), .earpiece)
        XCTAssertEqual(RaftIosCodexRealtime.route(outputs: [.headphones]), .wiredheadset)
        XCTAssertEqual(RaftIosCodexRealtime.route(outputs: [.bluetoothHFP]), .bluetooth)
        XCTAssertEqual(RaftIosCodexRealtime.route(outputs: []), .speaker)
    }

    func testAnInterruptionEndsTheCallWhenItBegins() {
        XCTAssertTrue(RaftIosCodexRealtime.endsCall(interruption: .began))
        XCTAssertFalse(RaftIosCodexRealtime.endsCall(interruption: .ended))
    }

    func testTheTransportIsRegisteredAndSupported() {
        RaftIosCodexRealtimeTransport.install()
        XCTAssertTrue(CodexRealtimeTransportRegistry.shared.isSupported())
        XCTAssertTrue(CodexRealtimeTransportRegistry.shared.currentOrNull() === RaftIosCodexRealtimeTransport.shared)
        XCTAssertFalse(RaftIosCodexRealtimeTransport.shared.hasActiveCall)
    }

    func testACallKeepsTheRealtimeSocketUpInTheBackground() {
        let notificationCenter = NotificationCenter()
        let socket = KeptSocket()
        var callActive = true
        let policy = RaftIosRealtimeLifecyclePolicy(
            notificationCenter: notificationCenter,
            target: socket,
            keepConnectedInBackground: { callActive }
        )
        policy.install()

        notificationCenter.post(name: UIApplication.didEnterBackgroundNotification, object: nil)
        XCTAssertEqual(socket.disconnects, 0, "a call in progress keeps the socket")
        XCTAssertEqual(socket.diagnostics, ["enter_background_kept_for_call"])

        callActive = false
        notificationCenter.post(name: UIApplication.didEnterBackgroundNotification, object: nil)
        XCTAssertEqual(socket.disconnects, 1)
    }

    func testACallThatEndsInTheBackgroundClosesTheSocketThen() {
        let notificationCenter = NotificationCenter()
        let socket = KeptSocket()
        var callActive = true
        let policy = RaftIosRealtimeLifecyclePolicy(
            notificationCenter: notificationCenter,
            target: socket,
            keepConnectedInBackground: { callActive },
            callEndedNotification: RaftIosCodexRealtimeTransport.callEndedNotification
        )
        policy.install()

        notificationCenter.post(name: UIApplication.didEnterBackgroundNotification, object: nil)
        XCTAssertEqual(socket.disconnects, 0)

        callActive = false
        notificationCenter.post(name: RaftIosCodexRealtimeTransport.callEndedNotification, object: nil)
        XCTAssertEqual(socket.disconnects, 1, "the background policy applies once the call is over")
        XCTAssertEqual(socket.diagnostics, ["enter_background_kept_for_call", "call_ended_in_background"])

        notificationCenter.post(name: RaftIosCodexRealtimeTransport.callEndedNotification, object: nil)
        XCTAssertEqual(socket.disconnects, 1, "only once")
    }

    func testACallThatEndsInTheForegroundLeavesTheSocketAlone() {
        let notificationCenter = NotificationCenter()
        let socket = KeptSocket()
        var callActive = true
        let policy = RaftIosRealtimeLifecyclePolicy(
            notificationCenter: notificationCenter,
            target: socket,
            keepConnectedInBackground: { callActive },
            callEndedNotification: RaftIosCodexRealtimeTransport.callEndedNotification
        )
        policy.install()

        notificationCenter.post(name: UIApplication.didEnterBackgroundNotification, object: nil)
        notificationCenter.post(name: UIApplication.didBecomeActiveNotification, object: nil)
        callActive = false
        notificationCenter.post(name: RaftIosCodexRealtimeTransport.callEndedNotification, object: nil)
        XCTAssertEqual(socket.disconnects, 0)
    }
}

private final class KeptSocket: RaftIosRealtimeLifecycleTarget {
    var disconnects = 0
    var diagnostics: [String] = []

    func recordRealtimeLifecycle(_ event: String) {
        diagnostics.append(event)
    }

    func setRealtimeShellVisible(_ visible: Bool) {}

    func disconnectRealtimeForBackground() {
        disconnects += 1
    }

    func reconnectDisconnectedRealtime() {}
}
