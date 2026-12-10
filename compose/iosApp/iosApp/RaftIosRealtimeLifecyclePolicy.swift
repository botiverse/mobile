import Foundation
import UIKit

/// Socket-side primitives the realtime lifecycle policy drives. `RaftIosRealtimeHost` implements them
/// on its serial queue; tests use a fake socket.
protocol RaftIosRealtimeLifecycleTarget: AnyObject {
    /// Writes one lifecycle diagnostics line through the host's `record` path.
    func recordRealtimeLifecycle(_ event: String)
    /// Publishes shell visibility (`show` / `hide`) to shared.
    func setRealtimeShellVisible(_ visible: Bool)
    /// Closes every socket but keeps its session so it can reconnect on return.
    func disconnectRealtimeForBackground()
    /// Reopens every socket that is `.disconnected` and still has a session.
    func reconnectDisconnectedRealtime()
}

/// Maps UIApplication lifecycle notifications onto realtime host actions.
///
/// `willResignActive` also fires while the app stays in the foreground (Control Center, the app
/// switcher, call banners, permission alerts). It only hides the shell, so read position does not
/// advance while the app is covered; the socket stays up. The socket closes on
/// `didEnterBackground`, except during an agent voice call (`keepConnectedInBackground`): the call keeps the
/// app running in the background (audio), and the server ends a call 5 s after its caller has no socket. When that
/// call ends while the app is still in the background (`callEndedNotification`), the background policy applies
/// then: the socket closes at once instead of when iOS suspends the app.
/// `didBecomeActive` reconnects closed sockets and shows the shell again.
final class RaftIosRealtimeLifecyclePolicy {
    static let resignActiveEvent = "resign_active"
    static let enterBackgroundEvent = "enter_background"
    static let enterBackgroundKeptForCallEvent = "enter_background_kept_for_call"
    static let callEndedInBackgroundEvent = "call_ended_in_background"

    private let notificationCenter: NotificationCenter
    private weak var target: RaftIosRealtimeLifecycleTarget?
    private let keepConnectedInBackground: () -> Bool
    private let callEndedNotification: Notification.Name?
    private var observerTokens: [NSObjectProtocol] = []
    private let stateLock = NSLock()
    /// In the background with the socket kept up for a call (cleared when the app comes back).
    private var keptForCall = false

    init(
        notificationCenter: NotificationCenter,
        target: RaftIosRealtimeLifecycleTarget,
        keepConnectedInBackground: @escaping () -> Bool = { false },
        callEndedNotification: Notification.Name? = nil
    ) {
        self.notificationCenter = notificationCenter
        self.target = target
        self.keepConnectedInBackground = keepConnectedInBackground
        self.callEndedNotification = callEndedNotification
    }

    /// Idempotent. Observers run synchronously on the posting thread; the target hops to its own queue.
    func install() {
        guard observerTokens.isEmpty else { return }
        observerTokens = [
            notificationCenter.addObserver(
                forName: UIApplication.willResignActiveNotification,
                object: nil,
                queue: nil
            ) { [weak self] _ in
                self?.handleResignActive()
            },
            notificationCenter.addObserver(
                forName: UIApplication.didEnterBackgroundNotification,
                object: nil,
                queue: nil
            ) { [weak self] _ in
                self?.handleEnterBackground()
            },
            notificationCenter.addObserver(
                forName: UIApplication.didBecomeActiveNotification,
                object: nil,
                queue: nil
            ) { [weak self] _ in
                self?.handleBecomeActive()
            },
        ]
        if let callEndedNotification {
            observerTokens.append(
                notificationCenter.addObserver(forName: callEndedNotification, object: nil, queue: nil) {
                    [weak self] _ in
                    self?.handleCallEnded()
                }
            )
        }
    }

    deinit {
        observerTokens.forEach(notificationCenter.removeObserver)
    }

    private func handleResignActive() {
        guard let target else { return }
        target.recordRealtimeLifecycle(Self.resignActiveEvent)
        target.setRealtimeShellVisible(false)
    }

    private func handleEnterBackground() {
        guard let target else { return }
        if keepConnectedInBackground() {
            setKeptForCall(true)
            target.recordRealtimeLifecycle(Self.enterBackgroundKeptForCallEvent)
            return
        }
        setKeptForCall(false)
        target.recordRealtimeLifecycle(Self.enterBackgroundEvent)
        target.disconnectRealtimeForBackground()
    }

    /// The call that kept the socket up ended while the app is still in the background: close it now.
    private func handleCallEnded() {
        guard let target else { return }
        stateLock.lock()
        let wasKept = keptForCall
        let closeNow = wasKept && !keepConnectedInBackground()
        if closeNow { keptForCall = false }
        stateLock.unlock()
        guard closeNow else { return }
        target.recordRealtimeLifecycle(Self.callEndedInBackgroundEvent)
        target.disconnectRealtimeForBackground()
    }

    private func setKeptForCall(_ kept: Bool) {
        stateLock.lock()
        keptForCall = kept
        stateLock.unlock()
    }

    private func handleBecomeActive() {
        guard let target else { return }
        setKeptForCall(false)
        target.reconnectDisconnectedRealtime()
        target.setRealtimeShellVisible(true)
    }
}
