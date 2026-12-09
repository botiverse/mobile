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
