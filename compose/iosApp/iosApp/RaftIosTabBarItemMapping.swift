import CoreGraphics
import Foundation
import UIKit

/// One tab as `RaftIosTabBarController` puts it on a `UITabBarItem`. Built from the shared
/// `RaftNativeTabBarItem`; kept free of the `shared` framework so iosAppTests can exercise the
/// mapping directly.
struct RaftIosTabBarItemSpec: Equatable {
    let key: String
    let title: String
    let systemImageName: String
    let selectedSystemImageName: String
    /// `UITabBarItem.badgeValue`: a count ("3", "99+"), or nil for no badge. Never "": UIKit
    /// has no small-dot badge and draws an empty value as a full-size empty badge. Shared turns
    /// a tab's attention dot into its count for this bar (`nativeBadgeCount`).
    let badgeValue: String?
    let enabled: Bool
    /// The Search action (never the selected item; a tap opens search over the current tab).
    let searchAction: Bool
    /// Asset-catalog name of the tab's Lucide icon (the web's glyph); nil uses the SF Symbols.
    let imageAssetName: String?
    /// Opens a panel, never selected (the current-server tab): the iOS 26 server button.
    let opensPanel: Bool
    /// Screen-reader label; nil = [title].
    let accessibilityLabel: String?
    /// The server's initial for the ink tile when there is no avatar image.
    let avatarFallbackLabel: String?
    /// True when this tab is a third-party installed Raft App (`app:<clientId>`).
    let isAppPlace: Bool
    /// The App's image is its monochrome icon: drawn as a template glyph tinted by the bar.
    let appImageIsGlyph: Bool

    init(
        key: String,
        title: String,
        systemImageName: String,
        selectedSystemImageName: String,
        badgeValue: String?,
        enabled: Bool,
        searchAction: Bool = false,
        imageAssetName: String? = nil,
        opensPanel: Bool = false,
        accessibilityLabel: String? = nil,
        avatarFallbackLabel: String? = nil,
        isAppPlace: Bool = false,
        appImageIsGlyph: Bool = false
    ) {
        self.key = key
        self.title = title
        self.systemImageName = systemImageName
        self.selectedSystemImageName = selectedSystemImageName
        self.badgeValue = isAppPlace ? nil : RaftIosTabBarItemMapping.badgeValue(fromShared: badgeValue)
        self.enabled = enabled
        self.searchAction = searchAction
        self.imageAssetName = imageAssetName
        self.opensPanel = opensPanel
        self.accessibilityLabel = accessibilityLabel
        self.avatarFallbackLabel = avatarFallbackLabel
        self.isAppPlace = isAppPlace
        self.appImageIsGlyph = isAppPlace && appImageIsGlyph
    }
}

/// Pure UIKit-independent rules of the native tab bar host. Shared owns the tab list, order,
/// labels, badge counts and their "99+" formatting; this only adapts them to UITabBar.
enum RaftIosTabBarItemMapping {
    /// Above this count a compact `UITabBarController` inserts its own "More" tab, which cannot
    /// host the shared shell. Extra tabs are dropped (and logged) instead.
    static let maximumTabCount = 5

    /// SF Symbol used when a mapped symbol does not exist on the running iOS version.
    static let fallbackSystemImageName = "circle"

    /// Shared already formats the badge (nil at 0, "99+" cap); blank or "0" still hides it.
    /// Never "": UIKit draws an empty `badgeValue` as a full-size red badge (iOS 15 to 26), not
    /// a small dot, which is how the attention dot used to look too big.
    static func badgeValue(fromShared value: String?) -> String? {
        guard let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty,
              trimmed != "0" else {
            return nil
        }
        return trimmed
    }

    /// Tabs in shared order, first occurrence of a key wins, capped at `maximumTabCount`.
    static func displayItems(_ items: [RaftIosTabBarItemSpec]) -> [RaftIosTabBarItemSpec] {
        var seen = Set<String>()
        let unique = items.filter { !$0.key.isEmpty && seen.insert($0.key).inserted }
        return Array(unique.prefix(maximumTabCount))
    }

    /// Index of the shared selection in the displayed keys; nil keeps the current selection
    /// (shared selected a destination that is not a bottom tab, e.g. rail Search).
    static func selectedIndex(of selectedKey: String?, in keys: [String]) -> Int? {
        guard let selectedKey = selectedKey else { return nil }
        return keys.firstIndex(of: selectedKey)
    }

    /// The tab child controllers are rebuilt only when the key list (set or order) changes;
    /// label, icon, badge and enabled updates are applied to the existing items in place.
    static func needsRebuild(currentKeys: [String], nextKeys: [String]) -> Bool {
        currentKeys != nextKeys
    }

    /// SF Symbol names to try in order for an item image.
    static func imageNameCandidates(preferred: String, fallback: String? = nil) -> [String] {
        var seen = Set<String>()
        return [preferred, fallback, fallbackSystemImageName]
            .compactMap { $0 }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    /// The edge the bar is laid out on and the band it covers from that edge of [container] to
    /// the bar's inner edge (points), from the bar's actual [tabBar] frame (in the container's
    /// coordinates). A bar wider than tall is a top or bottom bar, by which half its centre is
    /// in; a bar taller than wide is a left or right bar. Nil for an empty or non-finite frame.
    /// Never assumes a bottom bar: under newer SDKs the bar can sit below a side status bar.
    /// A bottom bar need not touch the container's bottom edge (the iOS 26 floating bar sits above
    /// the home indicator), so the edge is chosen by the bar's centre, not by `maxY ==
    /// container.maxY`; its band still runs to that edge and includes the home-indicator area.
    /// A side bar's frame can be wider than the strip it is drawn in (132 pt in a Split View half
    /// whose strip is 84 pt), so its band stops at the strip: the bar's own [safeArea] on that edge,
    /// which runs from the bar's edge, measured from the container's edge.
    static func band(container: CGRect, tabBar: CGRect, safeArea: UIEdgeInsets = .zero) -> RaftIosTabBarBand? {
        let values = [
            container.minX, container.minY, container.width, container.height,
            tabBar.minX, tabBar.minY, tabBar.width, tabBar.height,
        ]
        guard values.allSatisfy(\.isFinite),
              container.width > 0, container.height > 0,
              tabBar.width > 0, tabBar.height > 0 else { return nil }
        func clamp(_ value: CGFloat, _ limit: CGFloat) -> CGFloat { max(0, min(limit, value)) }
        if tabBar.width >= tabBar.height {
            if tabBar.midY >= container.midY {
                return RaftIosTabBarBand(edge: .bottom, points: clamp(container.maxY - tabBar.minY, container.height))
            }
            return RaftIosTabBarBand(edge: .top, points: clamp(tabBar.maxY - container.minY, container.height))
        }
        func strip(_ points: CGFloat, _ inset: CGFloat, _ gap: CGFloat) -> CGFloat {
            inset > 0 ? min(points, gap + inset) : points
        }
        if tabBar.midX >= container.midX {
            let points = clamp(container.maxX - tabBar.minX, container.width)
            return RaftIosTabBarBand(
                edge: .right, points: strip(points, safeArea.right, container.maxX - tabBar.maxX))
        }
        let points = clamp(tabBar.maxX - container.minX, container.width)
        return RaftIosTabBarBand(
            edge: .left, points: strip(points, safeArea.left, tabBar.minX - container.minX))
    }
}

/// Where the native bar sits and how much of the page it covers (shared `RaftNativeTabBarBand`).
struct RaftIosTabBarBand: Equatable {
    /// Physical edge; [rawValue] is the shared bridge's wire name.
    enum Edge: String {
        case bottom, top, left, right
    }

    let edge: Edge
    let points: CGFloat
}

/// What tapping a tab in the vertical bar should do when a page is pushed above the app shell.
enum RaftIosPushedTabTapAction: Equatable {
    /// Pop back to the shell root without re-triggering the selected tab's scroll-to-top handler.
    case popOnly
    /// Pop back to the shell root and run the shell's tab handler for the tapped key.
    case popAndSelect
}

/// Pure UIKit-independent rules for keeping the system tab bar visible across pushed pages while
/// iPhone Duo's vertical bar is active (#4581 pt2 / dm:@artin:#126 & #127).
enum RaftIosVerticalBarTabPolicy {
    /// Full-screen chrome-less routes that hide the vertical tab bar even on iPhone Duo.
    static let hiddenOnPushedPageNames: Set<String> = [
        "compose_login",
        "compose_auth_choose_server",
        "compose_auth_profile_setup",
        "compose_file_preview",
        "compose_in_app_browser",
        "compose_external_invite",
        "compose_server_join",
    ]

    /// Whether the shell's native tab bar should be visible for the current navigation stack state.
    static func shouldShowTabBar(
        sideColumnActive: Bool,
        hasTabs: Bool,
        topPageName: String?,
        isAtShellRoot: Bool,
        shellRequestsVisible: Bool
    ) -> Bool {
        guard hasTabs else { return false }
        if isAtShellRoot {
            return shellRequestsVisible
        }
        guard sideColumnActive else { return false }
        if let topPageName, hiddenOnPushedPageNames.contains(topPageName) {
            return false
        }
        return true
    }

    /// Action to take when a tab is tapped while a pushed page sits above the shell.
    static func pushedTabTapAction(
        tappedKey: String,
        selectedKey: String?,
        panelTabKey: String?
    ) -> RaftIosPushedTabTapAction {
        if tappedKey == panelTabKey {
            return .popAndSelect
        }
        return tappedKey == selectedKey ? .popOnly : .popAndSelect
    }
}

/// UIKit container hosting a root `UINavigationController` alongside stack-level overlay child
/// view controllers (such as `RaftIosTabBarController`'s `UITabBarController` when hoisted for
/// iPhone Duo's persistent vertical bar).
///
/// UIKit enforces that a child view controller's `parent` owns the ancestor view its view is
/// embedded in (`UIViewControllerHierarchyInconsistency`), while `UINavigationController` reserves
/// its child list for its navigation stack. Wrapping `UINavigationController` in this container
/// gives stack-level overlays a legal UIKit parent above the navigation stack without mutating the
/// navigation controller's children.
final class RaftIosNavigationHostViewController: UIViewController {
    @objc let hostedNavigationController: UINavigationController

    @objc(initWithRootViewController:)
    init(rootViewController: UIViewController) {
        self.hostedNavigationController = UINavigationController(rootViewController: rootViewController)
        super.init(nibName: nil, bundle: nil)
    }

    init(navigationController: UINavigationController) {
        self.hostedNavigationController = navigationController
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not supported")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
        addChild(hostedNavigationController)
        hostedNavigationController.view.frame = view.bounds
        hostedNavigationController.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(hostedNavigationController.view)
        hostedNavigationController.didMove(toParent: self)
    }

    override var childForStatusBarStyle: UIViewController? { hostedNavigationController }
    override var childForStatusBarHidden: UIViewController? { hostedNavigationController }
    override var childForHomeIndicatorAutoHidden: UIViewController? { hostedNavigationController }
    override var childForScreenEdgesDeferringSystemGestures: UIViewController? { hostedNavigationController }
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask {
        hostedNavigationController.supportedInterfaceOrientations
    }
    override var shouldAutorotate: Bool { hostedNavigationController.shouldAutorotate }

    /// Reparents [child] and its wrapper [overlayView] (which contains `child.view`) into
    /// [targetParent] using UIKit's full containment protocol (`willMove` / `removeFromParent` /
    /// `addChild` / `didMove`). Strictly idempotent when [child] is already a child of
    /// [targetParent] and [overlayView] is already a direct subview of `targetParent.view`, so
    /// calling it from layout passes never loops.
    static func hostOverlayChild(
        _ child: UIViewController,
        overlayView: UIView,
        in targetParent: UIViewController
    ) {
        guard targetParent.isViewLoaded else { return }
        if child.parent === targetParent && overlayView.superview === targetParent.view {
            return
        }
        let movingParent = child.parent !== targetParent
        if movingParent, child.parent != nil {
            child.willMove(toParent: nil)
        }
        if overlayView.superview != nil {
            overlayView.removeFromSuperview()
        }
        if movingParent, child.parent != nil {
            child.removeFromParent()
        }
        if movingParent {
            targetParent.addChild(child)
        }
        overlayView.frame = targetParent.view.bounds
        overlayView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        targetParent.view.addSubview(overlayView)
        if movingParent {
            child.didMove(toParent: targetParent)
        }
    }

    /// Cleanly detaches [child] and its wrapper [overlayView] from whichever parent currently owns
    /// [child], ensuring no overlay child is left stranded on a container after teardown.
    static func detachOverlayChild(_ child: UIViewController, overlayView: UIView) {
        if child.parent != nil {
            child.willMove(toParent: nil)
        }
        if overlayView.superview != nil {
            overlayView.removeFromSuperview()
        }
        if child.parent != nil {
            child.removeFromParent()
        }
    }
}

/// One action per tap on a tab bar item.
///
/// UIKit can ask the delegate `tabBarController(_:shouldSelect:)` more than once for a single tap
/// (the iOS 18+ tab bar, Liquid Glass on iOS 26). Every other tab's action is idempotent (select
/// X twice is X), but the last tab toggles the server panel, so a second call closed it in the
/// same tap: "the last tab cannot be tapped". The gate drops a repeat of the same key from the
/// same touch sequence; a new finger-down is always a new tap. Without touch information
/// (VoiceOver, keyboard) a repeat within `repeatWindow` is dropped.
struct RaftIosTabTapGate {
    /// Repeat window when the call carries no touch (or a different source than the last one).
    static let repeatWindow: TimeInterval = 0.5
    /// How long one touch sequence can keep asking (a slow press).
    static let sameTouchWindow: TimeInterval = 1.5

    private var lastKey: String?
    private var lastAt: TimeInterval = -.greatestFiniteMagnitude
    private var lastTouch: TimeInterval?

    /// [touchBeganAt]: timestamp of the touch-down that hit the bar (nil when unknown).
    mutating func admit(key: String, now: TimeInterval, touchBeganAt: TimeInterval?) -> Bool {
        if key == lastKey {
            let elapsed = now - lastAt
            if let touch = touchBeganAt, let last = lastTouch {
                if touch == last && elapsed < Self.sameTouchWindow { return false }
            } else if elapsed < Self.repeatWindow {
                return false
            }
        }
        lastKey = key
        lastAt = now
        lastTouch = touchBeganAt
        return true
    }
}

/// The server's avatar for the server tab: its image clipped to a circle, or the app's initial
/// tile (ink with the initial in brand yellow, as the panel and Android draw it).
enum RaftIosServerAvatarImage {
    /// The avatar image's size; the system centres it in its round glass button.
    static let diameter: CGFloat = 40

    /// raft-ui `sticker-ink` (#141111).
    static let ink = UIColor(red: 0x14 / 255.0, green: 0x11 / 255.0, blue: 0x11 / 255.0, alpha: 1)
    /// raft-ui palette yellow (#FFD441), the initial's colour.
    static let brandYellow = UIColor(red: 1.0, green: 0xD4 / 255.0, blue: 0x41 / 255.0, alpha: 1)

    /// A UIImage from non-premultiplied ARGB pixels (row by row), or nil when they do not fit.
    static func image(argb: [Int32], width: Int, height: Int) -> UIImage? {
        guard width > 0, height > 0, argb.count == width * height else { return nil }
        let data = argb.withUnsafeBufferPointer { Data(buffer: $0) }
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        let info = CGBitmapInfo(rawValue: CGImageAlphaInfo.first.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)
        guard let cgImage = CGImage(
            width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: info, provider: provider,
            decode: nil, shouldInterpolate: true, intent: .defaultIntent
        ) else { return nil }
        return UIImage(cgImage: cgImage)
    }

    /// [source] (aspect-filled) or, without it, the initial tile, clipped to a [diameter] circle.
    static func circle(_ source: UIImage?, fallbackLabel: String?, diameter: CGFloat) -> UIImage {
        let size = CGSize(width: diameter, height: diameter)
        let bounds = CGRect(origin: .zero, size: size)
        return UIGraphicsImageRenderer(size: size).image { _ in
            UIBezierPath(ovalIn: bounds).addClip()
            if let source = source, source.size.width > 0, source.size.height > 0 {
                let scale = max(diameter / source.size.width, diameter / source.size.height)
                let drawn = CGSize(width: source.size.width * scale, height: source.size.height * scale)
                source.draw(in: CGRect(
                    x: (diameter - drawn.width) / 2, y: (diameter - drawn.height) / 2,
                    width: drawn.width, height: drawn.height
                ))
                return
            }
            ink.setFill()
            UIRectFill(bounds)
            let label = (fallbackLabel?.isEmpty == false ? fallbackLabel! : "?") as NSString
            let font = UIFont.monospacedSystemFont(ofSize: (diameter * 0.45).rounded(), weight: .bold)
            let attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: brandYellow]
            let textSize = label.size(withAttributes: attributes)
            label.draw(
                at: CGPoint(x: (diameter - textSize.width) / 2, y: (diameter - textSize.height) / 2),
                withAttributes: attributes
            )
        }.withRenderingMode(.alwaysOriginal)
    }
}

/// A third-party App tab's icon: its registered logo clipped to a crisp 24pt rounded square
/// rendered in original color (`.alwaysOriginal`) so colored App logos stay colored on the
/// iOS tab bar (matching `RaftConnectedAppLogo` and Kirby v10 §5).
enum RaftIosAppTabIcon {
    static let size: CGFloat = 24
    static let cornerRadius: CGFloat = 6

    static func roundedSquare(
        _ source: UIImage,
        size: CGFloat = Self.size,
        cornerRadius: CGFloat = Self.cornerRadius
    ) -> UIImage? {
        guard size > 0, source.size.width > 0, source.size.height > 0 else { return nil }
        let canvas = CGSize(width: size, height: size)
        let bounds = CGRect(origin: .zero, size: canvas)
        return UIGraphicsImageRenderer(size: canvas).image { _ in
            UIBezierPath(roundedRect: bounds, cornerRadius: cornerRadius).addClip()
            let scale = max(size / source.size.width, size / source.size.height)
            let drawn = CGSize(width: source.size.width * scale, height: source.size.height * scale)
            source.draw(in: CGRect(
                x: (size - drawn.width) / 2,
                y: (size - drawn.height) / 2,
                width: drawn.width,
                height: drawn.height
            ))
        }.withRenderingMode(.alwaysOriginal)
    }

    /// An App's monochrome icon (#proj-apps:#152): white + alpha with its padding baked in, so it
    /// is fitted whole into the same 24pt box as the Lucide tab assets, with no clip, and drawn as
    /// a template image the bar tints like the built-in tabs (selected and unselected).
    static func glyph(_ source: UIImage, size: CGFloat = Self.size) -> UIImage? {
        guard size > 0, source.size.width > 0, source.size.height > 0 else { return nil }
        let canvas = CGSize(width: size, height: size)
        return UIGraphicsImageRenderer(size: canvas).image { _ in
            let scale = min(size / source.size.width, size / source.size.height)
            let drawn = CGSize(width: source.size.width * scale, height: source.size.height * scale)
            source.draw(in: CGRect(
                x: (size - drawn.width) / 2,
                y: (size - drawn.height) / 2,
                width: drawn.width,
                height: drawn.height
            ))
        }.withRenderingMode(.alwaysTemplate)
    }
}

/// A tab's icon: for third-party App tabs, the App's original-color rounded-square logo when
/// loaded; otherwise the web's Lucide glyph (template asset, tinted by the bar) when the app ships
/// it, SF Symbols otherwise. Lucide has no filled variants, so selection is the tint alone.
enum RaftIosTabIcon {
    static func images(
        for spec: RaftIosTabBarItemSpec,
        appImage: UIImage? = nil
    ) -> (normal: UIImage?, selected: UIImage?) {
        if spec.isAppPlace, let appImage = appImage {
            let rendered = spec.appImageIsGlyph
                ? RaftIosAppTabIcon.glyph(appImage)
                : RaftIosAppTabIcon.roundedSquare(appImage)
            if let rendered = rendered {
                return (rendered, rendered)
            }
        }
        if let assetName = spec.imageAssetName,
           let asset = UIImage(named: assetName)?.withRenderingMode(.alwaysTemplate) {
            return (asset, asset)
        }
        return (
            symbol(RaftIosTabBarItemMapping.imageNameCandidates(preferred: spec.systemImageName)),
            symbol(RaftIosTabBarItemMapping.imageNameCandidates(
                preferred: spec.selectedSystemImageName,
                fallback: spec.systemImageName
            ))
        )
    }

    private static func symbol(_ names: [String]) -> UIImage? {
        for name in names {
            if let image = UIImage(systemName: name) { return image }
        }
        return nil
    }
}

/// The iOS 26 bar built from system tabs (`UITabBarController.tabs`). The current-server tab is
/// a `UISearchTab`: iOS 26 draws it as its own round Liquid Glass button beside the bar, like
/// Music's separate Search, so its position, size, glass and alignment are UIKit's. It shows the
/// server's avatar (an original-colour image) and never takes the selection: the delegate
/// refuses every selection and runs the shell's handler instead (it opens the server panel).
@available(iOS 26.0, *)
final class RaftIosSystemTabs {
    private var tabsByKey: [String: UITab] = [:]
    private var keys: [String] = []
    /// What each tab's image was made from; the image is set again only when that changes (a
    /// new image relays the button out).
    private var imageSourceByKey: [String: String] = [:]
    /// Content for a tab: an empty, transparent placeholder (the shell draws the page).
    var makeContent: (String) -> UIViewController = { _ in
        let content = UIViewController()
        content.view.backgroundColor = .clear
        return content
    }

    /// The shell key of [tab], if it is one of these tabs.
    func key(for tab: UITab) -> String? {
        tabsByKey.first { $0.value === tab }?.key
    }

    func tab(for key: String) -> UITab? {
        tabsByKey[key]
    }

    /// Builds or updates [controller]'s tabs from [specs]; [panelImage] is the server's avatar
    /// (nil = its initial tile) and [appImages] maps `app:<clientId>` keys to decoded App logos.
    ///
    /// The server's UISearchTab is never changed in place: setting its title or image while the
    /// bar is not on screen leaves the bar's titles shrunk and truncated (iOS 26.5; CI probe).
    /// It is created configured, and replaced by a new one when its name or avatar changes.
    /// Page tabs are created with their icon and updated in place.
    func apply(
        _ specs: [RaftIosTabBarItemSpec],
        panelImage: UIImage?,
        appImages: [String: UIImage] = [:],
        to controller: UITabBarController
    ) {
        let nextKeys = specs.map(\.key)
        var replace = nextKeys != keys
        for spec in specs {
            guard let tab = tabsByKey[spec.key] else { continue }
            if (tab is UISearchTab) != spec.opensPanel { replace = true }
            if spec.opensPanel, imageSourceByKey[spec.key] != Self.panelSource(spec, panelImage) { replace = true }
        }
        if replace {
            var next: [String: UITab] = [:]
            let make = makeContent
            let tabs: [UITab] = specs.map { spec in
                let key = spec.key
                if spec.opensPanel {
                    let source = Self.panelSource(spec, panelImage)
                    if let existing = tabsByKey[key] as? UISearchTab, imageSourceByKey[key] == source {
                        next[key] = existing
                        return existing
                    }
                    let tab = UISearchTab { _ in make(key) }
                    // iOS 27 draws a search tab inside the bar's capsule unless it activates its
                    // own search field; iOS 26 always drew it as the round button beside the
                    // capsule. Turning this on keeps the server's avatar in its own round
                    // button on both. The server tab is never selected (the tab bar delegate
                    // refuses every selection and runs the shell's handler), so the embedded
                    // search field never opens.
                    tab.automaticallyActivatesSearch = true
                    tab.title = spec.title
                    // No badge on the server tab (artin 10-23).
                    tab.image = RaftIosServerAvatarImage.circle(
                        panelImage,
                        fallbackLabel: spec.avatarFallbackLabel,
                        diameter: RaftIosServerAvatarImage.diameter
                    )
                    tab.accessibilityLabel = spec.accessibilityLabel ?? spec.title
                    imageSourceByKey[key] = source
                    next[key] = tab
                    return tab
                }
                if let existing = tabsByKey[key], !(existing is UISearchTab) {
                    next[key] = existing
                    return existing
                }
                // A page tab gets its icon at creation: the bar lays the title out around it.
                let appImage = spec.isAppPlace ? appImages[key] : nil
                let tab = UITab(title: spec.title, image: RaftIosTabIcon.images(for: spec, appImage: appImage).normal, identifier: key) { _ in
                    make(key)
                }
                tab.accessibilityLabel = spec.accessibilityLabel ?? spec.title
                tab.badgeValue = spec.isAppPlace ? nil : spec.badgeValue
                imageSourceByKey[key] = Self.imageSource(spec, appImage)
                next[key] = tab
                return tab
            }
            tabsByKey = next
            keys = nextKeys
            imageSourceByKey = imageSourceByKey.filter { next[$0.key] != nil }
            controller.setTabs(tabs, animated: false)
        }
        for spec in specs where !spec.opensPanel {
            guard let tab = tabsByKey[spec.key] else { continue }
            if tab.title != spec.title { tab.title = spec.title }
            let label = spec.accessibilityLabel ?? spec.title
            if tab.accessibilityLabel != label { tab.accessibilityLabel = label }
            let appImage = spec.isAppPlace ? appImages[spec.key] : nil
            let source = Self.imageSource(spec, appImage)
            if imageSourceByKey[spec.key] != source {
                imageSourceByKey[spec.key] = source
                tab.image = RaftIosTabIcon.images(for: spec, appImage: appImage).normal
            }
            let badge = spec.isAppPlace ? nil : spec.badgeValue
            if tab.badgeValue != badge { tab.badgeValue = badge }
        }
    }

    /// What the server tab is drawn from: its name, label and avatar (or initial).
    private static func panelSource(_ spec: RaftIosTabBarItemSpec, _ image: UIImage?) -> String {
        let picture = image.map { "avatar:\(ObjectIdentifier($0).hashValue)" } ?? "initial:\(spec.avatarFallbackLabel ?? "")"
        return "\(spec.title)|\(spec.accessibilityLabel ?? "")|\(picture)"
    }

    private static func imageSource(_ spec: RaftIosTabBarItemSpec, _ appImage: UIImage?) -> String {
        let appPart = spec.isAppPlace
            ? (appImage.map { "app:\(spec.appImageIsGlyph ? "glyph" : "logo"):\(ObjectIdentifier($0).hashValue)" } ?? "app:none")
            : ""
        return "\(spec.imageAssetName ?? "")|\(spec.systemImageName)|\(appPart)"
    }

    /// Shows [key] as the selected page tab (programmatic: the delegate is not asked).
    func select(_ key: String?, in controller: UITabBarController) {
        guard let key = key, let tab = tabsByKey[key], !(tab is UISearchTab), controller.selectedTab !== tab else {
            return
        }
        controller.selectedTab = tab
    }
}
