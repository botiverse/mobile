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
