import UIKit
import XCTest

final class RaftIosArtifactWindowContractTests: XCTestCase {
    override func setUp() {
        super.setUp()
        RaftIosArtifactWindowRegistry.resetForTests()
    }

    override func tearDown() {
        RaftIosArtifactWindowRegistry.resetForTests()
        super.tearDown()
    }

    func testSupportsStandaloneWindowRequiresMultipleScenesAndPadOrMac() {
        XCTAssertTrue(
            RaftIosArtifactWindowContract.supportsStandaloneWindow(
                supportsMultipleScenes: true,
                idiom: .pad,
                isAppOnMac: false
            )
        )
        XCTAssertTrue(
            RaftIosArtifactWindowContract.supportsStandaloneWindow(
                supportsMultipleScenes: true,
                idiom: .phone,
                isAppOnMac: true
            )
        )
        // iPhone Duo reports supportsMultipleScenes == true, must stay disabled (#4484).
        XCTAssertFalse(
            RaftIosArtifactWindowContract.supportsStandaloneWindow(
                supportsMultipleScenes: true,
                idiom: .phone,
                isAppOnMac: false
            )
        )
        XCTAssertFalse(
            RaftIosArtifactWindowContract.supportsStandaloneWindow(
                supportsMultipleScenes: false,
                idiom: .pad,
                isAppOnMac: false
            )
        )
    }

    func testCanonicalUriRoundTripsSpecialCharactersAndTrimsEnvSlash() {
        let target = RaftIosArtifactWindowTarget(
            environmentId: "  https://api.raft.build/api/// ",
            accountId: "user/1+a",
            serverId: "srv 42",
            artifactId: "shortId",
            canonicalArtifactId: "pt_c82e597f-5434-4741-909b-d1c8a7a531c8",
            artifactVersion: 3,
            conversationId: "conv-1",
            artifactTitle: "Q4 Plan",
            openingPanel: "comments",
            openingCommentId: "c_123"
        ).normalizedOrNull()

        XCTAssertNotNil(target)
        XCTAssertEqual(target?.environmentId, "https://api.raft.build/api")
        XCTAssertTrue(target?.canonicalUri.hasPrefix("slock://artifact/") == true)
        XCTAssertFalse(target?.canonicalUri.contains("+") == true)

        let parsed = RaftIosArtifactWindowContract.parseArtifactUri(target!.canonicalUri)
        XCTAssertEqual(parsed?.environmentId, "https://api.raft.build/api")
        XCTAssertEqual(parsed?.accountId, "user/1+a")
        XCTAssertEqual(parsed?.serverId, "srv 42")
        XCTAssertEqual(parsed?.canonicalArtifactId, "pt_c82e597f-5434-4741-909b-d1c8a7a531c8")
    }

    func testUserActivityRoundTripAndFallbackToTargetContentIdentifier() {
        let original = RaftIosArtifactWindowTarget(
            environmentId: "https://api.raft.build/api",
            accountId: "user-1",
            serverId: "srv-1",
            artifactId: "pt_123",
            canonicalArtifactId: "pt_123",
            artifactVersion: 2,
            conversationId: "chan-9",
            artifactTitle: "Design Doc",
            openingPanel: "versions",
            openingCommentId: "c_7"
        ).normalizedOrNull()!

        let activity = original.userActivity()
        XCTAssertEqual(activity.activityType, RaftIosArtifactWindowContract.userActivityType)
        XCTAssertEqual(activity.targetContentIdentifier, original.canonicalUri)
        XCTAssertEqual(activity.title, "Design Doc")
        XCTAssertEqual(RaftIosArtifactWindowTarget.from(userActivity: activity), original)

        // Fallback to targetContentIdentifier when userInfo is stripped.
        let uriOnly = NSUserActivity(activityType: RaftIosArtifactWindowContract.userActivityType)
        uriOnly.targetContentIdentifier = original.canonicalUri
        let restored = RaftIosArtifactWindowTarget.from(userActivity: uriOnly)
        XCTAssertEqual(restored?.environmentId, "https://api.raft.build/api")
        XCTAssertEqual(restored?.accountId, "user-1")
        XCTAssertEqual(restored?.serverId, "srv-1")
        XCTAssertEqual(restored?.canonicalArtifactId, "pt_123")

        // Wrong activity type or missing identity returns nil.
        let wrong = NSUserActivity(activityType: "build.raft.app.shell.window")
        wrong.targetContentIdentifier = original.canonicalUri
        XCTAssertNil(RaftIosArtifactWindowTarget.from(userActivity: wrong))

        let empty = NSUserActivity(activityType: RaftIosArtifactWindowContract.userActivityType)
        XCTAssertNil(RaftIosArtifactWindowTarget.from(userActivity: empty))
    }

    func testPageDataIncludesStandaloneFlagAndRouteOwner() {
        let target = RaftIosArtifactWindowTarget(
            environmentId: "https://api.raft.build/api",
            accountId: "user-1",
            serverId: "srv-1",
            artifactId: "pt_abc",
            artifactVersion: 4,
            conversationId: "ch-1",
            artifactTitle: "Spec"
        ).normalizedOrNull()!

        let data = target.pageData()
        XCTAssertEqual(data["pageName"] as? String, "compose_artifact_viewer")
        XCTAssertEqual(data["slockArtifactStandaloneWindow"] as? Bool, true)
        XCTAssertEqual(data["slockShellInstanceId"] as? String, target.canonicalUri)
        XCTAssertEqual(data["slockShellServerId"] as? String, "srv-1")
        XCTAssertEqual(data["slockRouteEnvironmentId"] as? String, "https://api.raft.build/api")
        XCTAssertEqual(data["slockRouteAccountId"] as? String, "user-1")
        XCTAssertEqual(data["slockRouteServerId"] as? String, "srv-1")
        XCTAssertEqual(data["artifactId"] as? String, "pt_abc")
        XCTAssertEqual(data["artifactVersion"] as? Int, 4)
        XCTAssertEqual(data["conversationId"] as? String, "ch-1")
        XCTAssertEqual(data["artifactTitle"] as? String, "Spec")
    }

    func testRegistryDeduplicatesAndRetargetsOnInPlaceSwitch() {
        let first = RaftIosArtifactWindowTarget(
            environmentId: "https://api.raft.build/api",
            accountId: "user-1",
            serverId: "srv-1",
            artifactId: "pt_first",
            artifactTitle: "First"
        ).normalizedOrNull()!

        var receivedUpdates: [RaftIosArtifactWindowTarget] = []
        RaftIosArtifactWindowRegistry.register(
            sessionId: "sess-1",
            session: nil,
            target: first,
            onLiveUpdate: { receivedUpdates.append($0) }
        )

        XCTAssertEqual(RaftIosArtifactWindowRegistry.sessionId(forCanonicalUri: first.canonicalUri), "sess-1")

        // In-place switch to pt_second updates canonicalUri index while keeping the original shellInstanceId.
        let updated = RaftIosArtifactWindowRegistry.retarget(
            shellInstanceId: first.shellInstanceId,
            artifactId: "pt_second",
            canonicalArtifactId: "pt_second",
            version: 2,
            title: "Second"
        )
        XCTAssertNotNil(updated)
        XCTAssertNil(RaftIosArtifactWindowRegistry.sessionId(forCanonicalUri: first.canonicalUri))
        XCTAssertEqual(
            RaftIosArtifactWindowRegistry.sessionId(forCanonicalUri: updated!.target.canonicalUri),
            "sess-1"
        )
        XCTAssertEqual(receivedUpdates.last?.artifactTitle, "Second")
        XCTAssertEqual(receivedUpdates.last?.artifactVersion, 2)

        // Unregister removes both indices.
        let removed = RaftIosArtifactWindowRegistry.unregister(sessionId: "sess-1")
        XCTAssertEqual(removed?.shellInstanceId, first.shellInstanceId)
        XCTAssertNil(RaftIosArtifactWindowRegistry.sessionId(forCanonicalUri: updated!.target.canonicalUri))
        XCTAssertFalse(RaftIosArtifactWindowRegistry.contains(sessionId: "sess-1"))
    }

    func testResolveSceneRouteRoutesMainArtifactRestorationAndCorruptSessions() {
        // Plain app launch -> main shell.
        XCTAssertEqual(
            RaftIosArtifactWindowContract.resolveSceneRoute(
                configurationName: "Default Configuration",
                userActivities: [],
                stateRestorationActivity: nil
            ),
            .mainShell
        )

        // Unrelated user activity (e.g. Universal Link / shell window) -> main shell.
        let browsing = NSUserActivity(activityType: NSUserActivityTypeBrowsingWeb)
        XCTAssertEqual(
            RaftIosArtifactWindowContract.resolveSceneRoute(
                configurationName: nil,
                userActivities: [browsing],
                stateRestorationActivity: nil
            ),
            .mainShell
        )

        // Activation with valid Artifact userActivity -> standalone Artifact window.
        let target = RaftIosArtifactWindowTarget(
            environmentId: "https://api.raft.build/api",
            accountId: "user-1",
            serverId: "srv-1",
            artifactId: "pt_123",
            canonicalArtifactId: "pt_123",
            artifactTitle: "Spec"
        ).normalizedOrNull()!
        let activity = target.userActivity()
        XCTAssertEqual(
            RaftIosArtifactWindowContract.resolveSceneRoute(
                configurationName: nil,
                userActivities: [activity],
                stateRestorationActivity: nil
            ),
            .artifact(target)
        )

        // Cold kill state restoration with valid Artifact activity -> standalone Artifact window.
        XCTAssertEqual(
            RaftIosArtifactWindowContract.resolveSceneRoute(
                configurationName: nil,
                userActivities: [],
                stateRestorationActivity: activity
            ),
            .artifact(target)
        )

        // Corrupt Artifact activity (missing identity) -> destroy instead of booting main shell.
        let corrupt = NSUserActivity(activityType: RaftIosArtifactWindowContract.userActivityType)
        XCTAssertEqual(
            RaftIosArtifactWindowContract.resolveSceneRoute(
                configurationName: nil,
                userActivities: [corrupt],
                stateRestorationActivity: nil
            ),
            .destroyCorruptArtifact
        )

        // Legacy Artifact Window Configuration with missing activity -> destroy.
        XCTAssertEqual(
            RaftIosArtifactWindowContract.resolveSceneRoute(
                configurationName: RaftIosArtifactWindowContract.sceneConfigurationName,
                userActivities: [],
                stateRestorationActivity: nil
            ),
            .destroyCorruptArtifact
        )
    }
}
