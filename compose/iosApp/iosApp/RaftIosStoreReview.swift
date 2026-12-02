import StoreKit
import UIKit
import shared

/// The App Store rating prompt behind the shared rating prompt (`RaftRatingPrompt` decides when,
/// at most once per device). Kotlin calls `requestReview(callback:)` on the main thread:
/// - Excludes DEBUG, Simulator, TestFlight (`sandboxReceipt` and iOS 16+ StoreKit 2
///   `AppTransaction.shared` non-`.production` environments) without burning `requested = true`.
/// - Requests StoreKit review over the foreground-active window scene and invokes
///   `callback.onRequested(distributionWire: "app_store")`, or `callback.onSkipped(reason:)` when
///   excluded or no scene is active. Whether iOS shows anything is iOS's decision.
final class RaftIosStoreReview: NSObject, RaftStoreReviewRequester {
    /// At launch (RaftIosAppDelegate).
    static func install() {
        RaftStoreReviewHost.shared.requester = RaftIosStoreReview()
    }

    func requestReview(callback: any RaftStoreReviewCallback) {
        guard Thread.isMainThread else {
            callback.onSkipped(reason: "host_unavailable")
            return
        }
        #if DEBUG || targetEnvironment(simulator)
        callback.onSkipped(reason: "excluded_distribution")
        return
        #else
        if Self.isSandboxReceipt() {
            callback.onSkipped(reason: "excluded_distribution")
            return
        }
        if #available(iOS 16.0, *) {
            Task { @MainActor in
                let isProduction = await Self.isProductionAppStoreEnvironment()
                guard isProduction else {
                    callback.onSkipped(reason: "excluded_distribution")
                    return
                }
                guard let scene = Self.activeWindowScene() else {
                    callback.onSkipped(reason: "host_unavailable")
                    return
                }
                AppStore.requestReview(in: scene)
                callback.onRequested(distributionWire: "app_store")
            }
        } else {
            MainActor.assumeIsolated {
                guard let scene = Self.activeWindowScene() else {
                    callback.onSkipped(reason: "host_unavailable")
                    return
                }
                SKStoreReviewController.requestReview(in: scene)
                callback.onRequested(distributionWire: "app_store")
            }
        }
        #endif
    }

    private static func isSandboxReceipt() -> Bool {
        Bundle.main.appStoreReceiptURL?.lastPathComponent == "sandboxReceipt"
    }

    @available(iOS 16.0, *)
    private static func isProductionAppStoreEnvironment() async -> Bool {
        if isSandboxReceipt() {
            return false
        }
        guard let verification = try? await AppTransaction.shared else {
            // If StoreKit cannot return a cached AppTransaction (e.g. offline), fail closed when
            // no production receipt file exists on disk.
            guard let url = Bundle.main.appStoreReceiptURL else { return false }
            return url.lastPathComponent != "sandboxReceipt" && FileManager.default.fileExists(atPath: url.path)
        }
        switch verification {
        case .verified(let appTransaction), .unverified(let appTransaction, _):
            return appTransaction.environment == .production
        }
    }

    /// The foreground-active scene holding the key window, else any foreground-active scene.
    @MainActor
    private static func activeWindowScene() -> UIWindowScene? {
        let active = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .filter { $0.activationState == .foregroundActive }
        return active.first(where: { scene in scene.windows.contains(where: { $0.isKeyWindow }) }) ?? active.first
    }
}
