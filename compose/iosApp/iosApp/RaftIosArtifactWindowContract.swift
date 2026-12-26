import Foundation
import UIKit

// #proj-mobile:#742: iPad standalone Artifact UIWindowScene identity, NSUserActivity
// serialization, capability gate, and process-local deduplication registry.
//
// Deliberately imports only Foundation + UIKit (no `import shared`) so `iosAppTests`
// compiles and unit-tests this file directly alongside `iosApp`.

internal enum RaftIosArtifactWindowContract {
    static let sceneConfigurationName = "Artifact Window Configuration"
    static let userActivityType = "build.raft.app.artifact.window"
    static let artifactPageName = "compose_artifact_viewer"
    static let standaloneWindowPageDataKey = "slockArtifactStandaloneWindow"

    static let shellInstanceIdKey = "slockShellInstanceId"
    static let shellServerIdKey = "slockShellServerId"
    static let routeEnvironmentIdKey = "slockRouteEnvironmentId"
    static let routeAccountIdKey = "slockRouteAccountId"
    static let routeServerIdKey = "slockRouteServerId"
    static let artifactIdKey = "artifactId"
    static let canonicalArtifactIdKey = "canonicalArtifactId"
    static let artifactVersionKey = "artifactVersion"
    static let conversationIdKey = "conversationId"
    static let artifactTitleKey = "artifactTitle"
    static let openingPanelKey = "openingPanel"
    static let openingCommentIdKey = "openingCommentId"

    /// iPad (or iPad app on Apple Silicon Mac) with multiple scenes enabled.
    /// Never check `supportsMultipleScenes` alone because iPhone Duo reports `true` (#4484).
    static func supportsStandaloneWindow(
        supportsMultipleScenes: Bool,
        idiom: UIUserInterfaceIdiom,
        isAppOnMac: Bool
    ) -> Bool {
        supportsMultipleScenes && (idiom == .pad || isAppOnMac)
    }

    /// Pure routing decision for a connecting `UIScene` under SwiftUI `WindowGroup`.
    /// Determines whether the scene should host the main shell, a standalone Artifact viewer,
    /// or immediately destroy itself because an Artifact scene arrived with a missing/corrupt activity.
    static func resolveSceneRoute(
        configurationName: String?,
        userActivities: Set<NSUserActivity>,
        stateRestorationActivity: NSUserActivity?
    ) -> RaftIosSceneRouteDecision {
        let matchingActivity = userActivities.first(where: {
            $0.activityType == userActivityType
        })
        let restorationMatches = stateRestorationActivity?.activityType == userActivityType
        let isArtifactScene =
            matchingActivity != nil ||
            restorationMatches ||
            configurationName == sceneConfigurationName
        guard isArtifactScene else {
            return .mainShell
        }
        if let activity = matchingActivity ?? (restorationMatches ? stateRestorationActivity : nil),
           let target = RaftIosArtifactWindowTarget.from(userActivity: activity) {
            return .artifact(target)
        }
        return .destroyCorruptArtifact
    }

    /// Byte-compatible URI segment encoder matching `RaftIosShellWindowContract.shellUriSegment`.
    static func artifactUriSegment(_ value: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: ".-*_")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }

    /// Inverse of `RaftIosArtifactWindowTarget.canonicalUri`.
    static func parseArtifactUri(
        _ uri: String
    ) -> (environmentId: String, accountId: String, serverId: String, canonicalArtifactId: String)? {
        let prefix = "slock://artifact/"
        guard uri.hasPrefix(prefix) else { return nil }
        let segments = uri.dropFirst(prefix.count).split(separator: "/", omittingEmptySubsequences: false)
        guard segments.count == 4 else { return nil }
        func decoded(_ segment: Substring) -> String? {
            String(segment).removingPercentEncoding
        }
        guard let rawEnv = decoded(segments[0]),
              let rawAccount = decoded(segments[1]),
              let rawServer = decoded(segments[2]),
              let rawArtifact = decoded(segments[3]) else {
            return nil
        }
        var env = rawEnv.trimmingCharacters(in: .whitespaces)
        while env.hasSuffix("/") { env.removeLast() }
        let account = rawAccount.trimmingCharacters(in: .whitespaces)
        let server = rawServer.trimmingCharacters(in: .whitespaces)
        let artifact = rawArtifact.trimmingCharacters(in: .whitespaces)
        guard !env.isEmpty, !account.isEmpty, !server.isEmpty, !artifact.isEmpty else {
            return nil
        }
        return (env, account, server, artifact)
    }
}

/// Routing outcome for a connecting `UIWindowScene` (`#proj-mobile:#742`).
internal enum RaftIosSceneRouteDecision: Equatable {
    case mainShell
    case artifact(RaftIosArtifactWindowTarget)
    case destroyCorruptArtifact
}

/// Identity + opening context for one standalone iPad Artifact window (`UIWindowScene`).
internal struct RaftIosArtifactWindowTarget: Equatable {
    let environmentId: String
    let accountId: String
    let serverId: String
    let artifactId: String
    let canonicalArtifactId: String
    let artifactVersion: Int?
    let conversationId: String?
    let artifactTitle: String?
    let openingPanel: String?
    let openingCommentId: String?

    init(
        environmentId: String,
        accountId: String,
        serverId: String,
        artifactId: String,
        canonicalArtifactId: String? = nil,
        artifactVersion: Int? = nil,
        conversationId: String? = nil,
        artifactTitle: String? = nil,
        openingPanel: String? = nil,
        openingCommentId: String? = nil
    ) {
        self.environmentId = environmentId
        self.accountId = accountId
        self.serverId = serverId
        self.artifactId = artifactId
        self.canonicalArtifactId = canonicalArtifactId ?? artifactId
        self.artifactVersion = artifactVersion
        self.conversationId = conversationId
        self.artifactTitle = artifactTitle
        self.openingPanel = openingPanel
        self.openingCommentId = openingCommentId
    }

    func normalizedOrNull() -> RaftIosArtifactWindowTarget? {
        var env = environmentId.trimmingCharacters(in: .whitespaces)
        while env.hasSuffix("/") { env.removeLast() }
        let account = accountId.trimmingCharacters(in: .whitespaces)
        let server = serverId.trimmingCharacters(in: .whitespaces)
        let artifact = artifactId.trimmingCharacters(in: .whitespaces)
        let canonicalRaw = canonicalArtifactId.trimmingCharacters(in: .whitespaces)
        let canonical = canonicalRaw.isEmpty ? artifact : canonicalRaw
        guard !env.isEmpty, !account.isEmpty, !server.isEmpty, !artifact.isEmpty, !canonical.isEmpty else {
            return nil
        }
        let version = artifactVersion.flatMap { $0 > 0 ? $0 : nil }
        let conversation = conversationId?.trimmingCharacters(in: .whitespacesAndNewlines)
            .nonEmptyOrNil
        let title = artifactTitle?.trimmingCharacters(in: .whitespacesAndNewlines)
            .nonEmptyOrNil
        let panel = openingPanel?.trimmingCharacters(in: .whitespacesAndNewlines)
            .nonEmptyOrNil
        let comment = openingCommentId?.trimmingCharacters(in: .whitespacesAndNewlines)
            .nonEmptyOrNil
        return RaftIosArtifactWindowTarget(
            environmentId: env,
            accountId: account,
            serverId: server,
            artifactId: artifact,
            canonicalArtifactId: canonical,
            artifactVersion: version,
            conversationId: conversation,
            artifactTitle: title,
            openingPanel: panel,
            openingCommentId: comment
        )
    }

    /// Stable identity across process death:
    /// `slock://artifact/<enc env>/<enc acct>/<enc server>/<enc canonicalArtifactId>`.
    var canonicalUri: String {
        "slock://artifact/\(RaftIosArtifactWindowContract.artifactUriSegment(environmentId))" +
            "/\(RaftIosArtifactWindowContract.artifactUriSegment(accountId))" +
            "/\(RaftIosArtifactWindowContract.artifactUriSegment(serverId))" +
            "/\(RaftIosArtifactWindowContract.artifactUriSegment(canonicalArtifactId))"
    }

    /// Unique shell store scope id for this Artifact window (never collides with `legacy-app-shell` or `slock://shell/...`).
    var shellInstanceId: String { canonicalUri }

    var windowTitle: String {
        artifactTitle?.trimmingCharacters(in: .whitespacesAndNewlines).nonEmptyOrNil ?? "Artifact"
    }

    func withLiveUpdate(
        artifactId nextArtifactId: String,
        canonicalArtifactId nextCanonicalArtifactId: String?,
        version nextVersion: Int?,
        title nextTitle: String?
    ) -> RaftIosArtifactWindowTarget {
        let trimmedArtifact = nextArtifactId.trimmingCharacters(in: .whitespaces)
        let resolvedArtifact = trimmedArtifact.isEmpty ? artifactId : trimmedArtifact
        let trimmedCanonical = nextCanonicalArtifactId?.trimmingCharacters(in: .whitespaces) ?? ""
        let resolvedCanonical = trimmedCanonical.isEmpty ? resolvedArtifact : trimmedCanonical
        let resolvedVersion = nextVersion.flatMap { $0 > 0 ? $0 : nil }
        let resolvedTitle = nextTitle?.trimmingCharacters(in: .whitespacesAndNewlines).nonEmptyOrNil
            ?? (resolvedCanonical == canonicalArtifactId ? artifactTitle : nil)
        return RaftIosArtifactWindowTarget(
            environmentId: environmentId,
            accountId: accountId,
            serverId: serverId,
            artifactId: resolvedArtifact,
            canonicalArtifactId: resolvedCanonical,
            artifactVersion: resolvedVersion,
            conversationId: conversationId,
            artifactTitle: resolvedTitle,
            openingPanel: nil,
            openingCommentId: nil
        )
    }

    /// Whether continuing an existing window with [incoming] needs a root viewer rebuild.
    func requiresRootReload(for incoming: RaftIosArtifactWindowTarget) -> Bool {
        environmentId != incoming.environmentId ||
            accountId != incoming.accountId ||
            serverId != incoming.serverId ||
            canonicalArtifactId != incoming.canonicalArtifactId ||
            artifactVersion != incoming.artifactVersion ||
            openingPanel != incoming.openingPanel ||
            openingCommentId != incoming.openingCommentId
    }

    /// Identity-only `pageData` passed to `RaftPageControllerFactory` for `compose_artifact_viewer`.
    func pageData(shellInstanceIdOverride: String? = nil) -> [String: Any] {
        let resolvedShellId = shellInstanceIdOverride?.trimmingCharacters(in: .whitespacesAndNewlines).nonEmptyOrNil
            ?? shellInstanceId
        var data: [String: Any] = [
            "pageName": RaftIosArtifactWindowContract.artifactPageName,
            RaftIosArtifactWindowContract.standaloneWindowPageDataKey: true,
            RaftIosArtifactWindowContract.shellInstanceIdKey: resolvedShellId,
            RaftIosArtifactWindowContract.shellServerIdKey: serverId,
            RaftIosArtifactWindowContract.routeEnvironmentIdKey: environmentId,
            RaftIosArtifactWindowContract.routeAccountIdKey: accountId,
            RaftIosArtifactWindowContract.routeServerIdKey: serverId,
            RaftIosArtifactWindowContract.artifactIdKey: artifactId,
        ]
        if let version = artifactVersion, version > 0 {
            data[RaftIosArtifactWindowContract.artifactVersionKey] = version
        }
        if let conversation = conversationId?.nonEmptyOrNil {
            data[RaftIosArtifactWindowContract.conversationIdKey] = conversation
        }
        if let title = artifactTitle?.nonEmptyOrNil {
            data[RaftIosArtifactWindowContract.artifactTitleKey] = title
        }
        if let panel = openingPanel?.nonEmptyOrNil {
            data[RaftIosArtifactWindowContract.openingPanelKey] = panel
        }
        if let comment = openingCommentId?.nonEmptyOrNil {
            data[RaftIosArtifactWindowContract.openingCommentIdKey] = comment
        }
        return data
    }

    /// Plist-safe `NSUserActivity` for scene activation and cold-kill state restoration.
    func userActivity() -> NSUserActivity {
        let activity = NSUserActivity(activityType: RaftIosArtifactWindowContract.userActivityType)
        activity.title = windowTitle
        activity.targetContentIdentifier = canonicalUri
        var info: [AnyHashable: Any] = [
            RaftIosArtifactWindowContract.routeEnvironmentIdKey: environmentId,
            RaftIosArtifactWindowContract.routeAccountIdKey: accountId,
            RaftIosArtifactWindowContract.routeServerIdKey: serverId,
            RaftIosArtifactWindowContract.artifactIdKey: artifactId,
            RaftIosArtifactWindowContract.canonicalArtifactIdKey: canonicalArtifactId,
        ]
        if let version = artifactVersion, version > 0 {
            info[RaftIosArtifactWindowContract.artifactVersionKey] = version
        }
        if let conversation = conversationId?.nonEmptyOrNil {
            info[RaftIosArtifactWindowContract.conversationIdKey] = conversation
        }
        if let title = artifactTitle?.nonEmptyOrNil {
            info[RaftIosArtifactWindowContract.artifactTitleKey] = title
        }
        if let panel = openingPanel?.nonEmptyOrNil {
            info[RaftIosArtifactWindowContract.openingPanelKey] = panel
        }
        if let comment = openingCommentId?.nonEmptyOrNil {
            info[RaftIosArtifactWindowContract.openingCommentIdKey] = comment
        }
        activity.userInfo = info
        return activity
    }

    static func from(userActivity: NSUserActivity) -> RaftIosArtifactWindowTarget? {
        guard userActivity.activityType == RaftIosArtifactWindowContract.userActivityType else {
            return nil
        }
        let info = userActivity.userInfo ?? [:]
        func string(_ key: String) -> String { (info[key] as? String) ?? "" }
        func intValue(_ key: String) -> Int? {
            if let num = info[key] as? NSNumber { return num.intValue }
            if let raw = info[key] as? String { return Int(raw) }
            return nil
        }
        var env = string(RaftIosArtifactWindowContract.routeEnvironmentIdKey)
        var account = string(RaftIosArtifactWindowContract.routeAccountIdKey)
        var server = string(RaftIosArtifactWindowContract.routeServerIdKey)
        var artifact = string(RaftIosArtifactWindowContract.artifactIdKey)
        var canonical = string(RaftIosArtifactWindowContract.canonicalArtifactIdKey)
        if (env.isEmpty || account.isEmpty || server.isEmpty || artifact.isEmpty),
           let identifier = userActivity.targetContentIdentifier,
           let parsed = RaftIosArtifactWindowContract.parseArtifactUri(identifier) {
            if env.isEmpty { env = parsed.environmentId }
            if account.isEmpty { account = parsed.accountId }
            if server.isEmpty { server = parsed.serverId }
            if artifact.isEmpty { artifact = parsed.canonicalArtifactId }
            if canonical.isEmpty { canonical = parsed.canonicalArtifactId }
        }
        return RaftIosArtifactWindowTarget(
            environmentId: env,
            accountId: account,
            serverId: server,
            artifactId: artifact,
            canonicalArtifactId: canonical.isEmpty ? artifact : canonical,
            artifactVersion: intValue(RaftIosArtifactWindowContract.artifactVersionKey),
            conversationId: string(RaftIosArtifactWindowContract.conversationIdKey).nonEmptyOrNil,
            artifactTitle: string(RaftIosArtifactWindowContract.artifactTitleKey).nonEmptyOrNil
                ?? userActivity.title?.nonEmptyOrNil,
            openingPanel: string(RaftIosArtifactWindowContract.openingPanelKey).nonEmptyOrNil,
            openingCommentId: string(RaftIosArtifactWindowContract.openingCommentIdKey).nonEmptyOrNil
        ).normalizedOrNull()
    }
}

/// Separate registry from `RaftIosShellWindowRegistry` so push notifications, Universal Links,
/// OAuth callbacks, external shares, and Home Screen shortcuts never route into Artifact windows.
internal enum RaftIosArtifactWindowRegistry {
    internal struct Entry {
        let sessionId: String
        let session: UISceneSession?
        /// Immutable shell store scope id assigned when this scene first connected.
        let shellInstanceId: String
        var target: RaftIosArtifactWindowTarget
        let onLiveUpdate: ((RaftIosArtifactWindowTarget) -> Void)?
    }

    private static let lock = NSLock()
    private static var entriesBySessionId: [String: Entry] = [:]
    private static var sessionIdByCanonicalUri: [String: String] = [:]
    private static var sessionIdByShellInstanceId: [String: String] = [:]

    static func register(
        sessionId: String,
        session: UISceneSession?,
        shellInstanceId: String? = nil,
        target: RaftIosArtifactWindowTarget,
        onLiveUpdate: ((RaftIosArtifactWindowTarget) -> Void)? = nil
    ) {
        lock.lock()
        defer { lock.unlock() }
        if let existing = entriesBySessionId[sessionId] {
            if sessionIdByCanonicalUri[existing.target.canonicalUri] == sessionId {
                sessionIdByCanonicalUri.removeValue(forKey: existing.target.canonicalUri)
            }
            if sessionIdByShellInstanceId[existing.shellInstanceId] == sessionId {
                sessionIdByShellInstanceId.removeValue(forKey: existing.shellInstanceId)
            }
        }
        let resolvedShellId = shellInstanceId?.nonEmptyOrNil ?? target.shellInstanceId
        let entry = Entry(
            sessionId: sessionId,
            session: session,
            shellInstanceId: resolvedShellId,
            target: target,
            onLiveUpdate: onLiveUpdate
        )
        entriesBySessionId[sessionId] = entry
        sessionIdByCanonicalUri[target.canonicalUri] = sessionId
        sessionIdByShellInstanceId[resolvedShellId] = sessionId
    }

    @discardableResult
    static func unregister(sessionId: String) -> Entry? {
        lock.lock()
        defer { lock.unlock() }
        guard let entry = entriesBySessionId.removeValue(forKey: sessionId) else { return nil }
        if sessionIdByCanonicalUri[entry.target.canonicalUri] == sessionId {
            sessionIdByCanonicalUri.removeValue(forKey: entry.target.canonicalUri)
        }
        if sessionIdByShellInstanceId[entry.shellInstanceId] == sessionId {
            sessionIdByShellInstanceId.removeValue(forKey: entry.shellInstanceId)
        }
        return entry
    }

    /// Updates a registered standalone window after an in-place Artifact switch or live title load.
    @discardableResult
    static func retarget(
        shellInstanceId: String,
        artifactId: String,
        canonicalArtifactId: String?,
        version: Int?,
        title: String?
    ) -> Entry? {
        let updated: (entry: Entry, callback: ((RaftIosArtifactWindowTarget) -> Void)?)? = {
            lock.lock()
            defer { lock.unlock() }
            guard let sessionId = sessionIdByShellInstanceId[shellInstanceId],
                  var entry = entriesBySessionId[sessionId] else {
                return nil
            }
            let previousUri = entry.target.canonicalUri
            let nextTarget = entry.target.withLiveUpdate(
                artifactId: artifactId,
                canonicalArtifactId: canonicalArtifactId,
                version: version,
                title: title
            )
            if previousUri != nextTarget.canonicalUri,
               sessionIdByCanonicalUri[previousUri] == sessionId {
                sessionIdByCanonicalUri.removeValue(forKey: previousUri)
            }
            entry.target = nextTarget
            entriesBySessionId[sessionId] = entry
            sessionIdByCanonicalUri[nextTarget.canonicalUri] = sessionId
            return (entry, entry.onLiveUpdate)
        }()
        if let updated {
            updated.callback?(updated.entry.target)
            return updated.entry
        }
        return nil
    }

    static func sessionId(forCanonicalUri canonicalUri: String) -> String? {
        lock.lock()
        defer { lock.unlock() }
        return sessionIdByCanonicalUri[canonicalUri]
    }

    static func session(forCanonicalUri canonicalUri: String) -> UISceneSession? {
        lock.lock()
        defer { lock.unlock() }
        guard let sessionId = sessionIdByCanonicalUri[canonicalUri] else { return nil }
        return entriesBySessionId[sessionId]?.session
    }

    static func entry(forSessionId sessionId: String) -> Entry? {
        lock.lock()
        defer { lock.unlock() }
        return entriesBySessionId[sessionId]
    }

    static func contains(sessionId: String) -> Bool {
        entry(forSessionId: sessionId) != nil
    }

    static func allSessions() -> [UISceneSession] {
        lock.lock()
        defer { lock.unlock() }
        return entriesBySessionId.values.compactMap { $0.session }
    }

    static func resetForTests() {
        lock.lock()
        defer { lock.unlock() }
        entriesBySessionId.removeAll()
        sessionIdByCanonicalUri.removeAll()
        sessionIdByShellInstanceId.removeAll()
    }
}

private extension String {
    var nonEmptyOrNil: String? {
        let trimmed = trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}
