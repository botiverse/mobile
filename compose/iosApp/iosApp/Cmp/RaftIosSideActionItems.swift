import UIKit
import shared

/// A page's iPhone Duo side column, as `RaftSideActionHostBridge` publishes it (wire version 1), made
/// into navigation bar items for the system's vertical bar (RaftIosSideActionHost), each wearing the
/// design-system (Lucide) glyph the Compose column draws: Back's group (`primary`), then the
/// visible actions and the ⋯ (`ellipsis`, a `UIMenu` of the overflowed ones), in listed order; each action's `UIAction` carries its id as identifier and reports it to `onTap`.
/// The host puts them in the vertical bar (`RaftIosMakeBarButtonItemsVerticalPreferred`: the
/// 27.1-only `axisBehavior`, behind an SDK guard in RaftIosDuoRuntime.m).
///
/// Attention: a button wears the indicator and VoiceOver reads its `attentionDescription` as the
/// value; a ⋯ row shows the description as its subtitle (a menu row has no badge), and the ⋯ wears
/// the indicator. Delete (`trash`) is a destructive action.
@available(iOS 27.1, *)
enum RaftIosSideActionItems {
    /// Maximum combined slots (navigation buttons + vertical tab bar items) in iPhone Duo's
    /// vertical bar before buttons collide with tabs (#4581 pt5 / dm:@artin:#127).
    static let verticalBarSlotBudget = 8

    /// Nil when [json] is not a column, or one of the buttons or rows it shows has neither a glyph
    /// the app ships nor a symbol this system has: the host then hands the column back to the page
    /// rather than show an empty or partial one.
    ///
    /// When [tabCount] > 0 (a visible system tab bar shares the same vertical strip), buttons plus
    /// tabs are capped at [maxTotalSlots] (8 by default): primary items (Back) always stay visible,
    /// and excess trailing actions move into the ⋯ overflow menu in listed order (preserving
    /// attention indicators and VoiceOver values).
    static func make(
        json: String,
        tabCount: Int = 0,
        maxTotalSlots: Int = verticalBarSlotBudget,
        onTap: @escaping (String) -> Void
    ) -> (leading: [UIBarButtonItem], trailing: [UIBarButtonItem])? {
        guard let column = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] else { return nil }
        let actions = column["actions"] as? [[String: Any]] ?? []
        let byId = Dictionary(actions.map { ($0["id"] as? String ?? "", $0) }, uniquingKeysWith: { first, _ in first })
        let listed = { (key: String) in (column[key] as? [String] ?? []).compactMap { byId[$0] } }
        let primary = column["primary"] as? [[String: Any]] ?? []
        let visible = listed("visibleActionIds")
        let overflow = listed("overflowActionIds")

        func symbol(_ item: [String: Any]) -> String { item["systemSymbol"] as? String ?? "" }
        // The design-system (Lucide) glyph the Compose column draws (`iconName`, template asset
        // `lucide-<name>`, tinted by the glass like a symbol), at the bar's / menu's icon size;
        // the SF Symbol only when the app does not ship that glyph (artin, dm #128).
        func image(_ item: [String: Any], pointSize: CGFloat = RaftNativeNavIcon.barPointSize) -> UIImage? {
            let asset = (item["iconName"] as? String).flatMap { $0.isEmpty ? nil : "lucide-\($0)" }
            return RaftNativeNavIcon.image(asset: asset, symbol: symbol(item), pointSize: pointSize)
        }
        guard (primary + visible + overflow).allSatisfy({ image($0) != nil }) else { return nil }
        func wantsAttention(_ item: [String: Any]) -> Bool { item["attention"] as? Bool == true }
        func attentionDescription(_ item: [String: Any]) -> String? {
            wantsAttention(item) ? item["attentionDescription"] as? String : nil
        }

        // Enforce the vertical-bar slot cap when tabs share the strip (or total buttons exceed the
        // budget): primary items stay, excess visible actions prepend into the ⋯ overflow menu.
        let effectiveTabs = max(0, tabCount)
        let buttonBudget = max(0, maxTotalSlots - effectiveTabs)
        let actionSlots = max(0, buttonBudget - primary.count)
        let finalVisible: [[String: Any]]
        let finalOverflow: [[String: Any]]
        if overflow.isEmpty && visible.count <= actionSlots {
            finalVisible = visible
            finalOverflow = []
        } else if actionSlots == 0 {
            // Never drop page actions silently: keep ⋯ with every action even when tabs + primary
            // alone already filled maxTotalSlots.
            finalVisible = []
            finalOverflow = visible + overflow
        } else {
            let keepVisible = min(visible.count, max(0, actionSlots - 1))
            finalVisible = Array(visible.prefix(keepVisible))
            finalOverflow = Array(visible.dropFirst(keepVisible)) + overflow
        }

        // A button shows its symbol only (its label is for VoiceOver); a ⋯ row — and a bar button's
        // menuRepresentation when UIKit overflows it into its system … menu — shows both.
        func action(_ item: [String: Any], titled: Bool) -> UIAction {
            let id = item["id"] as? String ?? ""
            var attributes: UIMenuElement.Attributes = []
            if item["enabled"] as? Bool == false { attributes.insert(.disabled) }
            if symbol(item).hasPrefix("trash") { attributes.insert(.destructive) }
            let action = UIAction(
                title: titled ? item["label"] as? String ?? "" : "",
                image: image(item, pointSize: titled ? RaftNativeNavIcon.menuPointSize : RaftNativeNavIcon.barPointSize),
                identifier: UIAction.Identifier(id),
                attributes: attributes
            ) { _ in onTap(id) }
            if titled { action.subtitle = attentionDescription(item) }
            return action
        }
        func button(_ item: [String: Any]) -> UIBarButtonItem {
            let button = UIBarButtonItem(primaryAction: action(item, titled: false))
            // Keep the bar button icon-only, while giving UIKit's system "…" overflow menu
            // (e.g. when the keyboard shrinks iPhone Duo's outer-screen vertical bar) a titled row
            // with menu-sized glyph, attributes, and attention subtitle.
            button.menuRepresentation = action(item, titled: true)
            button.accessibilityLabel = item["label"] as? String
            button.accessibilityValue = attentionDescription(item)
            button.isEnabled = item["enabled"] as? Bool ?? true
            if wantsAttention(item) { button.badge = MainActor.assumeIsolated { .indicator() } }
            return button
        }

        let leading = primary.map(button)
        var trailing = finalVisible.map(button)
        if !finalOverflow.isEmpty {
            let overflowLabel = (column["overflowLabel"] as? String)?.nilIfEmpty
            let overflowAttention = (column["overflowAttention"] as? Bool == true) || finalOverflow.contains(where: wantsAttention)
            let overflowAttentionValue = overflowAttention
                ? finalOverflow.compactMap(attentionDescription).joined(separator: ", ").nilIfEmpty
                : nil
            let more = UIBarButtonItem(
                title: nil,
                image: RaftNativeNavIcon.image(asset: "lucide-ellipsis", symbol: "ellipsis"),
                primaryAction: nil,
                menu: UIMenu(children: finalOverflow.map { action($0, titled: true) })
            )
            let moreMenuRepresentation = UIMenu(
                title: overflowLabel ?? "More",
                image: RaftNativeNavIcon.image(asset: "lucide-ellipsis", symbol: "ellipsis", pointSize: RaftNativeNavIcon.menuPointSize),
                children: finalOverflow.map { action($0, titled: true) }
            )
            moreMenuRepresentation.subtitle = overflowAttentionValue
            more.menuRepresentation = moreMenuRepresentation
            more.accessibilityLabel = overflowLabel
            if overflowAttention {
                more.badge = MainActor.assumeIsolated { .indicator() }
                more.accessibilityValue = overflowAttentionValue
            }
            trailing.append(more)
        }
        return (leading, trailing)
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}

/// The bridge's listener for one RaftIosSideActionHost, holding the host weakly. The bridge stays
/// in the global RaftSideActionHostRegistry until the host's deinit unregisters it; were the bridge
/// to hold the host itself, that deinit would never run and every page would leak its host.
final class RaftIosWeakSideActionListener: NSObject, RaftSideActionHostListener {
    private weak var target: RaftSideActionHostListener?

    init(_ target: RaftSideActionHostListener) {
        self.target = target
    }

    func onSideActionColumnChanged(json: String) {
        target?.onSideActionColumnChanged(json: json)
    }

    func onSideActionColumnCleared() {
        target?.onSideActionColumnCleared()
    }
}

// Lives here, not in ContentView.swift: this file is also compiled into iosAppTests, which does
// not build ContentView.swift (release/1.25.0 full CI, iOS compile: RaftNativeNavIcon not in scope).
/// The design-system (Lucide) glyphs of the bar, from the asset catalog (`lucide-<name>`, template
/// SVGs generated with the Compose catalog), drawn at the Compose head's icon size; SF Symbols only
/// when a glyph has no asset (artin, task #98: the bar's SF Symbols were not our icons).
enum RaftNativeNavIcon {
    /// The Compose head's / side column's icon size (RaftSideActionColumnDefaults.IconSize).
    static let barPointSize: CGFloat = 22
    static let menuPointSize: CGFloat = 20
    private static var cache: [String: UIImage] = [:]

    /// [asset] (template, tinted by the bar) at [pointSize], else the SF Symbol [symbol], else nil.
    static func image(asset: String?, symbol: String?, pointSize: CGFloat = barPointSize) -> UIImage? {
        if let asset, let image = lucide(asset, pointSize: pointSize) {
            return image
        }
        return symbol.flatMap { UIImage(systemName: $0) }
    }

    static func lucide(_ name: String, pointSize: CGFloat) -> UIImage? {
        let key = "\(name)@\(pointSize)"
        if let cached = cache[key] { return cached }
        guard let source = UIImage(named: name) else { return nil }
        let size = CGSize(width: pointSize, height: pointSize)
        // The SVG keeps its vector data, so it re-renders sharp at this size.
        let image = UIGraphicsImageRenderer(size: size).image { _ in
            source.draw(in: CGRect(origin: .zero, size: size))
        }.withRenderingMode(.alwaysTemplate)
        cache[key] = image
        return image
    }
}
