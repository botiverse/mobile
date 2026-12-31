import SwiftUI
import shared
import SDWebImage
import SDWebImageSVGCoder
import UIKit
import UserNotifications

private enum RaftIosPushEnvironment: String {
    case sandbox
    case production
}

/// End-to-end push delivery observability helpers (`#proj-mobile:#405`).
/// No-op when `deliveryId` is absent/invalid; never includes message content or identifiers.
private enum RaftIosPushDeliveryObservability {
    static func deliveryId(from userInfo: [AnyHashable: Any]) -> String? {
        RaftIosNotificationRetraction.string(userInfo["deliveryId"])
    }

    static func serverId(from userInfo: [AnyHashable: Any]) -> String? {
        RaftIosNotificationRetraction.string(userInfo["serverId"])
            ?? RaftIosNotificationRetraction.string((userInfo["route"] as? [AnyHashable: Any])?["serverId"])
    }

    static func category(from userInfo: [AnyHashable: Any]) -> String? {
        RaftIosNotificationRetraction.string(userInfo["raftCategory"])
            ?? RaftIosNotificationRetraction.string(userInfo["category"])
    }

    static func kind(from userInfo: [AnyHashable: Any]) -> String? {
        RaftIosNotificationRetraction.string(userInfo["kind"])
    }

    static func nowEpochMillis() -> Int64 {
        epochMillis(Date())
    }

    static func epochMillis(_ date: Date) -> Int64 {
        Int64(date.timeIntervalSince1970 * 1000.0)
    }

    /// Backfills `mobile.push.presented` (`inferred_from_center = true`) for sampled APNs alerts
    /// delivered while the app was backgrounded/killed (no NotificationServiceExtension in 1.31),
    /// and enriches foreground badge-accuracy metadata (`#proj-mobile:#437`) from delivered alerts.
    static func backfillDeliveredNotifications() {
        UNUserNotificationCenter.current().getDeliveredNotifications { notifications in
            var newestAlertDate: Date?
            var newestAlertBadge: Int?
            for notification in notifications {
                let userInfo = notification.request.content.userInfo
                if let apsBadge = RaftIosNotificationRetraction.apsBadge(userInfo) {
                    if newestAlertDate == nil || notification.date > newestAlertDate! {
                        newestAlertDate = notification.date
                        newestAlertBadge = apsBadge
                    }
                }
                guard let deliveryId = deliveryId(from: userInfo) else { continue }
                _ = RaftIosPushDeliveryTraceBridge.shared.recordApnsCenterBackfillPresented(
                    deliveryId: deliveryId,
                    serverId: serverId(from: userInfo),
                    occurredAtMs: epochMillis(notification.date)
                )
            }
            if let newestAlertDate {
                RaftIosPushDeliveryTraceBridge.shared.enrichForegroundAlertBadge(
                    badge: Int32(newestAlertBadge ?? -1),
                    alertAtMs: epochMillis(newestAlertDate)
                )
            }
            RaftIosPushDeliveryTraceBridge.shared.drainIfReady()
        }
    }
}

/// Objective-C bridge for `HRBridgeModule.m` `-appBadge:` writes (`#proj-mobile:#437`).
@objc(RaftIosBadgeTelemetryBridge)
final class RaftIosBadgeTelemetryBridge: NSObject {
    @objc(recordAppBadgeSet:)
    static func recordAppBadgeSet(_ count: Int) {
        recordAppBadgeSet(count, source: nil)
    }

    @objc(recordAppBadgeSet:source:)
    static func recordAppBadgeSet(_ count: Int, source: String?) {
        RaftIosPushHost.noteAuthoritativeAppBadge(count)
        let normalizedSource = source?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        if normalizedSource == "unknown" {
            return
        }
        let telemetrySource: String
        switch normalizedSource {
        case "versioned_http", "http":
            telemetrySource = "http"
        case "versioned_realtime", "realtime":
            telemetrySource = "realtime"
        default:
            telemetrySource = "app"
        }
        RaftIosPushDeliveryTraceBridge.shared.recordBadgeSet(
            count: Int32(max(0, count)),
            source: telemetrySource,
            setAtMs: RaftIosPushDeliveryObservability.nowEpochMillis()
        )
    }
}

/// Bridges shared `RaftConversationReadHost` local reads so iOS immediately clears delivered
/// Notification Center entries for that conversation and records a local retract watermark.
private final class RaftIosConversationReadListener: NSObject, RaftConversationReadListener {
    func onConversationRead(serverId: String, channelId: String) {
        RaftIosPushHost.handleLocalConversationRead(serverId: serverId, conversationId: channelId)
    }
}

// Internal (not private) so RaftIosSceneDelegate can forward notification taps.
enum RaftIosPushHost {
    private static let remoteNotificationsStateName = Notification.Name("slockIosRemoteNotificationsState")
    private static let systemNotificationOpenName = Notification.Name("slockSystemNotificationOpen")
    private static let systemNotificationOpenReadyName = Notification.Name("slockSystemNotificationOpenReady")
    private static let systemNotificationOpenNotReadyName = Notification.Name("slockSystemNotificationOpenNotReady")
    private static let conversationReadListener = RaftIosConversationReadListener()
    private static var foregroundBadgeReconciler = RaftIosForegroundBadgeReconciler()
    private static var installationId: String?
    private static var remoteNotificationsObserver: NSObjectProtocol?
    private static var systemNotificationOpenReadyObserver: NSObjectProtocol?
    private static var systemNotificationOpenNotReadyObserver: NSObjectProtocol?
    private static var desiredRemoteNotificationsEnabled = false
    private static var remoteNotificationsGeneration: UInt64 = 0
    private static var systemNotificationOpenReadyCount = 0
    private static var pendingSystemNotificationOpens: [[String: String]] = []
    private static var pendingSystemNotificationOpenKeys: Set<String> = []

    static func install() {
        RaftConversationReadHost.shared.listener = conversationReadListener
        if remoteNotificationsObserver == nil {
            remoteNotificationsObserver = NotificationCenter.default.addObserver(
                forName: remoteNotificationsStateName,
                object: nil,
                queue: nil
            ) { notification in
                guard let enabled = notification.userInfo?["enabled"] as? Bool else {
                    RaftIosDiagnosticsRecord(
                        "warn",
                        "SlockIosPush",
                        "remote_notifications_state_rejected reason=missing_enabled"
                    )
                    return
                }
                setRemoteNotificationsEnabled(enabled)
            }
        }
        if systemNotificationOpenReadyObserver == nil {
            systemNotificationOpenReadyObserver = NotificationCenter.default.addObserver(
                forName: systemNotificationOpenReadyName,
                object: nil,
                queue: .main
            ) { _ in
                systemNotificationOpenReadyCount += 1
                drainPendingSystemNotificationOpens()
            }
        }
        if systemNotificationOpenNotReadyObserver == nil {
            systemNotificationOpenNotReadyObserver = NotificationCenter.default.addObserver(
                forName: systemNotificationOpenNotReadyName,
                object: nil,
                queue: .main
            ) { _ in
                systemNotificationOpenReadyCount = max(0, systemNotificationOpenReadyCount - 1)
            }
        }
        let candidate = UUID().uuidString.lowercased()
        installationId = RaftIosPushRegistrationBridge.shared.install(candidateInstallationId: candidate)
        RaftIosPushRegistrationBridge.shared.retryPendingRegistration()
        RaftIosDiagnosticsRecord(
            "info",
            "SlockIosPush",
            "push_registration_host_installed installationIdPresent=\(installationId?.isEmpty == false)"
        )
    }

    /// `aps.category` of every Raft alert push (contract §4.2). No actions yet.
    static let messageCategoryIdentifier = "RAFT_MESSAGE"

    static func registerNotificationCategories() {
        let category = UNNotificationCategory(
            identifier: messageCategoryIdentifier,
            actions: [],
            intentIdentifiers: [],
            options: []
        )
        UNUserNotificationCenter.current().setNotificationCategories([category])
    }

    /// App icon badge (contract §1.4: the cross-server Activity sum). [completion] runs once applied.
    static func setBadgeCount(_ count: Int, source: String? = nil, completion: @escaping () -> Void = {}) {
        let count = max(0, count)
        if let source {
            RaftIosPushDeliveryTraceBridge.shared.recordBadgeSet(
                count: Int32(count),
                source: source,
                setAtMs: RaftIosPushDeliveryObservability.nowEpochMillis()
            )
        }
        if #available(iOS 16.0, *) {
            UNUserNotificationCenter.current().setBadgeCount(count) { error in
                if let error {
                    RaftIosDiagnosticsRecord(
                        "warn",
                        "SlockIosPush",
                        "badge_set_failed errorType=\(String(describing: type(of: error)))"
                    )
                }
                completion()
            }
        } else {
            runOnMain {
                UIApplication.shared.applicationIconBadgeNumber = count
                completion()
            }
        }
    }

    static func noteAuthoritativeAppBadge(_ count: Int) {
        runOnMain {
            foregroundBadgeReconciler.recordAppBadge(
                count,
                isBackground: UIApplication.shared.applicationState == .background
            )
        }
    }

    static func handleDidEnterBackground() {
        runOnMain {
            foregroundBadgeReconciler.didEnterBackground()
        }
    }

    static func reconcileForegroundBadgeIfNeeded() {
        runOnMain {
            let currentBadge = UIApplication.shared.applicationIconBadgeNumber
            guard let expectedBadge = foregroundBadgeReconciler.badgeToRestoreOnDidBecomeActive(
                currentIconBadge: currentBadge
            ) else {
                return
            }
            setBadgeCount(expectedBadge, source: "app") {
                RaftIosDiagnosticsRecord(
                    "info",
                    "SlockIosPush",
                    "foreground_badge_reconciled previous=\(currentBadge) restored=\(expectedBadge)"
                )
            }
        }
    }

    static func handleLocalConversationRead(serverId: String, conversationId: String) {
        guard let retract = RaftIosNotificationRetraction.localReadRetract(
            serverId: serverId,
            conversationId: conversationId
        ) else {
            return
        }
        RaftIosNotificationRetraction.apply(retract) { removed in
            if removed > 0 {
                RaftIosDiagnosticsRecord(
                    "info",
                    "SlockIosPush",
                    "local_conversation_read_retract_applied removed=\(removed)"
                )
            }
        }
    }

    /// APNs background push (`content-available`): `sync` sets the badge, `retract` removes the
    /// group's delivered notifications and then sets the badge. Alert / unknown types: `.noData`.
    /// When the app is `.active` in the foreground, Kotlin's `bridge.appBadge` owns the icon badge,
    /// so delayed priority-5 `sync` / `retract` pushes do not overwrite `setBadgeCount` (retract
    /// still removes delivered notifications and records its watermark).
    static func handleBackgroundPush(
        userInfo: [AnyHashable: Any],
        isForegroundActive: Bool = false,
        completion: @escaping (UIBackgroundFetchResult) -> Void
    ) {
        guard let push = RaftIosNotificationRetraction.parseBackgroundPush(userInfo) else {
            completion(.noData)
            return
        }
        switch push {
        case .sync(let sync):
            let badgeDecision = RaftIosNotificationRetraction.resolveBackgroundPushBadge(
                serverId: sync.serverId,
                serverBadge: sync.serverBadge,
                computedAt: sync.computedAt,
                readSeq: sync.readSeq,
                legacyBadge: sync.badge,
                isForegroundActive: isForegroundActive
            ) { serverId, serverBadge, computedAt, readSeq, legacyBadge in
                let total = RaftIosVersionedBadgeBridge.shared.applySingleServerPushTerm(
                    serverId: serverId,
                    serverBadge: Int32(clamping: serverBadge),
                    computedAt: computedAt,
                    readSeq: readSeq,
                    legacyBadge: Int32(clamping: legacyBadge ?? -1),
                    sourceWire: "sync"
                )
                return total >= 0 ? Int(total) : nil
            }
            switch badgeDecision {
            case .skip(let reason):
                RaftIosDiagnosticsRecord("info", "SlockIosPush", "background_sync_skipped reason=\(reason)")
                completion(.noData)
            case .apply(let badge):
                setBadgeCount(badge, source: "sync") {
                    RaftIosDiagnosticsRecord("info", "SlockIosPush", "background_sync_applied badge=\(badge)")
                    completion(.newData)
                }
            }
        case .retract(let retract):
            RaftIosPushDeliveryTraceBridge.shared.recordRetract(
                groupKey: retract.groupKey,
                throughSeq: retract.throughSeq ?? 0,
                hasThroughSeq: retract.throughSeq != nil,
                retractedAtMs: RaftIosPushDeliveryObservability.nowEpochMillis()
            )
            let badgeDecision = RaftIosNotificationRetraction.resolveBackgroundPushBadge(
                serverId: retract.serverId.isEmpty ? nil : retract.serverId,
                serverBadge: retract.serverBadge,
                computedAt: retract.computedAt,
                readSeq: retract.readSeq,
                legacyBadge: retract.badge,
                isForegroundActive: isForegroundActive
            ) { serverId, serverBadge, computedAt, readSeq, legacyBadge in
                let total = RaftIosVersionedBadgeBridge.shared.applySingleServerPushTerm(
                    serverId: serverId,
                    serverBadge: Int32(clamping: serverBadge),
                    computedAt: computedAt,
                    readSeq: readSeq,
                    legacyBadge: Int32(clamping: legacyBadge ?? -1),
                    sourceWire: "retract"
                )
                return total >= 0 ? Int(total) : nil
            }
            let badgeToApply: Int?
            let badgeSkipReason: String?
            switch badgeDecision {
            case .apply(let badge):
                badgeToApply = badge
                badgeSkipReason = nil
            case .skip(let reason):
                badgeToApply = nil
                badgeSkipReason = reason
            }
            let badgeSetter: ((Int, @escaping () -> Void) -> Void)? =
                badgeToApply != nil
                    ? { badge, done in setBadgeCount(badge, source: "retract", completion: done) }
                    : nil
            RaftIosNotificationRetraction.apply(
                retract,
                badgeOverride: badgeToApply,
                badgeSetter: badgeSetter
            ) { removed in
                let applyBadge = badgeToApply != nil
                RaftIosDiagnosticsRecord(
                    "info",
                    "SlockIosPush",
                    "background_retract_applied removed=\(removed) wholeGroup=\(retract.throughSeq == nil) " +
                        "badgeApplied=\(applyBadge) badgeSkipReason=\(badgeSkipReason ?? "none") foregroundActive=\(isForegroundActive)"
                )
                completion(removed > 0 || applyBadge ? .newData : .noData)
            }
        }
    }

    private static func setRemoteNotificationsEnabled(_ enabled: Bool) {
        runOnMain {
            desiredRemoteNotificationsEnabled = enabled
            remoteNotificationsGeneration &+= 1
            let generation = remoteNotificationsGeneration
            if !enabled {
                // Only called when no authenticated session exists (logout, session invalidation,
                // or startup without a session); clear icon badge, delivered alerts, and watermarks
                // so a signed-out account never leaves ghost badges or Notification Center entries.
                foregroundBadgeReconciler.didSignOut()
                UIApplication.shared.unregisterForRemoteNotifications()
                UNUserNotificationCenter.current().removeAllDeliveredNotifications()
                RaftIosRetractWatermarks.clearAll()
                RaftIosVersionedBadgeBridge.shared.onSignedOut()
                setBadgeCount(0)
                RaftIosDiagnosticsRecord(
                    "info",
                    "SlockIosPush",
                    "remote_notifications_state_applied enabled=false badge_cleared=true delivered_cleared=true"
                )
                return
            }
            enableRemoteNotifications(generation: generation)
        }
    }

    private static func enableRemoteNotifications(generation: UInt64) {
        let notificationCenter = UNUserNotificationCenter.current()
        notificationCenter.getNotificationSettings { settings in
            let status = settings.authorizationStatus
            RaftIosDiagnosticsRecord(
                "info",
                "SlockIosPush",
                "notification_permission_status status=\(authorizationStatusName(status)) trigger=authenticated_session"
            )
            reportOsPermission(status)
            guard status == .notDetermined else {
                registerForRemoteNotificationsIfCurrent(generation: generation)
                return
            }
            // PROTOTYPE capture (fake backend): no permission alert over the scripted frames.
            if ProcessInfo.processInfo.environment["RAFT_PROTO_FAKE_BACKEND"] == "1" { return }
            notificationCenter.requestAuthorization(options: [.alert, .badge, .sound]) { granted, error in
                if let error {
                    RaftIosDiagnosticsRecord(
                        "warn",
                        "SlockIosPush",
                        "notification_permission_request_failed errorType=\(String(describing: type(of: error)))"
                    )
                } else {
                    RaftIosDiagnosticsRecord(
                        "info",
                        "SlockIosPush",
                        "notification_permission_request_finished granted=\(granted)"
                    )
                }
                refreshOsPermission()
                registerForRemoteNotificationsIfCurrent(generation: generation)
            }
        }
    }

    private static func registerForRemoteNotificationsIfCurrent(generation: UInt64) {
        runOnMain {
            guard desiredRemoteNotificationsEnabled, remoteNotificationsGeneration == generation else {
                RaftIosDiagnosticsRecord(
                    "info",
                    "SlockIosPush",
                    "remote_notifications_registration_skipped reason=stale_desired_state"
                )
                return
            }
            // APNs token registration is intentionally independent from visible
            // alert permission. Keeping the token current means a user who later
            // enables notifications in Settings does not need another login.
            UIApplication.shared.registerForRemoteNotifications()
            RaftIosDiagnosticsRecord(
                "info",
                "SlockIosPush",
                "remote_notifications_state_applied enabled=true"
            )
        }
    }

    /// The registration's `osPermission` (slock docs/contracts/notifications.md §3.1): `denied` makes
    /// the server send this device only sync / retract pushes. Shared re-registers when it changes.
    static func reportOsPermission(_ status: UNAuthorizationStatus) {
        let value: String
        switch status {
        case .authorized, .ephemeral:
            value = "granted"
        case .denied:
            value = "denied"
        case .provisional:
            value = "provisional"
        default:
            value = "unknown"
        }
        RaftPushDeviceStateHost.shared.updateOsPermission(value: value)
    }

    /// Re-reads the permission (app foreground: it may have changed in Settings meanwhile).
    static func refreshOsPermission() {
        UNUserNotificationCenter.current().getNotificationSettings { settings in
            reportOsPermission(settings.authorizationStatus)
        }
    }

    private static func authorizationStatusName(_ status: UNAuthorizationStatus) -> String {
        switch status {
        case .notDetermined:
            return "not_determined"
        case .denied:
            return "denied"
        case .authorized:
            return "authorized"
        case .provisional:
            return "provisional"
        case .ephemeral:
            return "ephemeral"
        @unknown default:
            return "unknown"
        }
    }

    private static func runOnMain(_ block: @escaping () -> Void) {
        if Thread.isMainThread {
            block()
        } else {
            DispatchQueue.main.async(execute: block)
        }
    }

    static func didRegister(deviceToken: Data) {
        guard installationId?.isEmpty == false else {
            RaftIosDiagnosticsRecord("warn", "SlockIosPush", "push_token_rejected reason=missing_installation_id")
            return
        }
        guard let environment = signedPushEnvironment() else {
            RaftIosDiagnosticsRecord("warn", "SlockIosPush", "push_token_rejected reason=missing_or_invalid_aps_environment")
            return
        }
        guard let topic = Bundle.main.bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines), !topic.isEmpty else {
            RaftIosDiagnosticsRecord("warn", "SlockIosPush", "push_token_rejected reason=missing_topic")
            return
        }
        let appVersion =
            (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String)?
                .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !appVersion.isEmpty else {
            RaftIosDiagnosticsRecord("warn", "SlockIosPush", "push_token_rejected reason=missing_app_version")
            return
        }
        let token = deviceToken.map { String(format: "%02x", $0) }.joined()
        RaftIosPushRegistrationBridge.shared.updateRegistration(
            deviceToken: token,
            topic: topic,
            env: environment.rawValue,
            appVersion: appVersion
        )
        RaftIosDiagnosticsRecord(
            "info",
            "SlockIosPush",
            "push_token_received env=\(environment.rawValue) topicPresent=true tokenBytes=\(deviceToken.count)"
        )
    }

    static func didFailToRegister(error: Error) {
        RaftIosDiagnosticsRecord(
            "warn",
            "SlockIosPush",
            "push_token_registration_failed errorType=\(String(describing: type(of: error)))"
        )
    }

    static func acceptSystemNotificationOpen(
        userInfo: [AnyHashable: Any],
        categoryIdentifier: String? = nil,
        shellInstanceId: String? = nil,
        source: String,
        notificationDate: Date? = nil,
        tappedIdentifier: String? = nil
    ) {
        // Product analytics: this open came from a notification (`app_opened.via`). Reported
        // before the activation it belongs to, so not deferred to the main queue.
        RaftIosProductEventsHost.shared.noteNotificationOpen()
        let now = Date()
        let nowMs = RaftIosPushDeliveryObservability.epochMillis(now)
        if let notificationDate {
            RaftIosPushDeliveryTraceBridge.shared.enrichForegroundAlertBadge(
                badge: Int32(RaftIosNotificationRetraction.apsBadge(userInfo) ?? -1),
                alertAtMs: RaftIosPushDeliveryObservability.epochMillis(notificationDate)
            )
        }
        if let deliveryId = RaftIosPushDeliveryObservability.deliveryId(from: userInfo) {
            let appState = (source == "cold_launch" || source == "scene_connect") ? "cold_start" : "background"
            let badgeAtOpen: Int32 =
                Thread.isMainThread
                    ? Int32(max(0, UIApplication.shared.applicationIconBadgeNumber))
                    : -1
            let groupKey = RaftIosNotificationRetraction.notificationGroupKey(userInfo)
            let seq = RaftIosNotificationRetraction.seq(userInfo)
            let readBeforeOpenHint = RaftIosRetractWatermarks.isReadBeforeOpen(
                userInfo: userInfo,
                postedAt: notificationDate,
                watermarks: RaftIosRetractWatermarks.load(now: now),
                now: now
            )
            let landing = RaftIosNotificationOpen.landingTarget(
                userInfo: userInfo,
                categoryIdentifier: categoryIdentifier
            )
            RaftIosPushDeliveryTraceBridge.shared.beginApnsOpened(
                deliveryId: deliveryId,
                serverId: RaftIosPushDeliveryObservability.serverId(from: userInfo),
                appState: appState,
                occurredAtMs: nowMs,
                pushOccurredAtMs: notificationDate.map(RaftIosPushDeliveryObservability.epochMillis) ?? -1,
                badgeAtOpen: badgeAtOpen,
                groupKey: groupKey,
                seq: seq ?? 0,
                hasSeq: seq != nil,
                readBeforeOpenHint: readBeforeOpenHint,
                conversationId: landing.conversationId,
                channelId: landing.channelId,
                threadId: landing.threadId,
                parentMessageId: landing.parentMessageId,
                taskConversationChannelId: landing.taskConversationChannelId,
                isActivityTarget: landing.isActivityTarget
            )
        }
        // Clear sibling delivered notifications for the same conversation after snapshotting
        // `read_before_open` telemetry so tapping one alert dismisses the whole conversation stack.
        if let siblingRetract = RaftIosNotificationRetraction.tappedSiblingRetract(userInfo: userInfo) {
            let extraIdentifiers = tappedIdentifier.map { [$0] } ?? []
            RaftIosNotificationRetraction.apply(
                siblingRetract,
                extraIdentifiersToRemove: extraIdentifiers
            ) { removed in
                if removed > 0 {
                    RaftIosDiagnosticsRecord(
                        "info",
                        "SlockIosPush",
                        "notification_tap_siblings_removed removed=\(removed) source=\(source)"
                    )
                }
            }
        }
        runOnMain {
            guard let payload = sanitizedSystemNotificationOpenPayload(
                userInfo: userInfo,
                categoryIdentifier: categoryIdentifier,
                shellInstanceId: shellInstanceId
            ) else {
                RaftIosDiagnosticsRecord(
                    "warn",
                    "SlockIosPush",
                    "system_notification_open_rejected reason=invalid_identity source=\(source)"
                )
                return
            }
            let key = systemNotificationOpenKey(payload)
            guard !pendingSystemNotificationOpenKeys.contains(key) else {
                RaftIosDiagnosticsRecord(
                    "info",
                    "SlockIosPush",
                    "system_notification_open_skipped reason=duplicate source=\(source)"
                )
                return
            }
            if systemNotificationOpenReadyCount > 0 {
                dispatchSystemNotificationOpen(payload, source: source)
                return
            }
            pendingSystemNotificationOpenKeys.insert(key)
            pendingSystemNotificationOpens.append(payload)
            if pendingSystemNotificationOpens.count > 8 {
                let removed = pendingSystemNotificationOpens.removeFirst()
                pendingSystemNotificationOpenKeys.remove(systemNotificationOpenKey(removed))
            }
            RaftIosDiagnosticsRecord(
                "info",
                "SlockIosPush",
                "system_notification_open_queued source=\(source)"
            )
        }
    }

    static func targetsVisibleConversation(userInfo: [AnyHashable: Any]) -> Bool {
        let query = RaftIosNotificationOpen.visibleConversationQuery(userInfo: userInfo)
        return RaftVisibleConversationRegistryKt.raftSystemNotificationTargetsVisibleConversation(
            serverId: query.serverId,
            kind: query.kind,
            channelId: query.channelId,
            threadId: query.threadId,
            parentChannelId: query.parentChannelId,
            parentMessageId: query.parentMessageId,
            messageId: query.messageId,
            category: query.category
        )
    }

    /// Conversation target, or (message-less reminder / notice / test, `agent` route) the server's Activity
    /// target (`slockNotificationTarget: "activity"`). See `RaftIosNotificationOpen`.
    private static func sanitizedSystemNotificationOpenPayload(
        userInfo: [AnyHashable: Any],
        categoryIdentifier: String?,
        shellInstanceId: String? = nil
    ) -> [String: String]? {
        RaftIosNotificationOpen.sanitizedPayload(
            userInfo: userInfo,
            categoryIdentifier: categoryIdentifier,
            shellInstanceId: shellInstanceId
        )
    }

    private static func systemNotificationOpenKey(_ payload: [String: String]) -> String {
        RaftIosNotificationOpen.dedupeKey(payload)
    }

    private static func drainPendingSystemNotificationOpens() {
        let pending = pendingSystemNotificationOpens
        pendingSystemNotificationOpens.removeAll(keepingCapacity: true)
        for payload in pending {
            dispatchSystemNotificationOpen(payload, source: "ready_drain")
        }
    }

    private static func dispatchSystemNotificationOpen(_ payload: [String: String], source: String) {
        pendingSystemNotificationOpenKeys.remove(systemNotificationOpenKey(payload))
        NotificationCenter.default.post(
            name: systemNotificationOpenName,
            object: nil,
            userInfo: payload
        )
        RaftIosDiagnosticsRecord(
            "info",
            "SlockIosPush",
            "system_notification_open_dispatched source=\(source)"
        )
    }

    private static func signedPushEnvironment() -> RaftIosPushEnvironment? {
        // `SlockAPNSEnvironment` and the app's `aps-environment` entitlement are
        // expanded from the same APS_ENVIRONMENT build setting. This keeps the
        // runtime decision tied to signing configuration instead of DEBUG/Release
        // conditionals; distribution/TestFlight/App Store all use `production`.
        guard let raw = Bundle.main.object(forInfoDictionaryKey: "SlockAPNSEnvironment") as? String else {
            return nil
        }
        switch raw.trimmingCharacters(in: CharacterSet.whitespacesAndNewlines).lowercased() {
        case "development":
            return .sandbox
        case "production":
            return .production
        default:
            return nil
        }
    }
}

private extension String {
    func takeIfNotEmpty() -> String? {
        isEmpty ? nil : self
    }
}

// Internal (not private) so RaftIosSceneDelegate can forward shortcut items.
enum RaftIosDesktopShortcutHost {
    private static let desktopShortcutOpenName = Notification.Name("slockDesktopShortcutOpen")
    private static let desktopShortcutOpenReadyName = Notification.Name("slockDesktopShortcutOpenReady")
    private static let desktopShortcutOpenNotReadyName = Notification.Name("slockDesktopShortcutOpenNotReady")
    private static var desktopShortcutOpenReadyObserver: NSObjectProtocol?
    private static var desktopShortcutOpenNotReadyObserver: NSObjectProtocol?
    private static var desktopShortcutOpenReadyCount = 0
    private static var pendingShortcutOpens: [[String: String]] = []

    static func install() {
        if desktopShortcutOpenReadyObserver == nil {
            desktopShortcutOpenReadyObserver = NotificationCenter.default.addObserver(
                forName: desktopShortcutOpenReadyName,
                object: nil,
                queue: .main
            ) { _ in
                desktopShortcutOpenReadyCount += 1
                drainPendingShortcutOpens()
            }
        }
        if desktopShortcutOpenNotReadyObserver == nil {
            desktopShortcutOpenNotReadyObserver = NotificationCenter.default.addObserver(
                forName: desktopShortcutOpenNotReadyName,
                object: nil,
                queue: .main
            ) { _ in
                desktopShortcutOpenReadyCount = max(0, desktopShortcutOpenReadyCount - 1)
            }
        }
    }

    static func acceptShortcutItem(
        _ shortcutItem: UIApplicationShortcutItem,
        shellInstanceId: String? = nil,
        source: String
    ) {
        let userInfo = shortcutItem.userInfo ?? [:]
        guard let serverId = userInfo["slockShortcutServerId"] as? String, !serverId.isEmpty,
              let targetId = userInfo["slockShortcutTargetId"] as? String, !targetId.isEmpty else {
            return
        }
        let targetKind = userInfo["slockShortcutTargetKind"] as? String ?? "channel"
        let launchId = "\(serverId)_\(targetId)_\(Int64(Date().timeIntervalSince1970 * 1000))"
        var payload: [String: String] = [
            "slockShortcutServerId": serverId,
            "slockShortcutTargetId": targetId,
            "slockShortcutTargetKind": targetKind,
            "slockShortcutLaunchId": launchId,
            "slockShortcutTitle": shortcutItem.localizedTitle
        ]
        // task #483: a scene-scoped shortcut targets only that shell.
        if let targetShellId = shellInstanceId?
            .trimmingCharacters(in: .whitespacesAndNewlines).takeIfNotEmpty() {
            payload["slockShellInstanceId"] = targetShellId
        }

        if Thread.isMainThread {
            handlePayload(payload, source: source)
        } else {
            DispatchQueue.main.async {
                handlePayload(payload, source: source)
            }
        }
    }

    private static func handlePayload(_ payload: [String: String], source: String) {
        if desktopShortcutOpenReadyCount > 0 {
            dispatchShortcutOpen(payload, source: source)
        } else {
            pendingShortcutOpens.append(payload)
        }
    }

    private static func drainPendingShortcutOpens() {
        let pending = pendingShortcutOpens
        pendingShortcutOpens.removeAll(keepingCapacity: true)
        for payload in pending {
            dispatchShortcutOpen(payload, source: "ready_drain")
        }
    }

    private static func dispatchShortcutOpen(_ payload: [String: String], source: String) {
        NotificationCenter.default.post(
            name: desktopShortcutOpenName,
            object: nil,
            userInfo: payload
        )
        RaftIosDiagnosticsRecord(
            "info",
            "SlockIosShortcut",
            "desktop_shortcut_open_dispatched source=\(source)"
        )
    }
}

/// The landscape lock the Artifact viewer asks for (#proj-workspace:#512, shared
/// RaftScreenOrientation.kt): a real rotation of the viewer's scene, so the safe areas, the status
/// bar and the edge-back gesture follow as for any rotation.
///
/// The lock is held by the controller hosting the app's pages in the key window (its root, or a
/// presented navigation stack of app pages over it), never by a system controller presented over
/// them: a re-lock while the in-app browser (SFSafariViewController), the share sheet or a picker
/// is up still locks the viewer's page host, not that modal. Only while nothing is presented over
/// the locked host is it held to landscape; in every other case, and in every other scene, the
/// app's own set applies. Once a modal over it is dismissed the host is turned back to landscape
/// ([watchCovering]). Unlock gives back the app's own set (Info.plist) and turns the interface to
/// the device's current upright orientation (portrait when the device does not tell).
enum RaftIosOrientationLock {
    private final class Applier: NSObject, RaftIosOrientationApplier {
        func applyLandscapeLock(landscape: Bool) {
            if Thread.isMainThread {
                RaftIosOrientationLock.apply(landscape)
            } else {
                DispatchQueue.main.async { RaftIosOrientationLock.apply(landscape) }
            }
        }
    }

    /// The window and the page host held to landscape.
    private static weak var lockedWindow: UIWindow?
    private static weak var lockedController: UIViewController?
    /// While locked: whether something was presented over the locked host at the last check.
    private static var covered = false
    private static var coverTimer: Timer?

    /// At launch (RaftIosAppDelegate).
    static func install() {
        RaftIosOrientationHost.shared.applier = Applier()
    }

    /// The app's own set: Info.plist `UISupportedInterfaceOrientations` (`~ipad` on iPad), as
    /// before the delegate method existed.
    static let appSupportedOrientations: UIInterfaceOrientationMask = {
        let isPad = UIDevice.current.userInterfaceIdiom == .pad
        let info = Bundle.main.infoDictionary ?? [:]
        let names =
            (isPad ? info["UISupportedInterfaceOrientations~ipad"] as? [String] : nil)
            ?? info["UISupportedInterfaceOrientations"] as? [String]
            ?? []
        var mask: UIInterfaceOrientationMask = []
        for name in names {
            switch name {
            case "UIInterfaceOrientationPortrait": mask.insert(.portrait)
            case "UIInterfaceOrientationPortraitUpsideDown": mask.insert(.portraitUpsideDown)
            case "UIInterfaceOrientationLandscapeLeft": mask.insert(.landscapeLeft)
            case "UIInterfaceOrientationLandscapeRight": mask.insert(.landscapeRight)
            default: break
            }
        }
        if mask.isEmpty { return isPad ? .all : .allButUpsideDown }
        return mask
    }()

    /// `application(_:supportedInterfaceOrientationsFor:)`: landscape only for the locked page
    /// host while nothing is presented over it, the app's own set for everything else.
    static func supportedOrientations(for window: UIWindow?) -> UIInterfaceOrientationMask {
        guard
            RaftIosOrientationHost.shared.landscapeLocked,
            let lockedWindow,
            let lockedController
        else {
            return appSupportedOrientations
        }
        if let window, window !== lockedWindow, window.windowScene !== lockedWindow.windowScene {
            return appSupportedOrientations
        }
        return topPresented(lockedWindow.rootViewController) === lockedController ? .landscape : appSupportedOrientations
    }

    /// The controller presented on top of [root] (a modal being dismissed no longer counts).
    private static func topPresented(_ root: UIViewController?) -> UIViewController? {
        var current = root
        while let presented = current?.presentedViewController, !presented.isBeingDismissed {
            current = presented
        }
        return current
    }

    /// The controller hosting the app's pages in [root]'s window: the root itself, or the last of
    /// a chain of presented page stacks over it (RaftPageRouter presents one when a page has no
    /// navigation controller). The walk stops at the first presented controller that is not one
    /// (the in-app browser, the share sheet, a picker, an alert): such a modal never takes the lock.
    private static func pageHost(_ root: UIViewController?) -> UIViewController? {
        var host = root
        while let presented = host?.presentedViewController, !presented.isBeingDismissed, hostsAppPage(presented) {
            host = presented
        }
        return host
    }

    private static func hostsAppPage(_ controller: UIViewController) -> Bool {
        if controller is RaftPageViewController { return true }
        guard let navigation = controller as? UINavigationController else { return false }
        return navigation.viewControllers.contains { $0 is RaftPageViewController }
    }

    private static func lockWindow() -> UIWindow? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let foreground = scenes.filter { $0.activationState == .foregroundActive }
        for scene in foreground + scenes {
            if let key = scene.windows.first(where: { $0.isKeyWindow }) { return key }
        }
        return foreground.first?.windows.first ?? scenes.first?.windows.first
    }

    /// The interface orientation matching the device held upright, within the app's set; portrait
    /// when the device does not tell (unknown, face up / down) or its orientation is not allowed.
    private static func uprightInterfaceOrientation() -> UIInterfaceOrientationMask {
        let allowed = appSupportedOrientations
        let mask: UIInterfaceOrientationMask
        switch UIDevice.current.orientation {
        case .portrait: mask = .portrait
        // Device landscape left (home button / bottom on the right) is interface landscape right.
        case .landscapeLeft: mask = .landscapeRight
        case .landscapeRight: mask = .landscapeLeft
        case .portraitUpsideDown: mask = .portraitUpsideDown
        default: mask = .portrait
        }
        return allowed.contains(mask) ? mask : .portrait
    }

    /// Asks the scene to re-read the supported set and turn to [orientation].
    private static func rotate(_ scene: UIWindowScene, to orientation: UIInterfaceOrientationMask, reason: String) {
        if #available(iOS 16.0, *) {
            for sceneWindow in scene.windows {
                sceneWindow.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            }
            scene.requestGeometryUpdate(.iOS(interfaceOrientations: orientation)) { error in
                RaftIosDiagnosticsRecord(
                    "warn",
                    "RaftIosOrientationLock",
                    "geometry_update_failed reason=\(reason) error=\(error.localizedDescription)"
                )
            }
        } else {
            let interface: UIInterfaceOrientation
            switch orientation {
            case .landscapeLeft: interface = .landscapeLeft
            case .landscape, .landscapeRight: interface = .landscapeRight
            case .portraitUpsideDown: interface = .portraitUpsideDown
            default: interface = .portrait
            }
            UIDevice.current.setValue(interface.rawValue, forKey: "orientation")
            UIViewController.attemptRotationToDeviceOrientation()
        }
    }

    /// While locked, a modal over the locked host (the in-app browser, the share sheet) leaves the
    /// app's own set in force; UIKit has no public callback for a modal someone else presented
    /// going away, so the lock checks twice a second and turns the host back to landscape once it
    /// is uncovered. Stopped on unlock.
    private static func watchCovering() {
        coverTimer?.invalidate()
        covered = false
        let timer = Timer(timeInterval: 0.5, repeats: true) { _ in checkCovering() }
        RunLoop.main.add(timer, forMode: .common)
        coverTimer = timer
    }

    private static func checkCovering() {
        guard
            RaftIosOrientationHost.shared.landscapeLocked,
            let lockedWindow,
            let lockedController,
            let scene = lockedWindow.windowScene
        else {
            coverTimer?.invalidate()
            coverTimer = nil
            return
        }
        let nowCovered = topPresented(lockedWindow.rootViewController) !== lockedController
        defer { covered = nowCovered }
        guard covered, !nowCovered else { return }
        rotate(scene, to: .landscape, reason: "uncovered")
        RaftIosDiagnosticsRecord("info", "RaftIosOrientationLock", "uncovered relock")
    }

    fileprivate static func apply(_ landscape: Bool) {
        let window: UIWindow?
        if landscape {
            window = lockWindow()
            lockedWindow = window
            lockedController = pageHost(window?.rootViewController)
            watchCovering()
        } else {
            window = lockedWindow
            lockedWindow = nil
            lockedController = nil
            coverTimer?.invalidate()
            coverTimer = nil
            covered = false
        }
        guard let scene = window?.windowScene else {
            RaftIosDiagnosticsRecord("warn", "RaftIosOrientationLock", "no_window landscape=\(landscape)")
            return
        }
        // Unlocked: the interface turns to how the device is held now (portrait when it lies flat
        // or does not tell), then follows the device again within the app's set.
        let target: UIInterfaceOrientationMask = landscape ? .landscape : uprightInterfaceOrientation()
        let coveredNow = landscape && topPresented(window?.rootViewController) !== lockedController
        // A re-lock under a modal: the modal keeps the app's set; the host turns once uncovered.
        if !coveredNow {
            rotate(scene, to: target, reason: "landscape=\(landscape)")
        } else if #available(iOS 16.0, *) {
            for sceneWindow in scene.windows {
                sceneWindow.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            }
        }
        RaftIosDiagnosticsRecord(
            "info",
            "RaftIosOrientationLock",
            "applied landscape=\(landscape) covered=\(coveredNow) controller=\(lockedController.map { String(describing: type(of: $0)) } ?? "none")"
        )
    }
}

final class RaftIosAppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    private let networkRequestLifetimeAdapter = RaftIosNetworkRequestLifetimeAdapter(
        notificationCenter: .default,
        applicationState: { UIApplication.shared.applicationState },
        visibilitySink: { foreground in
            if foreground {
                RaftIosPushDeliveryTraceBridge.shared.noteIosIconBadgeBeforeForeground(
                    count: Int32(max(0, UIApplication.shared.applicationIconBadgeNumber))
                )
            }
            _ = RaftNetworkRequestLifetimeKt.updateRaftProcessNetworkVisibility(foreground: foreground)
        }
    )

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        networkRequestLifetimeAdapter.install()
        // `xcrun simctl launch booted <bundle> -RaftHideEnvironmentIndicator YES` for store screenshots.
        RaftEnvironmentIndicatorKt.setRaftEnvironmentIndicatorHiddenForCapture(
            hidden: UserDefaults.standard.bool(forKey: "RaftHideEnvironmentIndicator")
        )
        RaftIosNetworkPathMonitor.shared.start()
        RaftIosImagePaste.install()
        RaftIosComposerFileDrop.sweepStaleStaging()
        RaftIosStoreReview.install()
        RaftIosOrientationLock.install()
        UNUserNotificationCenter.current().delegate = self
        RaftIosPushHost.registerNotificationCategories()
        // osPermission rides the push registration; a change in Settings re-registers on return.
        RaftIosPushHost.refreshOsPermission()
        NotificationCenter.default.addObserver(
            forName: UIApplication.didEnterBackgroundNotification,
            object: nil,
            queue: .main
        ) { _ in
            RaftIosPushHost.handleDidEnterBackground()
        }
        NotificationCenter.default.addObserver(
            forName: UIApplication.didBecomeActiveNotification,
            object: nil,
            queue: .main
        ) { _ in
            RaftIosPushHost.refreshOsPermission()
            RaftIosPushHost.reconcileForegroundBadgeIfNeeded()
            // Offload UserDefaults watermark reads and delivered-notification IPCs off the main
            // thread so foreground return frames never wait on notification bookkeeping (#proj-mobile:#687).
            DispatchQueue.global(qos: .utility).async {
                // Review N1: close delivered alerts that an applied retract covers (a late alert posted after it).
                RaftIosRetractWatermarks.removeCoveredDelivered { removed in
                    if removed > 0 {
                        RaftIosDiagnosticsRecord("info", "SlockIosPush", "retract_watermark_swept removed=\(removed)")
                    }
                    // #proj-mobile:#405: backfill presented events for sampled APNs alerts delivered while hidden.
                    RaftIosPushDeliveryObservability.backfillDeliveredNotifications()
                }
            }
        }
        RaftIosDesktopShortcutHost.install()
        if let shortcutItem = launchOptions?[.shortcutItem] as? UIApplicationShortcutItem {
            RaftIosDesktopShortcutHost.acceptShortcutItem(shortcutItem, source: "cold_launch")
        }
        if let userInfo = launchOptions?[.remoteNotification] as? [AnyHashable: Any] {
            RaftIosPushHost.acceptSystemNotificationOpen(
                userInfo: userInfo,
                source: "cold_launch"
            )
        }
        if let url = launchOptions?[.url] as? URL {
            DispatchQueue.main.async {
                RaftIosOpenURL.accept(url, source: "cold_launch")
            }
        }
        return true
    }

    /// #proj-workspace:#512: landscape only for the Artifact viewer while its page holds the lock
    /// and nothing is presented over it (RaftIosOrientationLock); otherwise the Info.plist set, as
    /// before this method existed.
    func application(
        _ application: UIApplication,
        supportedInterfaceOrientationsFor window: UIWindow?
    ) -> UIInterfaceOrientationMask {
        RaftIosOrientationLock.supportedOrientations(for: window)
    }

    // task #471: the scene manifest declares RaftIosSceneDelegate; URL opens
    // and shortcut actions are delivered to the scene, so the app-level
    // open:/performActionFor callbacks are intentionally not implemented.

    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        let config = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        if connectingSceneSession.role == .windowApplication {
            // #proj-mobile:#742: attach the SwiftUI-compatible ObservableObject scene delegate
            // explicitly via `delegateClass`. Info.plist uses `UIApplicationSceneConfigurations`,
            // so name-only UISceneConfiguration lookup yields delegateClass=nil and SwiftUI would
            // boot a duplicate main shell for standalone iPad Artifact scenes.
            config.delegateClass = RaftIosWindowSceneDelegate.self
        }
        let decision = RaftIosArtifactWindowContract.resolveSceneRoute(
            configurationName: connectingSceneSession.configuration.name,
            userActivities: options.userActivities,
            stateRestorationActivity: connectingSceneSession.stateRestorationActivity
        )
        switch decision {
        case .artifact(let target):
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosArtifactWindow",
                "scene_config_artifact server=\(target.serverId) artifact=\(target.canonicalArtifactId)"
            )
        case .destroyCorruptArtifact:
            RaftIosDiagnosticsRecord(
                "warn",
                "RaftIosArtifactWindow",
                "scene_config_corrupt_artifact"
            )
        case .mainShell:
            break
        }
        return config
    }

    func application(_ application: UIApplication, didDiscardSceneSessions sceneSessions: Set<UISceneSession>) {
        // Sessions discarded while the app was not running never hit
        // sceneDidDisconnect, so release their shell scopes here instead.
        for session in sceneSessions {
            if let artifactEntry = RaftIosArtifactWindowRegistry.unregister(sessionId: session.persistentIdentifier) {
                RaftIosStandaloneArtifactWindowHost.shared.releaseStandaloneWindow(
                    shellInstanceId: artifactEntry.shellInstanceId,
                    serverId: artifactEntry.target.serverId,
                    artifactId: artifactEntry.target.canonicalArtifactId
                )
                RaftIosDiagnosticsRecord(
                    "info",
                    "RaftIosArtifactWindow",
                    "discarded_artifact_session_released shell=\(artifactEntry.shellInstanceId)"
                )
                continue
            }
            if let restoration = session.stateRestorationActivity,
               let target = RaftIosArtifactWindowTarget.from(userActivity: restoration) {
                RaftIosStandaloneArtifactWindowHost.shared.releaseStandaloneWindow(
                    shellInstanceId: target.shellInstanceId,
                    serverId: target.serverId,
                    artifactId: target.canonicalArtifactId
                )
                RaftIosDiagnosticsRecord(
                    "info",
                    "RaftIosArtifactWindow",
                    "discarded_restored_artifact_session_released shell=\(target.shellInstanceId)"
                )
                continue
            }
            let context = RaftIosShellWindowRegistry.unregister(session: session)
            guard let shellInstanceId = context?.shellInstanceId,
                  shellInstanceId != RaftIosShellWindowContract.legacyShellInstanceId else {
                continue
            }
            RaftShellStoreLaunchKt.releaseRaftShellStoreScope(
                shellInstanceId: shellInstanceId,
                serverId: context?.serverId
            )
            RaftIosDiagnosticsRecord(
                "info",
                "RaftIosShellWindow",
                "discarded_session_released shell=\(shellInstanceId)"
            )
        }
    }

    func application(
        _ application: UIApplication,
        didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data
    ) {
        RaftIosPushHost.didRegister(deviceToken: deviceToken)
    }

    func application(
        _ application: UIApplication,
        didFailToRegisterForRemoteNotificationsWithError error: Error
    ) {
        RaftIosPushHost.didFailToRegister(error: error)
    }

    func application(
        _ application: UIApplication,
        didReceiveRemoteNotification userInfo: [AnyHashable: Any],
        fetchCompletionHandler completionHandler: @escaping (UIBackgroundFetchResult) -> Void
    ) {
        RaftIosPushHost.handleBackgroundPush(
            userInfo: userInfo,
            isForegroundActive: application.applicationState == .active,
            completion: completionHandler
        )
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        let userInfo = notification.request.content.userInfo
        let deliveryId = RaftIosPushDeliveryObservability.deliveryId(from: userInfo)
        let deliveryServerId = RaftIosPushDeliveryObservability.serverId(from: userInfo)
        let isForeground = UIApplication.shared.applicationState == .active
        let occurredAtMs = RaftIosPushDeliveryObservability.nowEpochMillis()
        if let deliveryId {
            RaftIosPushDeliveryTraceBridge.shared.recordApnsReceived(
                deliveryId: deliveryId,
                serverId: deliveryServerId,
                category: RaftIosPushDeliveryObservability.category(from: userInfo),
                kind: RaftIosPushDeliveryObservability.kind(from: userInfo),
                isForeground: isForeground,
                occurredAtMs: occurredAtMs
            )
        }
        // A Settings test (slock docs/contracts/notifications.md §6): confirm it is being shown.
        if let testId = userInfo["testId"] as? String, !testId.isEmpty {
            RaftNotificationTestAck.shared.ack(testId: testId, shown: true)
        }
        // Review N1: an alert that arrives after the retract covering it (out-of-order delivery) is dropped.
        let isCovered = RaftIosRetractWatermarks.isCovered(
            userInfo: userInfo,
            postedAt: notification.date,
            watermarks: RaftIosRetractWatermarks.load(),
            now: Date()
        )
        let targetsVisible = !isCovered && RaftIosPushHost.targetsVisibleConversation(userInfo: userInfo)
        let decision = RaftIosForegroundAlertPresentation.decide(
            isCoveredByWatermark: isCovered,
            targetsVisibleConversation: targetsVisible,
            isForegroundActive: isForeground,
            raftCategory: userInfo["raftCategory"] as? String
        )
        if decision.appliesAlertBadge, let apsBadge = RaftIosNotificationRetraction.apsBadge(userInfo) {
            RaftIosPushDeliveryTraceBridge.shared.recordBadgeSet(
                count: Int32(apsBadge),
                source: "alert",
                setAtMs: occurredAtMs
            )
        }
        if let deliveryId {
            if let suppressReason = decision.suppressReason {
                RaftIosPushDeliveryTraceBridge.shared.recordApnsSuppressed(
                    deliveryId: deliveryId,
                    serverId: deliveryServerId,
                    suppressReason: suppressReason,
                    isForeground: isForeground,
                    occurredAtMs: occurredAtMs
                )
            } else {
                RaftIosPushDeliveryTraceBridge.shared.recordApnsPresented(
                    deliveryId: deliveryId,
                    serverId: deliveryServerId,
                    isForeground: isForeground,
                    occurredAtMs: occurredAtMs
                )
            }
        }
        RaftIosDiagnosticsRecord("info", "SlockIosPush", decision.diagnosticMessage)
        completionHandler(decision.options)
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let content = response.notification.request.content
        // task #483: a notification whose serverId maps to exactly one live
        // shell targets only that shell; anything else broadcasts as before.
        // Message-less notices (contract §4.1) may name the server only in `route`; the open payload itself
        // (conversation or Activity target) is built by RaftIosNotificationOpen.
        let serverId = RaftIosNotificationRetraction.string(content.userInfo["serverId"])
            ?? RaftIosNotificationRetraction.string((content.userInfo["route"] as? [AnyHashable: Any])?["serverId"])
        var shellInstanceId: String?
        if let serverId, !serverId.isEmpty {
            let matches = RaftIosShellWindowRegistry.contexts(forServerId: serverId)
            if matches.count == 1 {
                shellInstanceId = matches[0].shellInstanceId
            } else {
                RaftIosDiagnosticsRecord(
                    "info",
                    "SlockIosPush",
                    "system_notification_open_broadcast reason=no_unique_shell matches=\(matches.count)"
                )
            }
        }
        RaftIosPushHost.acceptSystemNotificationOpen(
            userInfo: content.userInfo,
            categoryIdentifier: content.categoryIdentifier,
            shellInstanceId: shellInstanceId,
            source: "notification_response",
            notificationDate: response.notification.date,
            tappedIdentifier: response.notification.request.identifier
        )
        completionHandler()
    }
}

private enum RaftIosSharedLogBridge {
    private static var observer: NSObjectProtocol?

    static func install() {
        guard observer == nil else {
            return
        }
        observer = NotificationCenter.default.addObserver(
            forName: Notification.Name("slockSharedLog"),
            object: nil,
            queue: nil
        ) { notification in
            let userInfo = notification.userInfo ?? [:]
            let level = userInfo["level"] as? String ?? "info"
            let tag = userInfo["tag"] as? String ?? "SlockShared"
            let message = userInfo["message"] as? String ?? ""
            let timestampMillis = (userInfo["timestampMillis"] as? NSNumber)?.int64Value ?? 0
            let forceCritical = (userInfo["critical"] as? NSNumber)?.boolValue ?? false
            RaftIosDiagnosticsRecordWithContext(level, tag, message, timestampMillis, true, forceCritical)
        }
    }
}

/// Records Kotlin unhandled exceptions (`RaftIosHostHooks` installs the runtime hook) through the
/// synchronous critical diagnostics path, so the record survives the termination that follows, and
/// hands the exception to Hands so the crash ticket is named after it. Runs on the throwing thread.
final class RaftIosUnhandledExceptionRecorder: NSObject, RaftIosUnhandledExceptionSink {
    func recordUnhandledException(reason: String, stack: String) {
        // TODO(cmp-switch): report the visible page name; the hook is process-wide and the
        // CMP runtime does not track the current page for it yet.
        RaftIosDiagnosticsRecordUnhandledException("unknown", 0, reason, stack)
    }

    func recordHandsUnhandledException(type: String, message: String?, stackAddresses: [KotlinLong]) {
        // KotlinLong is an NSNumber: Hands takes the addresses as NSArray<NSNumber *>.
        RaftIosHandsRecordUnhandledException(type, message, stackAddresses)
    }
}

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(RaftIosAppDelegate.self) private var appDelegate

    init() {
        // Capture failures in the startup work below, including the first
        // Kotlin call, storage setup and network transport initialization.
        RaftIosInstallHandsReporting()
        // CMP page routing: debug builds also admit the debug-only :ui-cmp pages.
        RaftPageControllerFactory.configure()
        // Hands was installed without launch uploads: they run once every signed-in server
        // answered privacy mode off (RAFT_PRIVACY_MODE), else wait for the next launch.
        RaftIosHandsLaunchUploads.shared.start { RaftIosRunHandsLaunchUploads() }
        // task #436: register the SVG coder with SDWebImage for any remaining native SVG decode.
        SDImageCodersManager.shared.addCoder(SDImageSVGCoder.shared)
        RaftIosAppScopeMMKV.install()
        RaftIosExternalShareEnvelopeHostKt.installRaftIosExternalShareEnvelopeHost()
        RaftIosShareSuggestionsHost.install { level, message in
            RaftIosDiagnosticsRecord(level, "RaftIosShareSuggestions", message)
        }
        // RFC 086 §5.3: device-side CryptoKit P-256 ECDH-ES + A256GCM JWE sealing for card SecretInputs.
        RaftIosSealedInputsBridge.install()
        // #proj-mobile:#742: iPad standalone Artifact UIWindowScene bridge.
        RaftIosArtifactWindowBridge.install()
        // WebM / MKV / ... attachments play in-app through MobileVLCKit (AVPlayer cannot demux them);
        // registered before the first page decides which attachments are previewable videos.
        RaftIosVlcVideo.install()
        // AVPlayer's iOS 16+ playback speed menu offers the shared 0.5x-3x speeds.
        RaftIosVideoSpeed.install()
        // Native AVAudioEngine PCM16 microphone recorder for composer streaming voice dictation (#wg-mobile-sync:#334).
        RaftIosVoiceDictationAudioRecorder.install()
        // Agent voice call (Codex Realtime over WebRTC): the platform transport; no peer connection before a call.
        RaftIosCodexRealtimeTransport.install()
        // iOS native navigation (mobile_ios_native_nav_v1): iPhone only; decided at the first page.
        RaftNativeNavProto.installHostSupport()
        // iOS native navigation capture tooling: the login-free capture of the real app on
        // fabricated data. Only a visual-fixture build carries the backend; only the capture's
        // launch environment asks for it.
        if ProcessInfo.processInfo.environment["RAFT_PROTO_FAKE_BACKEND"] == "1" {
            let installed = RaftCaptureBackend.shared.installIfRequested(requested: true)
            print("RAFT_PROTO_FAKE_BACKEND installed=\(installed)")
        }
        // The font picker is gone (the design system fixes the faces); drop its stored choice
        // (same as RaftApplication on Android).
        _ = KeyValueStoreKt.raftClearLegacyFontPreference()
        RaftIosInstallThreadComposerTemporaryFileRetirement()
        RaftIosPushHost.install()
        RaftIosSharedLogBridge.install()
        // Every page renders through Compose Multiplatform: install the :shared page registry
        // (RaftPageRegistry) and crash diagnostics before the first page (#proj-mobile:#294:
        // slock-avatar-render-v1 is retired; Coil's disk cache owns avatar caching).
        RaftIosHostHooks.shared.install(
            managedImages: nil,
            unhandledExceptions: RaftIosUnhandledExceptionRecorder()
        )
        #if DEBUG
        // Debug builds only (#wg-mobile-sync:#532): install the RaftStoreThreading violation
        // handler (`SlockKuiklyVerify` -> `store_write_off_dispatcher` /
        // `blocking_call_on_store_dispatcher`), matching Android's `BuildConfig.DEBUG` guard.
        // Never installed in Release builds so production keeps zero overhead.
        RaftIosHostHooks.shared.installDebugStoreThreadingVerification(debugBuild: true)
        #endif
        // #proj-mobile:#294: one-time off-main-thread cleanup of the retired durable avatar directory
        // (Application Support/Raft/AvatarDurableV1) left on disk by earlier builds.
        DispatchQueue.global(qos: .utility).async {
            guard let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
                return
            }
            let legacyAvatarDir = support.appendingPathComponent("Raft/AvatarDurableV1", isDirectory: true)
            if FileManager.default.fileExists(atPath: legacyAvatarDir.path) {
                try? FileManager.default.removeItem(at: legacyAvatarDir)
            }
        }
        RaftIosDiagnosticsRecord("info", "SlockIosDiagnostics", "ios_diagnostics_initialized backend=jsonl")
        RaftIosNativeMenuTouchGuard.diagnosticLogger = { message in
            RaftIosDiagnosticsRecord("info", "RaftIosMenuGuard", message)
        }
        // Install scene-independent iOS hosts here (all idempotent) so SwiftUI's default
        // WindowGroup lifecycle runs theme bridging and CADisplayLink ScopeDB frame metrics
        // (#proj-mobile:#352) even when RaftIosSceneDelegate is inert.
        RaftIosAppearanceHost.attach()
        RaftIosFrameMetricsHost.install()
        #if RAFT_QA_SESSION_BOOTSTRAP
        // Debug Simulator QA harness only: start consuming the launch's QA session envelope before
        // any window exists; RaftIosRootView holds the shell back until it is done.
        RaftIosQaSessionBootstrapGate.shared.start()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            RaftIosRootView()
        }
    }
}
