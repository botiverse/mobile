import Foundation
import UserNotifications

/// One `notification:retract` (socket) or APNs `type: "retract"` push: close the delivered notifications of
/// `groupKey` whose `seq <= throughSeq` (the whole group when `throughSeq` is nil). Contract
/// docs/contracts/notifications.md §4.2 / §5.
struct RaftIosNotificationRetract: Equatable {
    let serverId: String
    let groupKey: String
    let conversationId: String
    /// nil = every notification of the group.
    let throughSeq: Int64?
    /// Badge to apply afterwards (APNs only; the socket event carries none).
    let badge: Int?
    /// Triggering server's badge term (`slock#17388`, APNs only).
    let serverBadge: Int?
    /// Server UTC epoch milliseconds when the badge term was computed (`slock#17388`, APNs only).
    let computedAt: Int64?
    /// Per-server read authority sequence reflected in `serverBadge` (`slock#17388`, APNs only).
    let readSeq: Int64?

    init(
        serverId: String,
        groupKey: String,
        conversationId: String,
        throughSeq: Int64?,
        badge: Int?,
        serverBadge: Int? = nil,
        computedAt: Int64? = nil,
        readSeq: Int64? = nil
    ) {
        self.serverId = serverId
        self.groupKey = groupKey
        self.conversationId = conversationId
        self.throughSeq = throughSeq
        self.badge = badge
        self.serverBadge = serverBadge
        self.computedAt = computedAt
        self.readSeq = readSeq
    }
}

/// One APNs `type: "sync"` background push carrying legacy `badge` and/or versioned per-server term (`slock#17388`).
struct RaftIosNotificationSync: Equatable {
    let badge: Int?
    let serverId: String?
    let serverBadge: Int?
    let computedAt: Int64?
    let readSeq: Int64?

    init(
        badge: Int?,
        serverId: String? = nil,
        serverBadge: Int? = nil,
        computedAt: Int64? = nil,
        readSeq: Int64? = nil
    ) {
        self.badge = badge
        self.serverId = serverId
        self.serverBadge = serverBadge
        self.computedAt = computedAt
        self.readSeq = readSeq
    }
}

/// Resolution of a background `sync` or `retract` push's OS icon badge write.
enum RaftIosBackgroundBadgeDecision: Equatable {
    case apply(badge: Int)
    case skip(reason: String)
}

/// A background (`content-available`) push this app acts on. Alert pushes are not represented.
enum RaftIosBackgroundPush: Equatable {
    case sync(RaftIosNotificationSync)
    case retract(RaftIosNotificationRetract)
}

/// Pure parsing / matching for notification retraction, plus a small applier over
/// `UNUserNotificationCenter`. No `shared` / UIKit dependency so unit tests compile it directly.
enum RaftIosNotificationRetraction {
    static let socketEventName = "notification:retract"

    // MARK: Parsing

    /// APNs background push (`type: "sync" | "retract"`). Any other `type` (including `alert`) returns nil.
    static func parseBackgroundPush(_ userInfo: [AnyHashable: Any]) -> RaftIosBackgroundPush? {
        switch string(userInfo["type"])?.lowercased() {
        case "sync":
            return .sync(parseSync(userInfo))
        case "retract":
            return parseRetract(userInfo).map { .retract($0) }
        default:
            return nil
        }
    }

    /// Parses an APNs `type: "sync"` payload including optional versioned per-server term fields (`slock#17388`).
    static func parseSync(_ payload: [AnyHashable: Any]) -> RaftIosNotificationSync {
        RaftIosNotificationSync(
            badge: badge(payload["badge"]),
            serverId: string(payload["serverId"]),
            serverBadge: nonNegativeInt(payload["serverBadge"]),
            computedAt: computedAt(payload["computedAt"]),
            readSeq: readSeq(payload["readSeq"])
        )
    }

    /// Socket `notification:retract` raw JSON payload (no `type` key, no badge).
    static func parseSocketRetract(rawPayload: String) -> RaftIosNotificationRetract? {
        guard
            let data = rawPayload.data(using: .utf8),
            let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return nil }
        return parseRetract(object)
    }

    /// Retract body shared by both transports. Needs a group: `groupKey`, or `serverId` + `conversationId`.
    /// `throughSeq` null / absent / empty string = whole group; any other non-integer value rejects the payload.
    static func parseRetract(_ payload: [AnyHashable: Any]) -> RaftIosNotificationRetract? {
        let serverId = string(payload["serverId"]) ?? ""
        let conversationId = string(payload["conversationId"]) ?? ""
        guard let groupKey = string(payload["groupKey"]) ?? groupKey(serverId: serverId, conversationId: conversationId) else {
            return nil
        }
        let throughSeq: Int64?
        let rawThrough = payload["throughSeq"]
        if rawThrough == nil || rawThrough is NSNull || (rawThrough as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == true {
            throughSeq = nil
        } else if let value = int64(rawThrough) {
            throughSeq = value
        } else {
            return nil
        }
        return RaftIosNotificationRetract(
            serverId: serverId,
            groupKey: groupKey,
            conversationId: conversationId,
            throughSeq: throughSeq,
            badge: badge(payload["badge"]),
            serverBadge: nonNegativeInt(payload["serverBadge"]),
            computedAt: computedAt(payload["computedAt"]),
            readSeq: readSeq(payload["readSeq"])
        )
    }

    // MARK: Matching

    /// Identifiers of delivered notifications the retract closes. A notification's group is its
    /// `userInfo.groupKey`, else `serverId:conversationId`; one without a group never matches. In a matching
    /// group, a notification without `seq` is removed as well.
    static func identifiersToRemove(
        delivered: [(identifier: String, userInfo: [AnyHashable: Any])],
        retract: RaftIosNotificationRetract
    ) -> [String] {
        delivered.compactMap { item in
            let userInfo = item.userInfo
            guard notificationGroupKey(userInfo) == retract.groupKey else { return nil }
            guard let through = retract.throughSeq, let seq = int64(userInfo["seq"]) else {
                return item.identifier
            }
            return seq <= through ? item.identifier : nil
        }
    }

    /// A delivered / presented notification's group: `userInfo.groupKey`, else `serverId:conversationId`.
    static func notificationGroupKey(_ userInfo: [AnyHashable: Any]) -> String? {
        string(userInfo["groupKey"])
            ?? groupKey(serverId: string(userInfo["serverId"]) ?? "", conversationId: string(userInfo["conversationId"]) ?? "")
    }

    // MARK: Applying

    /// Records the retract's watermark (`RaftIosRetractWatermarks`, so a late alert of the group is dropped
    /// too), removes the matching delivered notifications plus any other delivered one a watermark covers
    /// (and any explicit [extraIdentifiersToRemove]), then applies `retract.badge` through [badgeSetter]
    /// (skipped when nil or the payload has no badge), then calls [completion] with the removed count.
    static func apply(
        _ retract: RaftIosNotificationRetract,
        center: UNUserNotificationCenter = .current(),
        defaults: UserDefaults = .standard,
        extraIdentifiersToRemove: [String] = [],
        badgeOverride: Int? = nil,
        badgeSetter: ((Int, @escaping () -> Void) -> Void)? = nil,
        completion: @escaping (Int) -> Void = { _ in }
    ) {
        let watermarks = RaftIosRetractWatermarks.record(retract, defaults: defaults)
        center.getDeliveredNotifications { notifications in
            let delivered = notifications.map {
                (identifier: $0.request.identifier, userInfo: $0.request.content.userInfo)
            }
            var identifiers = identifiersToRemove(delivered: delivered, retract: retract)
            var matched = Set(identifiers)
            let covered = RaftIosRetractWatermarks.coveredIdentifiers(
                delivered: notifications.map(RaftIosRetractWatermarks.deliveredItem),
                watermarks: watermarks,
                now: Date()
            )
            for id in covered where matched.insert(id).inserted {
                identifiers.append(id)
            }
            for id in extraIdentifiersToRemove where !id.isEmpty && matched.insert(id).inserted {
                identifiers.append(id)
            }
            if !identifiers.isEmpty {
                center.removeDeliveredNotifications(withIdentifiers: identifiers)
            }
            guard let badge = badgeOverride ?? retract.badge, let badgeSetter else {
                completion(identifiers.count)
                return
            }
            badgeSetter(badge) { completion(identifiers.count) }
        }
    }

    /// Local in-app read (`RaftConversationReadHost`): closes every delivered notification of
    /// `serverId:conversationId` and records a whole-group watermark so late out-of-order alerts for
    /// the just-read messages are suppressed too. Never carries a badge (Kotlin `bridge.appBadge`
    /// owns the foreground icon badge).
    static func localReadRetract(serverId: String, conversationId: String) -> RaftIosNotificationRetract? {
        guard let cleanServerId = string(serverId),
              let cleanConversationId = string(conversationId),
              let groupKey = groupKey(serverId: cleanServerId, conversationId: cleanConversationId)
        else {
            return nil
        }
        return RaftIosNotificationRetract(
            serverId: cleanServerId,
            groupKey: groupKey,
            conversationId: cleanConversationId,
            throughSeq: nil,
            badge: nil
        )
    }

    /// Retract descriptor for clearing sibling delivered notifications when the user taps an alert
    /// belonging to a conversation (`didReceive response` / cold-launch tap). Message-less notices
    /// (`reminder`, `system_notice`, `test`, `app` routes) and background `sync` / `retract` pushes
    /// return nil so distinct reminders/notices are not wiped together.
    static func tappedSiblingRetract(userInfo: [AnyHashable: Any]) -> RaftIosNotificationRetract? {
        if let type = string(userInfo["type"])?.lowercased(), type == "sync" || type == "retract" {
            return nil
        }
        let route = userInfo["route"] as? [AnyHashable: Any]
        let routeType = string(route?["type"])?.lowercased()
        if routeType == "app" {
            return nil
        }
        let raftCategory = string(userInfo["raftCategory"])?.lowercased()
        let messageLessCategories: Set<String> = ["reminder", "system_notice", "test"]
        if let raftCategory, messageLessCategories.contains(raftCategory) {
            return nil
        }
        let serverId = string(userInfo["serverId"]) ?? string(route?["serverId"]) ?? ""
        let taskConversationChannelId =
            string(userInfo["taskConversationChannelId"])
                ?? (routeType == "task" ? string(userInfo["conversationId"]) : nil)
        let conversationId =
            taskConversationChannelId
                ?? string(userInfo["conversationId"])
                ?? string(userInfo["threadId"])
                ?? string(userInfo["channelId"])
                ?? string(route?["channelId"])
                ?? ""
        guard !conversationId.isEmpty else {
            return nil
        }
        guard let resolvedGroupKey =
            notificationGroupKey(userInfo)
                ?? groupKey(serverId: serverId, conversationId: conversationId)
        else {
            return nil
        }
        return RaftIosNotificationRetract(
            serverId: serverId,
            groupKey: resolvedGroupKey,
            conversationId: conversationId,
            throughSeq: nil,
            badge: nil
        )
    }

    /// Whether a priority-5 APNs background (`content-available`) `sync` or `retract` push may write
    /// its `badge` to the OS app icon. While the app is `.active` in the foreground, Kotlin's
    /// `bridge.appBadge` is the authoritative badge owner and delayed background pushes must not
    /// clobber it with an older count.
    static func shouldApplyBackgroundPushBadge(badge: Int?, isForegroundActive: Bool) -> Bool {
        guard badge != nil else { return false }
        return !isForegroundActive
    }

    /// Resolves whether a background `sync` or `retract` push writes an icon badge count.
    /// When `serverId`, `serverBadge`, and `computedAt` are all present (`slock#17388`), delegates
    /// per-server watermark / hold evaluation to [applyVersionedTerm] (returning `nil` on stale drop).
    /// When versioned fields are absent (older server), preserves legacy `badge` behavior.
    static func resolveBackgroundPushBadge(
        serverId: String?,
        serverBadge: Int?,
        computedAt: Int64?,
        readSeq: Int64?,
        legacyBadge: Int?,
        isForegroundActive: Bool,
        applyVersionedTerm: (String, Int, Int64, Int64, Int?) -> Int?
    ) -> RaftIosBackgroundBadgeDecision {
        if let serverId, !serverId.isEmpty, let serverBadge, let computedAt {
            guard let effectiveTotal = applyVersionedTerm(serverId, serverBadge, computedAt, readSeq ?? 0, legacyBadge) else {
                return .skip(reason: "stale_dropped")
            }
            if isForegroundActive {
                return .skip(reason: "foreground_active")
            }
            return .apply(badge: effectiveTotal)
        }
        guard let legacyBadge else {
            return .skip(reason: "missing_badge")
        }
        if isForegroundActive {
            return .skip(reason: "foreground_active")
        }
        return .apply(badge: legacyBadge)
    }

    // MARK: Value helpers

    static func groupKey(serverId: String, conversationId: String) -> String? {
        serverId.isEmpty || conversationId.isEmpty ? nil : "\(serverId):\(conversationId)"
    }

    static func string(_ value: Any?) -> String? {
        guard let value = value as? String else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    /// Integer from Int / Int64 / NSNumber (not a boolean, integral only) / decimal string.
    static func int64(_ value: Any?) -> Int64? {
        // NSNumber first: a boolean (CFBoolean, also what a Swift Bool bridges to) would otherwise
        // bridge to Int. Do not test `is Bool`: NSNumber(1) matches it.
        switch value {
        case let value as NSNumber:
            if CFGetTypeID(value) == CFBooleanGetTypeID() { return nil }
            let double = value.doubleValue
            guard double.isFinite, double.rounded() == double else { return nil }
            return value.int64Value
        case let value as Int:
            return Int64(value)
        case let value as Int64:
            return value
        case let value as String:
            return Int64(value.trimmingCharacters(in: .whitespacesAndNewlines))
        default:
            return nil
        }
    }

    /// Strict JSON integer (Int / Int64 / non-boolean integral NSNumber). Rejects strings, booleans,
    /// floating-point numbers, and null. Used for APNs `computedAt`, `readSeq`, and `serverBadge`.
    static func strictInt64(_ value: Any?) -> Int64? {
        switch value {
        case is Bool:
            return nil
        case let value as Int:
            return Int64(value)
        case let value as Int64:
            return value
        case let value as NSNumber:
            if CFGetTypeID(value) == CFBooleanGetTypeID() { return nil }
            let double = value.doubleValue
            guard double.isFinite, double.rounded() == double else { return nil }
            return value.int64Value
        default:
            return nil
        }
    }

    /// Strict positive integer UTC epoch milliseconds (`computedAt`, never an ISO string).
    static func computedAt(_ value: Any?) -> Int64? {
        guard let parsed = strictInt64(value), parsed > 0 else { return nil }
        return parsed
    }

    /// Strict non-negative integer `readSeq` (0 means no read mutation yet on that server).
    static func readSeq(_ value: Any?) -> Int64? {
        guard let parsed = strictInt64(value), parsed >= 0 else { return nil }
        return parsed
    }

    /// Strict non-negative integer count (`serverBadge`).
    static func nonNegativeInt(_ value: Any?) -> Int? {
        guard let parsed = strictInt64(value), parsed >= 0, parsed <= Int64(Int.max) else { return nil }
        return Int(parsed)
    }

    static func badge(_ value: Any?) -> Int? {
        guard let value = int64(value) else { return nil }
        return Int(clamping: max(0, value))
    }

    /// Extracts `aps.badge` from an APNs `userInfo` dictionary, or nil when absent/non-numeric.
    static func apsBadge(_ userInfo: [AnyHashable: Any]) -> Int? {
        badge((userInfo["aps"] as? [AnyHashable: Any])?["badge"])
    }

    /// Extracts message `seq` from an APNs `userInfo` dictionary, or nil when absent/non-numeric.
    static func seq(_ userInfo: [AnyHashable: Any]) -> Int64? {
        int64(userInfo["seq"])
    }
}

/// "Retracted through" mark of one group (review N1): alert and retract pushes can arrive out of order
/// (APNs priority 10 vs 5, socket vs APNs), so an alert with `seq <= throughSeq` may land after its retract.
struct RaftIosRetractWatermark: Equatable {
    /// nil = the whole group ("all").
    let throughSeq: Int64?
    let recordedAt: Date
}

/// Persisted per-`groupKey` watermarks of applied retracts (UserDefaults). Pure merge / coverage logic plus
/// thin load / save / sweep wrappers.
///
/// Coverage of a notification of group G with watermark W (only while W is younger than [lifetime]):
/// - W has `throughSeq` and the notification has a `seq`: covered iff `seq <= throughSeq`.
/// - Otherwise (W is "all", or the notification has no `seq`): covered iff the notification was posted no later
///   than `W.recordedAt + lateArrivalGrace`. A seq cannot tell an old alert from a new one under "all", and a
///   late alert is by definition posted after the retract; the short grace catches the out-of-order arrival
///   without suppressing genuinely new alerts of that group for days. Unknown post date: not covered.
enum RaftIosRetractWatermarks {
    static let defaultsKey = "raftIosRetractWatermarks.v1"
    static let lifetime: TimeInterval = 3 * 24 * 60 * 60
    static let maxEntries = 200
    static let lateArrivalGrace: TimeInterval = 60

    private static let lock = NSLock()

    // MARK: Pure

    /// [watermarks] with the retract merged in (a newer numeric mark keeps the larger `throughSeq`; "all" or
    /// numeric after "all" replaces it; `recordedAt` = [now]), expired entries dropped, and the oldest entries
    /// evicted beyond [maxEntries].
    static func recording(
        groupKey: String,
        throughSeq: Int64?,
        into watermarks: [String: RaftIosRetractWatermark],
        now: Date
    ) -> [String: RaftIosRetractWatermark] {
        var result = pruned(watermarks, now: now)
        var through = throughSeq
        if let new = throughSeq, let old = result[groupKey]?.throughSeq {
            through = max(new, old)
        }
        result[groupKey] = RaftIosRetractWatermark(throughSeq: through, recordedAt: now)
        if result.count > maxEntries {
            let oldest = result.sorted { $0.value.recordedAt < $1.value.recordedAt }.prefix(result.count - maxEntries)
            for (key, _) in oldest { result.removeValue(forKey: key) }
        }
        return result
    }

    /// Drops entries older than [lifetime] (and ones recorded in the future, i.e. after a clock change).
    static func pruned(_ watermarks: [String: RaftIosRetractWatermark], now: Date) -> [String: RaftIosRetractWatermark] {
        watermarks.filter { isLive($0.value, now: now) }
    }

    static func isCovered(
        groupKey: String?,
        seq: Int64?,
        postedAt: Date? = nil,
        watermarks: [String: RaftIosRetractWatermark],
        now: Date
    ) -> Bool {
        guard let groupKey, let mark = watermarks[groupKey], isLive(mark, now: now) else { return false }
        if let through = mark.throughSeq, let seq {
            return seq <= through
        }
        guard let postedAt else { return false }
        return postedAt <= mark.recordedAt.addingTimeInterval(lateArrivalGrace)
    }

    static func isCovered(
        userInfo: [AnyHashable: Any],
        postedAt: Date?,
        watermarks: [String: RaftIosRetractWatermark],
        now: Date
    ) -> Bool {
        isCovered(
            groupKey: RaftIosNotificationRetraction.notificationGroupKey(userInfo),
            seq: RaftIosNotificationRetraction.int64(userInfo["seq"]),
            postedAt: postedAt,
            watermarks: watermarks,
            now: now
        )
    }

    /// `#proj-mobile:#437`: returns true when a retract push covering this notification arrived
    /// before the user tapped it (`read_before_open` on `mobile.push.opened`).
    ///
    /// Mirrors [isCovered], except that when `postedAt` is unavailable (e.g. cold launch via
    /// `launchOptions[.remoteNotification]`) and the watermark is whole-group (no `throughSeq`),
    /// a live watermark for the group still classifies as `read_before_open = true`.
    static func isReadBeforeOpen(
        userInfo: [AnyHashable: Any],
        postedAt: Date?,
        watermarks: [String: RaftIosRetractWatermark],
        now: Date
    ) -> Bool {
        guard let groupKey = RaftIosNotificationRetraction.notificationGroupKey(userInfo),
              let mark = watermarks[groupKey],
              isLive(mark, now: now)
        else { return false }
        if let through = mark.throughSeq, let seq = RaftIosNotificationRetraction.int64(userInfo["seq"]) {
            return seq <= through
        }
        if let postedAt {
            return postedAt <= mark.recordedAt.addingTimeInterval(lateArrivalGrace)
        }
        return true
    }

    /// Identifiers of [delivered] notifications a watermark covers.
    static func coveredIdentifiers(
        delivered: [(identifier: String, userInfo: [AnyHashable: Any], date: Date)],
        watermarks: [String: RaftIosRetractWatermark],
        now: Date
    ) -> [String] {
        guard !watermarks.isEmpty else { return [] }
        return delivered.compactMap { item in
            isCovered(userInfo: item.userInfo, postedAt: item.date, watermarks: watermarks, now: now)
                ? item.identifier : nil
        }
    }

    static func deliveredItem(_ notification: UNNotification) -> (identifier: String, userInfo: [AnyHashable: Any], date: Date) {
        (notification.request.identifier, notification.request.content.userInfo, notification.date)
    }

    private static func isLive(_ mark: RaftIosRetractWatermark, now: Date) -> Bool {
        let age = now.timeIntervalSince(mark.recordedAt)
        return age >= -lateArrivalGrace && age < lifetime
    }

    // MARK: Persistence

    /// Stored as `[groupKey: ["at": seconds since 1970, "through": Int64 (absent = all)]]`.
    static func load(defaults: UserDefaults = .standard, now: Date = Date()) -> [String: RaftIosRetractWatermark] {
        lock.lock()
        defer { lock.unlock() }
        return pruned(loadUnlocked(defaults), now: now)
    }

    /// Records [retract] and returns the stored (pruned) watermarks.
    @discardableResult
    static func record(
        _ retract: RaftIosNotificationRetract,
        defaults: UserDefaults = .standard,
        now: Date = Date()
    ) -> [String: RaftIosRetractWatermark] {
        lock.lock()
        defer { lock.unlock() }
        let updated = recording(
            groupKey: retract.groupKey,
            throughSeq: retract.throughSeq,
            into: loadUnlocked(defaults),
            now: now
        )
        defaults.set(updated.mapValues(encode), forKey: defaultsKey)
        return updated
    }

    /// Removes delivered notifications a stored watermark covers (app activation: a retract may have been
    /// applied while a late alert was already posted, or the background retract was never delivered first).
    static func removeCoveredDelivered(
        center: UNUserNotificationCenter = .current(),
        defaults: UserDefaults = .standard,
        completion: @escaping (Int) -> Void = { _ in }
    ) {
        let watermarks = load(defaults: defaults)
        guard !watermarks.isEmpty else {
            completion(0)
            return
        }
        center.getDeliveredNotifications { notifications in
            let identifiers = coveredIdentifiers(
                delivered: notifications.map(deliveredItem),
                watermarks: watermarks,
                now: Date()
            )
            if !identifiers.isEmpty {
                center.removeDeliveredNotifications(withIdentifiers: identifiers)
            }
            completion(identifiers.count)
        }
    }

    /// Clears all persisted retract watermarks (e.g. on sign-out so a signed-out account leaves no state).
    static func clearAll(defaults: UserDefaults = .standard) {
        lock.lock()
        defer { lock.unlock() }
        defaults.removeObject(forKey: defaultsKey)
    }

    private static func loadUnlocked(_ defaults: UserDefaults) -> [String: RaftIosRetractWatermark] {
        guard let raw = defaults.dictionary(forKey: defaultsKey) else { return [:] }
        var result: [String: RaftIosRetractWatermark] = [:]
        for (key, value) in raw {
            guard let entry = value as? [String: Any], let at = (entry["at"] as? NSNumber)?.doubleValue else { continue }
            let through = RaftIosNotificationRetraction.int64(entry["through"])
            if entry["through"] != nil && through == nil { continue }
            result[key] = RaftIosRetractWatermark(throughSeq: through, recordedAt: Date(timeIntervalSince1970: at))
        }
        return result
    }

    private static func encode(_ mark: RaftIosRetractWatermark) -> [String: Any] {
        var entry: [String: Any] = ["at": mark.recordedAt.timeIntervalSince1970]
        if let through = mark.throughSeq { entry["through"] = NSNumber(value: through) }
        return entry
    }
}

/// System-notification tap -> the `slockSystemNotificationOpen` payload shared opens (contract §4.1, §4.5).
/// Pure: no UIKit / shared dependency.
enum RaftIosNotificationOpen {
    /// `slockNotificationTarget` value: "switch to `slockNotificationServerId` and open its Activity tab".
    static let activityTarget = "activity"
    /// `slockNotificationTarget` value: "switch to `slockNotificationServerId` and open `slockNotificationAppId`'s detail".
    static let appTarget = "app"

    /// A conversation target when the legacy top-level fields or a `channel` / `dm` / `thread` / `task`
    /// `route` yield one (unchanged output). Otherwise, for a payload that names a server (a message-less
    /// `reminder` / `system_notice` / `test`, an `agent` route, `route: null` + `routeUrl: /s/<slug>/activity`),
    /// an Activity target of that server. nil without a server, and for background `sync` / `retract` pushes
    /// (a background launch also carries `launchOptions[.remoteNotification]`).
    static func sanitizedPayload(
        userInfo: [AnyHashable: Any],
        categoryIdentifier: String? = nil,
        shellInstanceId: String? = nil
    ) -> [String: String]? {
        func stringValue(_ key: String) -> String? {
            RaftIosNotificationRetraction.string(userInfo[key])
        }
        if let type = stringValue("type")?.lowercased(), type == "sync" || type == "retract" {
            return nil
        }

        let supportedKinds: Set<String> = ["channel", "dm", "thread"]
        // Unified notifications (docs/contracts/notifications.md §4.5): newer servers also send a `route`
        // object. Legacy fields are derived from it; explicit valid top-level legacy fields still win, so
        // older servers keep working unchanged.
        let route = userInfo["route"] as? [AnyHashable: Any]
        func routeValue(_ key: String) -> String? {
            RaftIosNotificationRetraction.string(route?[key])
        }
        var routeKind: String?
        var routeChannelId: String?
        var routeThreadId: String?
        var routeParentChannelId: String?
        var routeParentMessageId: String?
        var routeTaskId: String?
        var routeTaskConversationChannelId: String?
        var routeTaskMessageId: String?
        let routeType = routeValue("type")
        let raftCategory = stringValue("raftCategory")
        let targetShellId =
            RaftIosNotificationRetraction.string(shellInstanceId) ?? stringValue("slockShellInstanceId")
        if routeType == "app",
           let appServerId = routeValue("serverId") ?? stringValue("serverId"),
           let appId = routeValue("appId")
        {
            var payload = [
                "slockNotificationServerId": appServerId,
                "slockNotificationTarget": appTarget,
                "slockNotificationAppId": appId,
            ]
            if let id = stringValue("id") { payload["slockNotificationId"] = id }
            if let groupKey = stringValue("groupKey") { payload["slockNotificationGroupKey"] = groupKey }
            if let raftCategory { payload["slockNotificationRaftCategory"] = raftCategory }
            if let targetShellId { payload["slockShellInstanceId"] = targetShellId }
            return payload
        }
        switch routeType {
        case "channel", "dm":
            routeKind = routeType
            routeChannelId = routeValue("channelId")
        case "thread":
            routeKind = "thread"
            routeParentChannelId = routeValue("parentChannelId")
            routeParentMessageId = routeValue("parentMessageId")
            routeChannelId = stringValue("conversationId") ?? stringValue("threadId") ?? stringValue("channelId")
            routeThreadId = routeChannelId
        case "task":
            if let parentChannelType = routeValue("parentChannelType"), ["channel", "dm"].contains(parentChannelType) {
                routeKind = parentChannelType
            }
            routeChannelId = routeValue("parentChannelId")
            routeTaskId = routeValue("taskId")
            routeTaskConversationChannelId = stringValue("conversationId") ?? stringValue("taskConversationChannelId")
            routeTaskMessageId = routeValue("messageId") ?? stringValue("taskMessageId")
        default:
            // `agent` (and any unknown type): no conversation open target on mobile yet; falls back to the
            // Activity target below.
            break
        }
        let serverId = stringValue("serverId") ?? routeValue("serverId")
        let legacyKind = stringValue("kind").flatMap { supportedKinds.contains($0) ? $0 : nil }
        guard
            let serverId,
            let channelId = stringValue("channelId") ?? routeChannelId,
            let messageId = routeValue("messageId")
                ?? stringValue("messageId")
                ?? (routeType == "task" ? stringValue("taskMessageId") : nil),
            let kind = legacyKind ?? routeKind,
            supportedKinds.contains(kind)
        else {
            guard let serverId else { return nil }
            var payload = [
                "slockNotificationServerId": serverId,
                "slockNotificationTarget": activityTarget,
            ]
            // Dedupe identity only (see `dedupeKey`): distinct reminders / notices of one server stay distinct.
            if let id = stringValue("id") { payload["slockNotificationId"] = id }
            if let groupKey = stringValue("groupKey") { payload["slockNotificationGroupKey"] = groupKey }
            if let raftCategory { payload["slockNotificationRaftCategory"] = raftCategory }
            if let targetShellId { payload["slockShellInstanceId"] = targetShellId }
            return payload
        }
        let threadId = stringValue("threadId") ?? routeThreadId ?? channelId
        var payload = [
            "slockNotificationServerId": serverId,
            "slockNotificationThreadId": threadId,
            "slockNotificationChannelId": channelId,
            "slockNotificationMessageId": messageId,
            "slockNotificationKind": kind,
        ]
        if let parentChannelId = stringValue("parentChannelId") ?? routeParentChannelId {
            payload["slockNotificationParentChannelId"] = parentChannelId
        }
        if let parentMessageId = stringValue("parentMessageId") ?? routeParentMessageId {
            payload["slockNotificationParentMessageId"] = parentMessageId
        }
        // Task v2 task-reply push (slock #11445): top-level custom keys next to `channelId`; shared
        // `parseRaftTaskConversationPushTarget` decides the route. A `task` route supplies them too.
        if let taskConversationChannelId = routeTaskConversationChannelId ?? stringValue("taskConversationChannelId") {
            payload["slockNotificationTaskConversationChannelId"] = taskConversationChannelId
            if let taskId = stringValue("taskId") ?? routeTaskId {
                payload["slockNotificationTaskId"] = taskId
            }
            if let taskMessageId = routeTaskMessageId ?? stringValue("taskMessageId") {
                payload["slockNotificationTaskMessageId"] = taskMessageId
            }
        }
        if let raftCategory {
            payload["slockNotificationRaftCategory"] = raftCategory
        }
        let category =
            RaftIosNotificationRetraction.string(categoryIdentifier)
                ?? RaftIosNotificationRetraction.string((userInfo["aps"] as? [AnyHashable: Any])?["category"])
        if let category {
            payload["slockNotificationCategory"] = category
        }
        // task #483: explicit shell target wins; a `slockShellInstanceId` key
        // already present in userInfo also carries through so a future
        // server-authored payload targets a shell without a scene.
        if let targetShellId {
            payload["slockShellInstanceId"] = targetShellId
        }
        return payload
    }

    /// Pending-open dedupe key. A conversation open: server | thread | message. An open without a message
    /// (Activity target): also the notification `id` / `groupKey`, so distinct notices do not collapse.
    static func dedupeKey(_ payload: [String: String]) -> String {
        var parts = [
            payload["slockNotificationServerId"] ?? "",
            payload["slockNotificationThreadId"] ?? "",
            payload["slockNotificationMessageId"] ?? "",
        ]
        if payload["slockNotificationMessageId"] == nil {
            parts += [
                payload["slockNotificationTarget"] ?? "",
                payload["slockNotificationAppId"] ?? "",
                payload["slockNotificationId"] ?? "",
                payload["slockNotificationGroupKey"] ?? "",
            ]
        }
        return parts.joined(separator: "|")
    }

    /// `#proj-mobile:#437`: in-memory landing target identity extracted from an APNs tap payload so
    /// deferred `mobile.push.opened` settles when the destination conversation/Activity first loads.
    struct LandingTarget: Equatable {
        let conversationId: String?
        let channelId: String?
        let threadId: String?
        let parentMessageId: String?
        let taskConversationChannelId: String?
        let isActivityTarget: Bool
    }

    static func landingTarget(
        userInfo: [AnyHashable: Any],
        categoryIdentifier: String? = nil
    ) -> LandingTarget {
        let payload = sanitizedPayload(userInfo: userInfo, categoryIdentifier: categoryIdentifier)
        let conversationId = RaftIosNotificationRetraction.string(userInfo["conversationId"])
        let channelId = payload?["slockNotificationChannelId"] ?? RaftIosNotificationRetraction.string(userInfo["channelId"])
        let threadId = payload?["slockNotificationThreadId"] ?? RaftIosNotificationRetraction.string(userInfo["threadId"])
        let parentMessageId = payload?["slockNotificationParentMessageId"] ?? RaftIosNotificationRetraction.string(userInfo["parentMessageId"])
        let taskConversationChannelId =
            payload?["slockNotificationTaskConversationChannelId"]
                ?? RaftIosNotificationRetraction.string(userInfo["taskConversationChannelId"])
        let isActivityTarget = payload?["slockNotificationTarget"] == activityTarget
        return LandingTarget(
            conversationId: conversationId,
            channelId: channelId,
            threadId: threadId,
            parentMessageId: parentMessageId,
            taskConversationChannelId: taskConversationChannelId,
            isActivityTarget: isActivityTarget
        )
    }

    /// Normalized parameters passed to Kotlin `raftSystemNotificationTargetsVisibleConversation`.
    /// Pure: no UIKit / shared dependency so unit tests verify every APNs payload shape directly.
    struct VisibleConversationQuery: Equatable {
        let serverId: String?
        let kind: String?
        let channelId: String?
        let threadId: String?
        let parentChannelId: String?
        let parentMessageId: String?
        let messageId: String?
        let category: String?
    }

    /// Extracts visible-conversation matching fields from an APNs `userInfo` payload.
    /// Task conversation pushes place the parent channel in legacy `channelId`/`kind` and the task
    /// conversation in `taskConversationChannelId` (or `conversationId` under `route.type == "task"`),
    /// so task pushes are resolved against the task conversation itself rather than its parent channel.
    static func visibleConversationQuery(userInfo: [AnyHashable: Any]) -> VisibleConversationQuery {
        func stringValue(_ key: String) -> String? {
            RaftIosNotificationRetraction.string(userInfo[key])
        }
        let route = userInfo["route"] as? [AnyHashable: Any]
        func routeValue(_ key: String) -> String? {
            RaftIosNotificationRetraction.string(route?[key])
        }
        let routeType = routeValue("type")?.lowercased()
        let serverId = stringValue("serverId") ?? routeValue("serverId")
        let category =
            stringValue("raftCategory")
                ?? stringValue("category")
                ?? RaftIosNotificationRetraction.string((userInfo["aps"] as? [AnyHashable: Any])?["category"])

        let taskConversationChannelId =
            stringValue("taskConversationChannelId")
                ?? (routeType == "task" ? stringValue("conversationId") : nil)
        if let taskConversationChannelId {
            let taskMessageId =
                stringValue("taskMessageId")
                    ?? routeValue("messageId")
                    ?? stringValue("messageId")
                    ?? stringValue("id")
            return VisibleConversationQuery(
                serverId: serverId,
                kind: "task",
                channelId: taskConversationChannelId,
                threadId: nil,
                parentChannelId: nil,
                parentMessageId: nil,
                messageId: taskMessageId,
                category: category
            )
        }

        let isThreadRoute = routeType == "thread"
        let kind: String? =
            stringValue("kind")
                ?? (isThreadRoute ? "thread" : nil)
                ?? ((routeType == "channel" || routeType == "dm") ? routeType : nil)
        let threadId =
            stringValue("threadId")
                ?? (isThreadRoute ? (stringValue("conversationId") ?? stringValue("channelId")) : nil)
        let channelId =
            stringValue("channelId")
                ?? (isThreadRoute ? threadId : nil)
                ?? routeValue("channelId")
                ?? stringValue("conversationId")
        let parentChannelId = stringValue("parentChannelId") ?? routeValue("parentChannelId")
        let parentMessageId = stringValue("parentMessageId") ?? routeValue("parentMessageId")
        let messageId = routeValue("messageId") ?? stringValue("messageId")
        return VisibleConversationQuery(
            serverId: serverId,
            kind: kind,
            channelId: channelId,
            threadId: threadId,
            parentChannelId: parentChannelId,
            parentMessageId: parentMessageId,
            messageId: messageId,
            category: category
        )
    }
}

/// Pure presentation-option policy for `UNUserNotificationCenterDelegate.userNotificationCenter(_:willPresent:)`.
///
/// Never includes `.badge` while the app is actively in the foreground or when the notification is
/// suppressed (retracted or targeting the conversation already on screen): Kotlin's `bridge.appBadge`
/// owns the foreground icon badge, so stale APNs `aps.badge` values must not overwrite SpringBoard.
enum RaftIosForegroundAlertPresentation {
    static let messageLessCategories: Set<String> = ["reminder", "system_notice", "test"]

    struct Decision: Equatable {
        let options: UNNotificationPresentationOptions
        let suppressReason: String?
        let diagnosticMessage: String

        var appliesAlertBadge: Bool {
            options.contains(.badge)
        }
    }

    static func decide(
        isCoveredByWatermark: Bool,
        targetsVisibleConversation: Bool,
        isForegroundActive: Bool,
        raftCategory: String?
    ) -> Decision {
        if isCoveredByWatermark {
            return Decision(
                options: [],
                suppressReason: "retracted",
                diagnosticMessage: "system_notification_suppressed reason=retracted"
            )
        }
        if targetsVisibleConversation {
            return Decision(
                options: [],
                suppressReason: "visible_conversation",
                diagnosticMessage: "system_notification_suppressed reason=visible_conversation"
            )
        }
        let normalizedCategory = RaftIosNotificationRetraction.string(raftCategory)?.lowercased() ?? ""
        let messageLess = messageLessCategories.contains(normalizedCategory)
        if isForegroundActive && !messageLess {
            // Review S7: in the foreground only the shared in-app banner shows (it gets the same
            // notification over the socket); the system copy goes to Notification Center silently
            // without applying APNs `aps.badge` over the live foreground app badge.
            return Decision(
                options: [.list],
                suppressReason: "foreground_suppressed",
                diagnosticMessage: "system_notification_will_present mode=list_only reason=foreground"
            )
        }
        if isForegroundActive {
            // Message-less alerts (`reminder`, `system_notice`, `test`) keep their system banner
            // and sound in the foreground, but omit `.badge` while `.active` so stale APNs
            // `aps.badge` cannot overwrite the foreground app's authoritative badge.
            return Decision(
                options: [.banner, .list, .sound],
                suppressReason: nil,
                diagnosticMessage: "system_notification_will_present mode=foreground_messageless"
            )
        }
        return Decision(
            options: [.banner, .list, .sound, .badge],
            suppressReason: nil,
            diagnosticMessage: "system_notification_will_present"
        )
    }
}

/// Tracks the latest authoritative Kotlin `bridge.appBadge` count for the current foreground session
/// so transient `.inactive` -> `.active` transitions (Notification Center pull-down, Control Center,
/// system sheets) immediately repair badge drift without re-applying a stale pre-background count
/// across a background -> foreground return.
struct RaftIosForegroundBadgeReconciler: Equatable {
    private(set) var authoritativeForegroundBadge: Int?

    init(authoritativeForegroundBadge: Int? = nil) {
        self.authoritativeForegroundBadge = authoritativeForegroundBadge
    }

    mutating func recordAppBadge(_ count: Int, isBackground: Bool) {
        guard !isBackground else { return }
        authoritativeForegroundBadge = max(0, count)
    }

    mutating func didEnterBackground() {
        authoritativeForegroundBadge = nil
    }

    mutating func didSignOut() {
        authoritativeForegroundBadge = nil
    }

    /// Returns the badge count to re-apply on `didBecomeActive`, or `nil` when either no
    /// authoritative badge has been written in the current foreground session or SpringBoard
    /// already matches it.
    func badgeToRestoreOnDidBecomeActive(currentIconBadge: Int) -> Int? {
        guard let authoritative = authoritativeForegroundBadge else { return nil }
        return max(0, currentIconBadge) == authoritative ? nil : authoritative
    }
}

/// Client -> server `presence:activity` (contract §5): `active: true` while the app is in the foreground
/// (on connect and every [heartbeatInterval] seconds), `active: false` when it goes to the background.
enum RaftIosPresenceActivity {
    static let eventName = "presence:activity"
    static let heartbeatInterval: TimeInterval = 60

    static func payload(active: Bool) -> [String: Any] {
        active
            ? ["active": true, "idleSeconds": 0]
            : ["active": false, "idleSeconds": NSNull()]
    }
}
