import Foundation
import shared
import UIKit

// #proj-mobile:#742: Dedicated UIWindowSceneDelegate + Kotlin/ObjC bridge for
// iPad standalone Artifact windows ("Artifact Window Configuration").

final class RaftIosArtifactSceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?
    private var toastOverlayHost: RaftIosToastOverlayHost?
    private weak var windowScene: UIWindowScene?
    private var shellInstanceId: String?
    private var currentTarget: RaftIosArtifactWindowTarget?

    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        let activity = connectionOptions.userActivities.first(where: {
            $0.activityType == RaftIosArtifactWindowContract.userActivityType
        }) ?? session.stateRestorationActivity

        guard let activity, let target = RaftIosArtifactWindowTarget.from(userActivity: activity) else {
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
            return
        }

        let assignedShellId = target.shellInstanceId
        self.shellInstanceId = assignedShellId
        self.currentTarget = target

        RaftIosArtifactWindowRegistry.register(
            sessionId: session.persistentIdentifier,
            session: session,
            shellInstanceId: assignedShellId,
            target: target,
            onLiveUpdate: { [weak self] updatedTarget in
                self?.applyLiveTargetMetadata(updatedTarget)
            }
        )

        guard let windowScene = scene as? UIWindowScene else { return }
        self.windowScene = windowScene
        windowScene.title = target.windowTitle
        scene.userActivity = target.userActivity()

        let window = RaftIosWindow(windowScene: windowScene)
        let toastHost = RaftIosToastOverlayHost(windowScene: windowScene, mainWindow: window)
        self.toastOverlayHost = toastHost
        RaftIosToastOverlayRegistry.register(scene: windowScene, host: toastHost)
        RaftIosAppearanceHost.reportSystemStyle(of: windowScene)

        window.rootViewController = makeRootViewController(target: target, shellInstanceId: assignedShellId)
        window.backgroundColor = RaftIosAppearanceHost.canvasColor
        window.overrideUserInterfaceStyle = UIUserInterfaceStyle(
            rawValue: Int(RaftAppAppearanceRuntime.shared.hostStyleCode)
        ) ?? .unspecified
        self.window = window
        RaftIosAppearanceHost.attach()
        window.makeKeyAndVisible()
        RaftIosFrameMetricsHost.install()

        RaftIosDiagnosticsRecord(
            "info",
            "RaftIosArtifactWindow",
            "artifact_scene_connected server=\(target.serverId) artifact=\(target.canonicalArtifactId)"
        )
    }

    func stateRestorationActivity(for scene: UIScene) -> NSUserActivity? {
        currentTarget?.userActivity()
    }

    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        guard let incoming = RaftIosArtifactWindowTarget.from(userActivity: userActivity) else { return }
        let previous = currentTarget
        let assignedShellId = shellInstanceId ?? incoming.shellInstanceId
        currentTarget = incoming

        RaftIosArtifactWindowRegistry.register(
            sessionId: scene.session.persistentIdentifier,
            session: scene.session,
            shellInstanceId: assignedShellId,
            target: incoming,
            onLiveUpdate: { [weak self] updatedTarget in
                self?.applyLiveTargetMetadata(updatedTarget)
            }
        )

        applyLiveTargetMetadata(incoming)
        if let previous, previous.requiresRootReload(for: incoming), let window {
            window.rootViewController = makeRootViewController(target: incoming, shellInstanceId: assignedShellId)
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosArtifactWindow",
                "artifact_scene_reloaded reason=continue_activity artifact=\(incoming.canonicalArtifactId)"
            )
        }
    }

    func sceneDidBecomeActive(_ scene: UIScene) {
        toastOverlayHost?.sceneDidBecomeActive()
    }

    func sceneWillResignActive(_ scene: UIScene) {
        toastOverlayHost?.sceneWillResignActive()
    }

    func sceneWillEnterForeground(_ scene: UIScene) {
        if let windowScene = scene as? UIWindowScene {
            RaftIosAppearanceHost.reportSystemStyle(of: windowScene)
        }
        toastOverlayHost?.sceneWillEnterForeground()
    }

    func sceneDidEnterBackground(_ scene: UIScene) {
        toastOverlayHost?.sceneDidEnterBackground()
    }

    func sceneDidDisconnect(_ scene: UIScene) {
        RaftIosDisplayLinkJankTracker.noteWindowDisconnected()
        RaftIosToastOverlayRegistry.unregister(session: scene.session)
        toastOverlayHost = nil
        let entry = RaftIosArtifactWindowRegistry.unregister(sessionId: scene.session.persistentIdentifier)
        let releaseShellId = entry?.shellInstanceId ?? shellInstanceId
        let releaseServerId = entry?.target.serverId ?? currentTarget?.serverId
        let releaseArtifactId = entry?.target.canonicalArtifactId ?? currentTarget?.canonicalArtifactId
        currentTarget = nil
        shellInstanceId = nil
        if let releaseShellId {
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
        }
    }

    private func applyLiveTargetMetadata(_ target: RaftIosArtifactWindowTarget) {
        let apply = { [weak self] in
            guard let self else { return }
            self.currentTarget = target
            self.windowScene?.title = target.windowTitle
            self.windowScene?.userActivity = target.userActivity()
        }
        if Thread.isMainThread {
            apply()
        } else {
            DispatchQueue.main.async(execute: apply)
        }
    }

    private func makeRootViewController(
        target: RaftIosArtifactWindowTarget,
        shellInstanceId: String
    ) -> UIViewController {
        let page = RaftPageControllerFactory.controller(
            pageName: RaftIosArtifactWindowContract.artifactPageName,
            pageData: target.pageData(shellInstanceIdOverride: shellInstanceId)
        )
        return RaftIosNavigationHostViewController(rootViewController: page)
    }
}

/// Bridge called from Kotlin (`RaftIosStandaloneArtifactWindowHost`) and Objective-C (`RaftPageRouter.m`).
@objcMembers
final class RaftIosArtifactWindowBridge: NSObject, RaftIosStandaloneArtifactWindowBridge {
    static let shared = RaftIosArtifactWindowBridge()

    static func install() {
        RaftIosStandaloneArtifactWindowHost.shared.bridge = shared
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
            if let existing = RaftIosArtifactWindowRegistry.session(forCanonicalUri: target.canonicalUri) {
                UIApplication.shared.requestSceneSessionActivation(
                    existing,
                    userActivity: activity,
                    options: nil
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
                    options: nil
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
            guard let session = targetSession else { return }
            UIApplication.shared.requestSceneSessionActivation(
                session,
                userActivity: nil,
                options: nil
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
