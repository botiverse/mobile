import Combine
import Foundation
import shared
import UIKit

// #proj-mobile:#742: SwiftUI-compatible UIWindowSceneDelegate (`ObservableObject`) + Kotlin/ObjC
// bridge for iPad standalone Artifact windows.
//
// Because `iOSApp` uses SwiftUI's `@main App` lifecycle (`WindowGroup { RaftIosRootView() }`),
// `RaftIosAppDelegate.application(_:configurationForConnecting:options:)` attaches this class
// explicitly via `config.delegateClass = RaftIosWindowSceneDelegate.self`. SwiftUI's
// `AppSceneDelegate` owns the `UIWindow`, forwards `UIWindowSceneDelegate` callbacks here, and
// automatically injects this scene's delegate into `WindowGroup`'s environment so `RaftIosRootView`
// mounts either `ContentView` (main shell) or a standalone `compose_artifact_viewer` on Frame 0
// without ever creating a competing `UIWindow` or booting a duplicate `legacy-app-shell`.

final class RaftIosWindowSceneDelegate: NSObject, UIWindowSceneDelegate, ObservableObject {
    enum RootKind: Equatable {
        case connecting
        case mainShell
        case artifact(target: RaftIosArtifactWindowTarget, shellInstanceId: String, reloadToken: Int)
        case destroying
    }

    @Published private(set) var kind: RootKind = .connecting

    private weak var windowScene: UIWindowScene?
    private weak var sceneSession: UISceneSession?
    private var artifactShellInstanceId: String?
    private var currentArtifactTarget: RaftIosArtifactWindowTarget?
    private var reloadToken: Int = 0
    private var isMainShellScene: Bool = false

    static func mainShellFallback() -> RaftIosWindowSceneDelegate {
        let fallback = RaftIosWindowSceneDelegate()
        fallback.isMainShellScene = true
        fallback.kind = .mainShell
        return fallback
    }

    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        self.windowScene = scene as? UIWindowScene
        self.sceneSession = session

        let decision = RaftIosArtifactWindowContract.resolveSceneRoute(
            configurationName: session.configuration.name,
            userActivities: connectionOptions.userActivities,
            stateRestorationActivity: session.stateRestorationActivity
        )
        switch decision {
        case .mainShell:
            self.isMainShellScene = true
            let shellContext = RaftIosShellContext()
            if let activity = connectionOptions.userActivities.first(where: {
                $0.activityType == RaftIosShellWindowContract.shellUserActivityType
            }), let resolved = RaftIosShellWindowContract.context(from: activity) {
                shellContext.apply(resolved)
            }
            RaftIosShellWindowRegistry.register(session: session, context: shellContext)
            self.kind = .mainShell

        case .artifact(let target):
            connectArtifactScene(scene: scene, session: session, target: target)

        case .destroyCorruptArtifact:
            self.kind = .destroying
            RaftIosDiagnosticsRecord(
                "warn",
                "RaftIosArtifactWindow",
                "artifact_scene_destroyed reason=missing_or_corrupt_activity"
            )
            UIApplication.shared.requestSceneSessionDestruction(session, options: nil) { error in
                RaftIosDiagnosticsRecord(
                    "warn",
                    "RaftIosArtifactWindow",
                    "artifact_scene_destroy_failed errorType=\(String(describing: type(of: error)))"
                )
            }
        }
    }

    func stateRestorationActivity(for scene: UIScene) -> NSUserActivity? {
        currentArtifactTarget?.userActivity()
    }

    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        guard userActivity.activityType == RaftIosArtifactWindowContract.userActivityType else {
            return
        }
        handleContinueArtifactActivity(userActivity, scene: scene)
    }

    func handleContinueArtifactActivity(_ userActivity: NSUserActivity, scene: UIScene? = nil) {
        guard userActivity.activityType == RaftIosArtifactWindowContract.userActivityType else {
            return
        }
        guard !isMainShellScene else { return }
        guard let incoming = RaftIosArtifactWindowTarget.from(userActivity: userActivity) else { return }

        let targetScene = scene ?? windowScene
        let targetSession = scene?.session ?? sceneSession ?? windowScene?.session

        if currentArtifactTarget == nil, let targetScene, let targetSession {
            connectArtifactScene(scene: targetScene, session: targetSession, target: incoming)
            return
        }

        let previous = currentArtifactTarget
        if previous == incoming {
            return
        }
        let assignedShellId = artifactShellInstanceId ?? incoming.shellInstanceId
        artifactShellInstanceId = assignedShellId
        currentArtifactTarget = incoming

        if let targetSession {
            RaftIosArtifactWindowRegistry.register(
                sessionId: targetSession.persistentIdentifier,
                session: targetSession,
                shellInstanceId: assignedShellId,
                target: incoming,
                onLiveUpdate: { [weak self] updatedTarget in
                    self?.applyLiveTargetMetadata(updatedTarget)
                }
            )
        }

        applyLiveTargetMetadata(incoming)
        if let previous, previous.requiresRootReload(for: incoming) {
            reloadToken += 1
            kind = .artifact(target: incoming, shellInstanceId: assignedShellId, reloadToken: reloadToken)
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosArtifactWindow",
                "artifact_scene_reloaded reason=continue_activity artifact=\(incoming.canonicalArtifactId)"
            )
        }
    }

    func sceneWillEnterForeground(_ scene: UIScene) {
        if let windowScene = scene as? UIWindowScene {
            RaftIosAppearanceHost.reportSystemStyle(of: windowScene)
        }
    }

    func sceneDidBecomeActive(_ scene: UIScene) {
        guard let windowScene = scene as? UIWindowScene else { return }
        let style = UIUserInterfaceStyle(rawValue: Int(RaftAppAppearanceRuntime.shared.hostStyleCode)) ?? .unspecified
        RaftIosAppearanceWindowPolicy.applyAppearance(
            style: style,
            canvas: RaftIosAppearanceHost.canvasColor,
            to: windowScene.windows
        )
    }

    func sceneDidDisconnect(_ scene: UIScene) {
        if let entry = RaftIosArtifactWindowRegistry.unregister(sessionId: scene.session.persistentIdentifier) {
            let releaseShellId = entry.shellInstanceId
            let releaseServerId = entry.target.serverId
            let releaseArtifactId = entry.target.canonicalArtifactId
            currentArtifactTarget = nil
            artifactShellInstanceId = nil
            RaftIosStandaloneArtifactWindowHost.shared.releaseStandaloneWindow(
                shellInstanceId: releaseShellId,
                serverId: releaseServerId,
                artifactId: releaseArtifactId
            )
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosArtifactWindow",
                "artifact_scene_released shell=\(releaseShellId)"
            )
            return
        }
        if let releaseShellId = artifactShellInstanceId {
            let releaseServerId = currentArtifactTarget?.serverId
            let releaseArtifactId = currentArtifactTarget?.canonicalArtifactId
            currentArtifactTarget = nil
            artifactShellInstanceId = nil
            RaftIosStandaloneArtifactWindowHost.shared.releaseStandaloneWindow(
                shellInstanceId: releaseShellId,
                serverId: releaseServerId,
                artifactId: releaseArtifactId
            )
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosArtifactWindow",
                "artifact_scene_released shell=\(releaseShellId)"
            )
            return
        }
        if isMainShellScene {
            let context = RaftIosShellWindowRegistry.unregister(session: scene.session)
            if let shellInstanceId = context?.shellInstanceId,
               shellInstanceId != RaftIosShellWindowContract.legacyShellInstanceId {
                RaftShellStoreLaunchKt.releaseRaftShellStoreScope(
                    shellInstanceId: shellInstanceId,
                    serverId: context?.serverId
                )
            }
        }
    }

    private func connectArtifactScene(
        scene: UIScene,
        session: UISceneSession,
        target: RaftIosArtifactWindowTarget
    ) {
        let assignedShellId = target.shellInstanceId
        self.artifactShellInstanceId = assignedShellId
        self.currentArtifactTarget = target

        RaftIosArtifactWindowRegistry.register(
            sessionId: session.persistentIdentifier,
            session: session,
            shellInstanceId: assignedShellId,
            target: target,
            onLiveUpdate: { [weak self] updatedTarget in
                self?.applyLiveTargetMetadata(updatedTarget)
            }
        )

        if let windowScene = scene as? UIWindowScene {
            self.windowScene = windowScene
            windowScene.title = target.windowTitle
            RaftIosAppearanceHost.reportSystemStyle(of: windowScene)
        }
        scene.userActivity = target.userActivity()
        RaftIosAppearanceHost.attach()
        RaftIosFrameMetricsHost.install()
        self.kind = .artifact(target: target, shellInstanceId: assignedShellId, reloadToken: reloadToken)

        RaftIosDiagnosticsRecord(
            "info",
            "RaftIosArtifactWindow",
            "artifact_scene_connected server=\(target.serverId) artifact=\(target.canonicalArtifactId)"
        )
    }

    private func applyLiveTargetMetadata(_ target: RaftIosArtifactWindowTarget) {
        let apply = { [weak self] in
            guard let self else { return }
            self.currentArtifactTarget = target
            self.windowScene?.title = target.windowTitle
            self.windowScene?.userActivity = target.userActivity()
        }
        if Thread.isMainThread {
            apply()
        } else {
            DispatchQueue.main.async(execute: apply)
        }
    }
}

/// Bridge called from Kotlin (`RaftIosStandaloneArtifactWindowHost`) and Objective-C (`RaftPageRouter.m`).
@objcMembers
final class RaftIosArtifactWindowBridge: NSObject, RaftIosStandaloneArtifactWindowBridge {
    static let shared = RaftIosArtifactWindowBridge()

    static func install() {
        RaftIosStandaloneArtifactWindowHost.shared.bridge = shared
    }

    private static func activationOptions() -> UIScene.ActivationRequestOptions {
        let options = UIScene.ActivationRequestOptions()
        let windowScenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        options.requestingScene =
            windowScenes.first(where: { $0.activationState == .foregroundActive })
            ?? windowScenes.first(where: { $0.activationState == .foregroundInactive })
        return options
    }

    func supportsStandaloneWindow() -> Bool {
        RaftIosArtifactWindowContract.supportsStandaloneWindow(
            supportsMultipleScenes: UIApplication.shared.supportsMultipleScenes,
            idiom: UIDevice.current.userInterfaceIdiom,
            isAppOnMac: ProcessInfo.processInfo.isiOSAppOnMac
        )
    }

    func openWindow(
        environmentId: String,
        accountId: String,
        serverId: String,
        artifactId: String,
        canonicalArtifactId: String,
        version: Int32,
        conversationId: String?,
        title: String?,
        openingPanel: String?,
        openingCommentId: String?
    ) -> Bool {
        guard supportsStandaloneWindow() else { return false }
        guard let target = RaftIosArtifactWindowTarget(
            environmentId: environmentId,
            accountId: accountId,
            serverId: serverId,
            artifactId: artifactId,
            canonicalArtifactId: canonicalArtifactId,
            artifactVersion: version > 0 ? Int(version) : nil,
            conversationId: conversationId,
            artifactTitle: title,
            openingPanel: openingPanel,
            openingCommentId: openingCommentId
        ).normalizedOrNull() else {
            RaftIosDiagnosticsRecord(
                "warn",
                "RaftIosArtifactWindow",
                "open_window_rejected reason=invalid_target"
            )
            return false
        }

        let activate = {
            let activity = target.userActivity()
            let options = Self.activationOptions()
            if let existing = RaftIosArtifactWindowRegistry.session(forCanonicalUri: target.canonicalUri) {
                UIApplication.shared.requestSceneSessionActivation(
                    existing,
                    userActivity: activity,
                    options: options
                ) { error in
                    RaftIosDiagnosticsRecord(
                        "warn",
                        "RaftIosArtifactWindow",
                        "scene_reactivation_failed errorType=\(String(describing: type(of: error)))"
                    )
                }
                RaftIosDiagnosticsRecord(
                    "info",
                    "RaftIosArtifactWindow",
                    "scene_reactivated reason=canonical_reuse artifact=\(target.canonicalArtifactId)"
                )
            } else {
                UIApplication.shared.requestSceneSessionActivation(
                    nil,
                    userActivity: activity,
                    options: options
                ) { error in
                    RaftIosDiagnosticsRecord(
                        "warn",
                        "RaftIosArtifactWindow",
                        "scene_request_failed errorType=\(String(describing: type(of: error)))"
                    )
                }
                RaftIosDiagnosticsRecord(
                    "info",
                    "RaftIosArtifactWindow",
                    "scene_requested artifact=\(target.canonicalArtifactId)"
                )
            }
        }
        if Thread.isMainThread {
            activate()
        } else {
            DispatchQueue.main.async(execute: activate)
        }
        return true
    }

    func updateWindow(
        shellInstanceId: String,
        artifactId: String,
        canonicalArtifactId: String,
        version: Int32,
        title: String?
    ) {
        let apply = {
            _ = RaftIosArtifactWindowRegistry.retarget(
                shellInstanceId: shellInstanceId,
                artifactId: artifactId,
                canonicalArtifactId: canonicalArtifactId,
                version: version > 0 ? Int(version) : nil,
                title: title
            )
        }
        if Thread.isMainThread {
            apply()
        } else {
            DispatchQueue.main.async(execute: apply)
        }
    }

    func foregroundMainShell(serverId: String?) {
        let activate = {
            let trimmedServer = serverId?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            var targetSession: UISceneSession?
            if !trimmedServer.isEmpty {
                for context in RaftIosShellWindowRegistry.contexts(forServerId: trimmedServer) {
                    if let session = RaftIosShellWindowRegistry.session(forShellInstanceId: context.shellInstanceId) {
                        targetSession = session
                        break
                    }
                }
            }
            if targetSession == nil {
                for shellId in RaftIosShellWindowRegistry.allShellInstanceIds() {
                    if let session = RaftIosShellWindowRegistry.session(forShellInstanceId: shellId) {
                        targetSession = session
                        break
                    }
                }
            }
            if targetSession == nil {
                targetSession = UIApplication.shared.openSessions.first(where: { session in
                    session.role == .windowApplication &&
                        !RaftIosArtifactWindowRegistry.contains(sessionId: session.persistentIdentifier)
                })
            }
            guard let session = targetSession else { return }
            UIApplication.shared.requestSceneSessionActivation(
                session,
                userActivity: nil,
                options: Self.activationOptions()
            ) { error in
                RaftIosDiagnosticsRecord(
                    "warn",
                    "RaftIosArtifactWindow",
                    "foreground_main_shell_failed errorType=\(String(describing: type(of: error)))"
                )
            }
        }
        if Thread.isMainThread {
            activate()
        } else {
            DispatchQueue.main.async(execute: activate)
        }
    }

    func dismissAll(reason: String) {
        let destroy = {
            let sessions = RaftIosArtifactWindowRegistry.allSessions()
            guard !sessions.isEmpty else { return }
            for session in sessions {
                UIApplication.shared.requestSceneSessionDestruction(session, options: nil) { error in
                    RaftIosDiagnosticsRecord(
                        "warn",
                        "RaftIosArtifactWindow",
                        "dismiss_all_failed reason=\(reason) errorType=\(String(describing: type(of: error)))"
                    )
                }
            }
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosArtifactWindow",
                "dismiss_all_requested reason=\(reason) count=\(sessions.count)"
            )
        }
        if Thread.isMainThread {
            destroy()
        } else {
            DispatchQueue.main.async(execute: destroy)
        }
    }

    /// Objective-C entry point for `RaftPageRouter.m` when closing the root controller of a standalone Artifact window.
    @objc(destroySceneSessionForWindowScene:reason:)
    static func destroySceneSession(forWindowScene windowScene: UIWindowScene?, reason: String) {
        guard let session = windowScene?.session else { return }
        let destroy = {
            UIApplication.shared.requestSceneSessionDestruction(session, options: nil) { error in
                RaftIosDiagnosticsRecord(
                    "warn",
                    "RaftIosArtifactWindow",
                    "destroy_scene_failed reason=\(reason) errorType=\(String(describing: type(of: error)))"
                )
            }
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosArtifactWindow",
                "destroy_scene_requested reason=\(reason)"
            )
        }
        if Thread.isMainThread {
            destroy()
        } else {
            DispatchQueue.main.async(execute: destroy)
        }
    }
}
