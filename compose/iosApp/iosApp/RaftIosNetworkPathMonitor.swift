import Foundation
import Network

/// task #191: records OS network-path changes (Wi-Fi ⇄ cellular, offline, expensive/constrained)
/// into raft-diagnostics.jsonl so a "connection feels flaky" report can be lined up against
/// network switches.
///
/// #proj-mobile:#602: it is also the iOS host's network-available signal, the one Android posts from
/// `ConnectivityManager.onAvailable`: an unsatisfied → satisfied edge, or a satisfied path whose
/// interfaces changed (Wi-Fi ⇄ cellular, a VPN), posts an authoritative online event to shared
/// (`raftPostIosHostNetworkOnline`), debounced by `onlineDebounceSeconds` and only if the path is
/// still satisfied then. Other updates (expensive/constrained flips, repeats) post nothing.
///
/// A change of the primary interface type (Wi-Fi ⇄ cellular, wired) also replaces the transport's
/// connection lanes (`raftRefreshIosConnectionsForNetworkChange`), debounced the same way: connections
/// pooled on the previous interface are stranded, and NSURLSession would hand them to the next request.
final class RaftIosNetworkPathMonitor {
    static let shared = RaftIosNetworkPathMonitor()

    /// A path flaps while Wi-Fi associates or a VPN comes up: one signal once it has settled.
    static let onlineDebounceSeconds: TimeInterval = 1.0

    private let queue = DispatchQueue(label: "build.raft.network-path-monitor")
    private var monitor: NWPathMonitor?
    private var lastSignature: String?
    private var lastChangeUptime: TimeInterval?
    private var onlineEdges = RaftIosNetworkOnlineEdgeDetector()
    private var pendingOnline: DispatchWorkItem?
    private var primaryInterfaceChanges = RaftIosPrimaryInterfaceChangeDetector()
    private var pendingRecycle: DispatchWorkItem?
    private var currentPathSatisfied = false

    private init() {}

    func start() {
        queue.async { [weak self] in
            guard let self, self.monitor == nil else { return }
            let monitor = NWPathMonitor()
            monitor.pathUpdateHandler = { [weak self] path in
                self?.handle(path)
            }
            self.monitor = monitor
            monitor.start(queue: self.queue)
        }
    }

    // Runs on `queue` (the monitor's callback queue).
    private func handle(_ path: NWPath) {
        let satisfied = path.status == .satisfied
        currentPathSatisfied = satisfied
        let interfaces = Self.interfaceNames(of: path)
        if let reason = onlineEdges.update(
            satisfied: satisfied,
            interfaces: interfaces
        ) {
            scheduleOnline(reason: reason)
        }
        if let change = primaryInterfaceChanges.update(satisfied: satisfied, primaryInterface: interfaces.first) {
            scheduleConnectionRecycle(change: change)
        }
        let signature = Self.signature(of: path)
        guard signature != lastSignature else { return }
        let now = ProcessInfo.processInfo.systemUptime
        let sinceLastMs = lastChangeUptime.map { String(Int(((now - $0) * 1000).rounded())) } ?? "none"
        let previous = lastSignature == nil ? "none" : "changed"
        lastSignature = signature
        lastChangeUptime = now
        RaftIosDiagnosticsRecordWithContext(
            path.status == .satisfied ? "info" : "warn",
            "SlockIosNetworkPath",
            "network_path_update \(signature) previous=\(previous) sinceLastChangeMs=\(sinceLastMs)",
            0,
            false,
            true
        )
    }

    // Runs on `queue`. A newer edge replaces a pending one; the post happens on the main thread, as
    // Android's does, and only if the path is still satisfied when the debounce ends.
    private func scheduleOnline(reason: String) {
        pendingOnline?.cancel()
        let item = DispatchWorkItem { [weak self] in
            guard let self, self.currentPathSatisfied else { return }
            self.pendingOnline = nil
            DispatchQueue.main.async {
                RaftIosHostNetworkStatusKt.raftPostIosHostNetworkOnline(source: "ios_path_\(reason)")
            }
            RaftIosDiagnosticsRecordWithContext(
                "info",
                "SlockIosNetworkPath",
                "network_path_online_posted reason=\(reason)",
                0,
                false,
                true
            )
        }
        pendingOnline = item
        queue.asyncAfter(deadline: .now() + Self.onlineDebounceSeconds, execute: item)
    }

    // Runs on `queue`. Debounced like the online post; a newer change replaces a pending one.
    private func scheduleConnectionRecycle(change: String) {
        pendingRecycle?.cancel()
        let item = DispatchWorkItem { [weak self] in
            guard let self, self.currentPathSatisfied else { return }
            self.pendingRecycle = nil
            DispatchQueue.main.async {
                RaftIosHostNetworkStatusKt.raftRefreshIosConnectionsForNetworkChange(reason: "ios_path_\(change)")
            }
            RaftIosDiagnosticsRecordWithContext(
                "info",
                "SlockIosNetworkPath",
                "network_path_connections_recycled change=\(change)",
                0,
                false,
                true
            )
        }
        pendingRecycle = item
        queue.asyncAfter(deadline: .now() + Self.onlineDebounceSeconds, execute: item)
    }

    static func interfaceNames(of path: NWPath) -> [String] {
        path.availableInterfaces.map { interface -> String in
            switch interface.type {
            case .wifi: return "wifi"
            case .cellular: return "cellular"
            case .wiredEthernet: return "wired"
            case .loopback: return "loopback"
            case .other: return "other"
            @unknown default: return "unknown"
            }
        }
    }

    static func signature(of path: NWPath) -> String {
        let status: String
        switch path.status {
        case .satisfied: status = "satisfied"
        case .unsatisfied: status = "unsatisfied"
        case .requiresConnection: status = "requires_connection"
        @unknown default: status = "unknown"
        }
        let interfaces = interfaceNames(of: path)
        return "status=\(status) interfaces=\(interfaces.isEmpty ? "none" : interfaces.joined(separator: ",")) " +
            "expensive=\(path.isExpensive) constrained=\(path.isConstrained)"
    }
}
