import Foundation

/// The edges of `NWPath` updates that mean "the network is (newly) available" (#proj-mobile:#602):
/// unsatisfied → satisfied, or a satisfied path whose interface list changed. The first update only
/// sets the state (the app starts online without a signal, as Android's first callback is not a change).
struct RaftIosNetworkOnlineEdgeDetector {
    private var lastSatisfied: Bool?
    private var lastInterfaces: [String]?

    /// Returns the edge's reason (`satisfied` or `interfaces_changed`), or nil for no edge.
    mutating func update(satisfied: Bool, interfaces: [String]) -> String? {
        defer {
            lastSatisfied = satisfied
            lastInterfaces = satisfied ? interfaces : nil
        }
        guard let wasSatisfied = lastSatisfied else { return nil }
        guard satisfied else { return nil }
        if !wasSatisfied { return "satisfied" }
        if let previous = lastInterfaces, previous != interfaces { return "interfaces_changed" }
        return nil
    }
}

/// A change of the interface type a satisfied path routes over (Wi-Fi ⇄ cellular, wired), the first of
/// `NWPath.availableInterfaces` (#proj-mobile:#602): connections pooled on the previous interface are
/// stranded, so the transport's lanes are replaced. The first satisfied update only sets the state, an
/// unsatisfied update changes nothing (a return to the same interface is no change), and a secondary
/// interface coming or going (cellular attaching behind Wi-Fi) is not a change of the primary one.
struct RaftIosPrimaryInterfaceChangeDetector {
    private var lastPrimary: String?

    /// Returns `"<old>_to_<new>"` when the satisfied path's primary interface changed, else nil.
    mutating func update(satisfied: Bool, primaryInterface: String?) -> String? {
        guard satisfied, let primary = primaryInterface else { return nil }
        defer { lastPrimary = primary }
        guard let previous = lastPrimary, previous != primary else { return nil }
        return "\(previous)_to_\(primary)"
    }
}
