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

/// Pure layout, badge, hit-target, and menu-section helpers shared by `ContentView.swift` and
/// `iosAppTests`.
enum RaftNativeNavBarLayout {
    struct TrailingButtonMetric {
        let hasCount: Bool
        let textWidth: CGFloat?

        init(hasCount: Bool = false, textWidth: CGFloat? = nil) {
            self.hasCount = hasCount
            self.textWidth = textWidth
        }
    }

    /// Computes the maximum width available to `RaftNativeNavTitleView` without colliding with
    /// Back, extra leading items, trailing buttons, overflow `⋯`, or landscape side safe areas.
    static func titleMaxWidth(
        barWidth: CGFloat,
        sideInsets: CGFloat,
        isLiquidGlassBar: Bool,
        hasSystemBack: Bool,
        hasOwnBack: Bool,
        extraLeadingCount: Int,
        trailingButtons: [TrailingButtonMetric],
        hasOverflow: Bool,
        hasLargeTitleSpinner: Bool = false
    ) -> CGFloat {
        let horizontalMargins: CGFloat = isLiquidGlassBar ? 36 : 32
        let baseButtonWidth: CGFloat = isLiquidGlassBar ? 48 : 40
        let countExtraWidth: CGFloat = 22
        var room = barWidth - horizontalMargins - sideInsets
        if hasSystemBack {
            room -= isLiquidGlassBar ? 56 : 60
        }
        if hasOwnBack {
            room -= isLiquidGlassBar ? 54 : 48
        }
        if extraLeadingCount > 0 {
            room -= CGFloat(extraLeadingCount) * baseButtonWidth
        }
        var trailingWidth: CGFloat = 0
        var trailingSlotCount = 0
        for button in trailingButtons {
            trailingSlotCount += 1
            if let textWidth = button.textWidth {
                trailingWidth += max(baseButtonWidth, min(116, ceil(textWidth) + 16))
            } else if button.hasCount {
                trailingWidth += baseButtonWidth + countExtraWidth
            } else {
                trailingWidth += baseButtonWidth
            }
        }
        if hasOverflow {
            trailingSlotCount += 1
            trailingWidth += baseButtonWidth
        }
        if hasLargeTitleSpinner {
            trailingSlotCount += 1
            trailingWidth += 36
        }
        if trailingSlotCount > 0 {
            let groupPadding: CGFloat = isLiquidGlassBar ? 16 : 8
            room -= trailingWidth + groupPadding
        }
        return max(80, floor(room))
    }

    /// Expands a control's bounds to at least `minimumDimension` x `minimumDimension` (44pt HIG target).
    static func expandedHitBounds(_ bounds: CGRect, minimumDimension: CGFloat = 44) -> CGRect {
        let dx = min(0, (bounds.width - minimumDimension) / 2)
        let dy = min(0, (bounds.height - minimumDimension) / 2)
        return bounds.insetBy(dx: dx, dy: dy)
    }

    /// Formats a numeric unread count badge (`"1"`..`"99+"`), or `nil` when `<= 0`.
    static func badgeText(for count: Int?) -> String? {
        guard let count, count > 0 else { return nil }
        return count > 99 ? "99+" : "\(count)"
    }
}

enum RaftNativeNavBarMenuSections {
    /// Splits menu items into `.displayInline` `UIMenu` groups wherever `dividerBefore` is true,
    /// matching UIKit's native menu separators with no leading or empty sections.
    static func build<T>(
        _ items: [T],
        dividerBefore: (T) -> Bool,
        element: (T) -> UIMenuElement
    ) -> [UIMenuElement] {
        guard items.contains(where: dividerBefore) else {
            return items.map(element)
        }
        var sections: [[T]] = []
        var current: [T] = []
        for item in items {
            if dividerBefore(item) && !current.isEmpty {
                sections.append(current)
                current = []
            }
            current.append(item)
        }
        if !current.isEmpty { sections.append(current) }
        return sections.map { group in
            UIMenu(title: "", options: .displayInline, children: group.map(element))
        }
    }
}

/// Custom bar button supporting >=44pt expanded hit targets, checked/selected toggle styling, and
/// crisp unread badge pills / attention dots on iOS < 26 (where `UIBarButtonItem.badge` is absent).
final class RaftNativeNavBarButton: UIButton {
    private(set) var badgePillLabel: UILabel?
    private(set) var attentionDotView: UIView?
    private var checkedAppearance = false

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        RaftNativeNavBarLayout.expandedHitBounds(bounds, minimumDimension: 44).contains(point)
    }

    func applyCheckedAppearance(_ checked: Bool) {
        checkedAppearance = checked
        isSelected = checked
        if checked {
            accessibilityTraits.insert(.selected)
        } else {
            accessibilityTraits.remove(.selected)
        }
        if var config = configuration {
            config.baseForegroundColor = checked ? .tintColor : .label
            config.background.backgroundColor = checked ? UIColor.tintColor.withAlphaComponent(0.16) : .clear
            config.background.cornerRadius = 8
            configuration = config
        }
    }

    func applyBadge(count: Int?, attention: Bool) {
        badgePillLabel?.removeFromSuperview()
        badgePillLabel = nil
        attentionDotView?.removeFromSuperview()
        attentionDotView = nil

        if let text = RaftNativeNavBarLayout.badgeText(for: count) {
            let pill = UILabel()
            let pillFont = UIFont.monospacedDigitSystemFont(ofSize: 11, weight: .bold)
            pill.text = text
            pill.font = pillFont
            pill.textColor = .white
            pill.textAlignment = .center
            pill.backgroundColor = .systemRed
            pill.layer.cornerRadius = 8
            pill.layer.masksToBounds = true
            pill.layer.borderWidth = 1
            pill.layer.borderColor = UIColor.systemBackground.cgColor
            pill.isUserInteractionEnabled = false
            pill.isAccessibilityElement = false
            pill.translatesAutoresizingMaskIntoConstraints = false
            addSubview(pill)
            let horizontalInset: CGFloat = text.count > 1 ? 8 : 0
            let measuredWidth = ceil((text as NSString).size(withAttributes: [.font: pillFont]).width) + horizontalInset
            NSLayoutConstraint.activate([
                pill.heightAnchor.constraint(equalToConstant: 16),
                pill.widthAnchor.constraint(greaterThanOrEqualToConstant: max(16, measuredWidth)),
                pill.topAnchor.constraint(equalTo: topAnchor, constant: 1),
                pill.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -1),
            ])
            badgePillLabel = pill
        } else if attention {
            let dot = UIView()
            dot.backgroundColor = .systemRed
            dot.layer.cornerRadius = 4.5
            dot.layer.borderWidth = 1
            dot.layer.borderColor = UIColor.systemBackground.cgColor
            dot.isUserInteractionEnabled = false
            dot.isAccessibilityElement = false
            dot.translatesAutoresizingMaskIntoConstraints = false
            addSubview(dot)
            NSLayoutConstraint.activate([
                dot.widthAnchor.constraint(equalToConstant: 9),
                dot.heightAnchor.constraint(equalToConstant: 9),
                dot.topAnchor.constraint(equalTo: topAnchor, constant: 4),
                dot.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            ])
            attentionDotView = dot
        }
    }

    override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        guard traitCollection.hasDifferentColorAppearance(comparedTo: previousTraitCollection) else { return }
        badgePillLabel?.layer.borderColor = UIColor.systemBackground.cgColor
        attentionDotView?.layer.borderColor = UIColor.systemBackground.cgColor
        if checkedAppearance, var config = configuration {
            config.background.backgroundColor = UIColor.tintColor.withAlphaComponent(0.16)
            configuration = config
        }
    }
}

/// Subtitle label whose hit area expands modestly when interactive so tapping the subtitle line is
/// reliable without overlapping the title line above it.
final class RaftNativeNavHitTargetLabel: UILabel {
    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        guard isUserInteractionEnabled else { return super.point(inside: point, with: event) }
        return bounds.insetBy(dx: -6, dy: -8).contains(point)
    }
}
