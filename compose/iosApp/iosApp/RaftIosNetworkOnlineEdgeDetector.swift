import Foundation

/// The interface types a route really changes with: Wi-Fi, cellular, wired. `other` (a VPN's utun, a
/// hotspot bridge) and `loopback` come and go without the device changing network, so they are ignored.
let raftIosRoutedInterfaceTypes: Set<String> = ["wifi", "cellular", "wired"]

/// The edges of `NWPath` updates that mean "the network is (newly) available" (#proj-mobile:#602):
/// unsatisfied → satisfied, or a satisfied path whose routed interfaces (`raftIosRoutedInterfaceTypes`)
/// changed. The first update only sets the state (the app starts online without a signal, as Android's
/// first callback is not a change).
struct RaftIosNetworkOnlineEdgeDetector {
    private var lastSatisfied: Bool?
    private var lastInterfaces: [String]?

    /// Returns the edge's reason (`satisfied` or `interfaces_changed`), or nil for no edge.
    mutating func update(satisfied: Bool, interfaces allInterfaces: [String]) -> String? {
        let interfaces = allInterfaces.filter { raftIosRoutedInterfaceTypes.contains($0) }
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

/// A change of the interface type a satisfied path routes over (Wi-Fi ⇄ cellular, wired): the first
/// routed type (`raftIosRoutedInterfaceTypes`) of `NWPath.availableInterfaces` (#proj-mobile:#602).
/// Connections pooled on the previous interface are stranded, so the transport's lanes are replaced.
///
/// The detector compares against the interface the lanes were last built for (`primaryInEffect`), set
/// only by `recycled(for:)` once a recycle really ran. A recycle skipped because the path went
/// unsatisfied before its debounce ended is therefore not lost: the next satisfied update reports the
/// change again. The first satisfied update only sets the state; a return to the same interface, a
/// secondary interface coming or going (cellular attaching behind Wi-Fi), or `other` / `loopback` churn
/// (a VPN, a hotspot) is no change.
struct RaftIosPrimaryInterfaceChangeDetector {
    private(set) var primaryInEffect: String?

    /// The satisfied path's primary routed interface, from its interface types in preference order.
    static func primary(of interfaces: [String]) -> String? {
        interfaces.first { raftIosRoutedInterfaceTypes.contains($0) }
    }

    /// Returns `"<in effect>_to_<new>"` while the satisfied path's primary interface differs from the one
    /// the lanes were built for, else nil.
    mutating func update(satisfied: Bool, primaryInterface: String?) -> String? {
        guard satisfied, let primary = primaryInterface else { return nil }
        guard let inEffect = primaryInEffect else {
            primaryInEffect = primary
            return nil
        }
        return inEffect == primary ? nil : "\(inEffect)_to_\(primary)"
    }

    /// The lanes were replaced for `primary`.
    mutating func recycled(for primary: String) {
        primaryInEffect = primary
    }
}
