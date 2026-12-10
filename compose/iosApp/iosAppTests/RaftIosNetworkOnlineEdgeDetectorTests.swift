import XCTest

/// #proj-mobile:#602: the iOS host posts "network available" only on these edges, never per path update.
final class RaftIosNetworkOnlineEdgeDetectorTests: XCTestCase {
    func testFirstUpdateOnlySetsTheState() {
        var detector = RaftIosNetworkOnlineEdgeDetector()
        XCTAssertNil(detector.update(satisfied: true, interfaces: ["wifi"]))
    }

    func testUnsatisfiedToSatisfiedIsAnEdge() {
        var detector = RaftIosNetworkOnlineEdgeDetector()
        _ = detector.update(satisfied: false, interfaces: [])
        XCTAssertEqual(detector.update(satisfied: true, interfaces: ["cellular"]), "satisfied")
    }

    func testInterfaceChangeOnASatisfiedPathIsAnEdge() {
        var detector = RaftIosNetworkOnlineEdgeDetector()
        _ = detector.update(satisfied: true, interfaces: ["wifi"])
        XCTAssertEqual(detector.update(satisfied: true, interfaces: ["cellular"]), "interfaces_changed")
    }

    func testRepeatsAndOtherFlipsAreNotEdges() {
        var detector = RaftIosNetworkOnlineEdgeDetector()
        _ = detector.update(satisfied: true, interfaces: ["wifi"])
        // Same path again (e.g. an expensive/constrained flip): nothing.
        XCTAssertNil(detector.update(satisfied: true, interfaces: ["wifi"]))
        // Going offline is not an online edge.
        XCTAssertNil(detector.update(satisfied: false, interfaces: []))
        XCTAssertNil(detector.update(satisfied: false, interfaces: []))
        XCTAssertEqual(detector.update(satisfied: true, interfaces: ["wifi"]), "satisfied")
    }
}

/// #proj-mobile:#602: the transport's lanes are replaced only when the primary interface type changes.
final class RaftIosPrimaryInterfaceChangeDetectorTests: XCTestCase {
    func testFirstSatisfiedUpdateOnlySetsTheState() {
        var detector = RaftIosPrimaryInterfaceChangeDetector()
        XCTAssertNil(detector.update(satisfied: true, primaryInterface: "wifi"))
        XCTAssertEqual(detector.primaryInEffect, "wifi")
    }

    func testWifiToCellularIsAChangeUntilTheLanesWereRecycled() {
        var detector = RaftIosPrimaryInterfaceChangeDetector()
        _ = detector.update(satisfied: true, primaryInterface: "wifi")
        XCTAssertEqual(detector.update(satisfied: true, primaryInterface: "cellular"), "wifi_to_cellular")
        XCTAssertEqual(detector.update(satisfied: true, primaryInterface: "cellular"), "wifi_to_cellular")
        detector.recycled(for: "cellular")
        XCTAssertNil(detector.update(satisfied: true, primaryInterface: "cellular"))
    }

    func testASkippedRecycleIsReportedAgainOnTheNextSatisfiedUpdate() {
        var detector = RaftIosPrimaryInterfaceChangeDetector()
        _ = detector.update(satisfied: true, primaryInterface: "wifi")
        XCTAssertEqual(detector.update(satisfied: true, primaryInterface: "cellular"), "wifi_to_cellular")
        // The debounced recycle found the path unsatisfied and did not run (no recycled(for:)).
        XCTAssertNil(detector.update(satisfied: false, primaryInterface: nil))
        XCTAssertEqual(detector.update(satisfied: true, primaryInterface: "cellular"), "wifi_to_cellular")
    }

    func testOfflineAndBackOnTheSameInterfaceIsNoChange() {
        var detector = RaftIosPrimaryInterfaceChangeDetector()
        _ = detector.update(satisfied: true, primaryInterface: "wifi")
        XCTAssertNil(detector.update(satisfied: false, primaryInterface: nil))
        XCTAssertNil(detector.update(satisfied: true, primaryInterface: "wifi"))
    }

    func testVpnAndLoopbackAreNotThePrimaryInterface() {
        XCTAssertEqual(RaftIosPrimaryInterfaceChangeDetector.primary(of: ["other", "wifi", "cellular"]), "wifi")
        XCTAssertEqual(RaftIosPrimaryInterfaceChangeDetector.primary(of: ["loopback", "cellular"]), "cellular")
        XCTAssertNil(RaftIosPrimaryInterfaceChangeDetector.primary(of: ["other"]))
    }
}

final class RaftIosNetworkOnlineEdgeDetectorRoutedInterfaceTests: XCTestCase {
    func testVpnOrHotspotChurnIsNotAnEdge() {
        var detector = RaftIosNetworkOnlineEdgeDetector()
        _ = detector.update(satisfied: true, interfaces: ["wifi"])
        XCTAssertNil(detector.update(satisfied: true, interfaces: ["other", "wifi"]))
        XCTAssertNil(detector.update(satisfied: true, interfaces: ["wifi", "loopback"]))
        XCTAssertEqual(detector.update(satisfied: true, interfaces: ["other", "cellular"]), "interfaces_changed")
    }
}
