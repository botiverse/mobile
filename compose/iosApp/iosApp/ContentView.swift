import Foundation
import SwiftUI
import UIKit
import shared

struct ContentView: View {
    @SwiftUI.StateObject private var oauthRouteStore = RaftIosOAuthRouteStore.shared
    // task #471: shell identity of the UIWindowScene hosting this view. Starts
    // at the legacy id; ShellContextResolver replaces it once the scene's
    // RaftIosSceneDelegate context is known.
    @SwiftUI.State private var shellContext = RaftIosShellContext()

    var body: some View {
        // task #419: the visual-testing capture harness launches the app with a
        // fixture page injected via env (host side sets SIMCTL_CHILD_… so the app
        // sees SLOCK_VISUAL_FIXTURE_PAGE). When present, render that fixture page
        // as the root instead of the app shell so the Simulator screenshot
        // captures the fixture. Same pageName+pageData contract as Android.
        if let scene = RaftNativeNavProto.demoScene {
            // PROTOTYPE: login-free native-navigation demo stack (see RaftNativeNavProtoDemo).
            RaftNativeNavProtoDemoView(scene: scene)
                .ignoresSafeArea()
        } else if let fixture = ContentView.visualFixtureLaunch() {
            RaftPageView(pageName: fixture.pageName, data: fixture.data)
                .ignoresSafeArea()
                // task #419: hide the status bar so the capture screenshot has no
                // clock/wifi/battery overlaying the fixture (the changing clock is
                // the main diff-noise source). This is applied at the SwiftUI layer
                // because the app uses the SwiftUI App lifecycle — the window's
                // UIHostingController honors this, whereas a UIKit prefers-hidden on
                // a VC embedded via a representable never gets consulted. The home
                // indicator has no SwiftUI control before iOS 16 (deployment target
                // is 14.1); left visible for now (fixed bottom bar, low diff impact).
                .statusBar(hidden: true)
                .onAppear {
                    // Settle signal for the capture job: it reads this line via
                    // `simctl launch --console` (+ a small buffer) before taking
                    // the screenshot, so it never catches the launch splash.
                    print("SLOCK_VISUAL_FIXTURE_READY page=\(fixture.pageName)")
                }
        } else {
            ShellHostView(oauthRouteStore: oauthRouteStore, shellContext: shellContext)
                .background(ShellContextResolver(context: $shellContext))
                // PROTOTYPE: the real-app capture script (RAFT_PROTO_REAL_SCENE only).
                .onAppear { RaftNativeNavProtoReal.startIfRequested() }
        }
    }

    fileprivate static func hostPageData(
        _ destination: RaftIosOAuthDestination,
        shellContext: RaftIosShellContext
    ) -> [String: Any] {
        var data = destination.pageData
        data["pageName"] = destination.pageName
        data["slockSocialAuthProviders"] = raftIosOAuthProviders
        // Shell identity contract (shared/shell/RaftShellStoreLaunch.kt). A blank or
        // absent slockShellInstanceId falls back to Legacy anyway, so injecting
        // "legacy-app-shell" for the single-window path is byte-equivalent.
        // slockShellServerId is always written — even as null — so a serialized
        // null never falls back to a feature route's legacy "serverId" field.
        data["slockShellInstanceId"] = shellContext.shellInstanceId
        data["slockShellServerId"] = shellContext.serverId ?? NSNull()
        if let owner = shellContext.routeOwner {
            data["slockRouteEnvironmentId"] = owner.environmentId
            data["slockRouteAccountId"] = owner.accountId
            data["slockRouteServerId"] = owner.serverId
        }
        if destination.pageName == "compose_slock_app_shell" {
            data["slockNativeTabBarRenderer"] = appTabBarRenderer()
        }
        return data
    }

    /// Fallback renderer only: every app-shell page created through RaftPageControllerFactory
    /// gets the system UITabBarController (RaftIosTabBarController) on all iOS versions, and
    /// shared prefers that host bar over this param.
    private static func appTabBarRenderer() -> String {
        if #available(iOS 26.0, *) {
            return "iosLiquidGlass"
        }
        return "sharedCompose"
    }

    private struct VisualFixtureLaunch {
        let pageName: String
        let data: [String: Any]
    }

    private static func visualFixtureLaunch() -> VisualFixtureLaunch? {
        let env = ProcessInfo.processInfo.environment
        guard let rawPage = env["SLOCK_VISUAL_FIXTURE_PAGE"] else { return nil }
        let pageName = rawPage.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !pageName.isEmpty else { return nil }
        // Default pageData mirrors Android's convention ({"pageName": <name>});
        // an explicit SLOCK_VISUAL_FIXTURE_PAGE_DATA JSON object overrides it.
        var data: [String: Any] = ["pageName": pageName]
        if let rawData = env["SLOCK_VISUAL_FIXTURE_PAGE_DATA"],
           let bytes = rawData.data(using: .utf8),
           let parsed = try? JSONSerialization.jsonObject(with: bytes) as? [String: Any] {
            data = parsed
        }
        return VisualFixtureLaunch(pageName: pageName, data: data)
    }
}

struct ContentView_Previews: PreviewProvider {
    static var previews: some View {
        ContentView()
    }
}

// task #471: the app-shell host for one window. Lives outside ContentView so
// the resolved RaftIosShellContext is observed (@ObservedObject) — a scene
// arriving via scene(_:continue:) mutates the context's @Published fields and
// must re-render with the new shell identity + route owner.
private struct ShellHostView: View {
    @SwiftUI.ObservedObject var oauthRouteStore: RaftIosOAuthRouteStore
    @SwiftUI.ObservedObject var shellContext: RaftIosShellContext

    var body: some View {
        let destination = oauthRouteStore.destination
        // task #483: a destination stamped for another shell leaves this
        // window untouched — render the neutral app shell instead.
        let targetShellId = destination.shellInstanceId?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let effective =
            !targetShellId.isEmpty && targetShellId != shellContext.shellInstanceId
            ? RaftIosOAuthDestination(
                pageName: "compose_slock_app_shell",
                pageData: ["pageName": "compose_slock_app_shell"],
                revision: "shell-mismatch",
                shellInstanceId: nil
            )
            : destination
        RaftPageView(
            pageName: effective.pageName,
            data: ContentView.hostPageData(effective, shellContext: shellContext)
        )
            // Rebuild when either the route or the owning shell changes.
            .id("\(effective.revision)|\(shellContext.shellInstanceId)")
            .ignoresSafeArea()
            .onOpenURL { url in
                RaftIosOpenURL.accept(
                    url,
                    shellInstanceId: shellContext.shellInstanceId,
                    source: "swiftui_open_url"
                )
            }
            .onAppear {
                RaftIosExternalShareLaunch.resumePendingIfNeeded(
                    shellInstanceId: shellContext.shellInstanceId
                )
                RaftIosMobileOAuthHost.shared.resumeDeferredCallbackIfNeeded()
            }
    }
}

// task #471: zero-size probe that walks to the hosting UIWindowScene and binds
// this view to that scene's RaftIosShellContext (registered by
// RaftIosSceneDelegate under session.persistentIdentifier). Falls back to the
// legacy shell when no scene is attached (e.g. previews).
private struct ShellContextResolver: UIViewRepresentable {
    @SwiftUI.Binding var context: RaftIosShellContext

    func makeUIView(context: Context) -> ProbeView {
        ProbeView(onResolve: { resolved in
            DispatchQueue.main.async {
                self.context = resolved
            }
        })
    }

    func updateUIView(_ uiView: ProbeView, context: Context) {
        uiView.resolveIfNeeded()
    }

    final class ProbeView: UIView {
        private let onResolve: (RaftIosShellContext) -> Void
        private var resolvedSessionId: String?

        init(onResolve: @escaping (RaftIosShellContext) -> Void) {
            self.onResolve = onResolve
            super.init(frame: .zero)
            isHidden = true
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) {
            fatalError("init(coder:) is not supported")
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            resolveIfNeeded()
        }

        func resolveIfNeeded() {
            guard let session = window?.windowScene?.session,
                  session.persistentIdentifier != resolvedSessionId else {
                return
            }
            resolvedSessionId = session.persistentIdentifier
            let resolved =
                RaftIosShellWindowRegistry.context(forSessionId: session.persistentIdentifier)
                    ?? RaftIosShellContext()
            onResolve(resolved)
        }
    }
}

// MARK: - Fully native navigation (behind mobile_ios_native_nav_v1, default off)
//
// artin, 2026-10-30: "我就想知道全原生是什么感觉". Pages listed in `RaftNativeNavProto` get the real
// UINavigationBar (system Back with the previous title, Liquid Glass bar buttons, the title
// published by the page's shared head) and the system interactive pop gesture instead of
// FDFullscreenPopGesture. Behind the switch `mobile_ios_native_nav_v1` (default off; see
// RaftNativeNavProto.enabled). A Debug build takes `RAFT_NATIVE_NAV=1|0` from the launch
// environment, for side-by-side captures of one build.
//
// `RAFT_PROTO_SCENE=<home|thread|members|midswipe|video>` launches a login-free demo stack built
// from visual-fixture pages (needs -PslockVisualFixtures=true): Home (tab root) -> #design ->
// Members. It prints `RAFT_PROTO_READY scene=<scene>` when the frame to capture is on screen
// (`RAFT_PROTO_DONE` after the video script).

let RaftNativeNavBarHostIdPageDataKeyName = "slockNativeNavBarHostId"

@objc final class RaftNativeNavProto: NSObject {
    /// This process's decision, read once (shared RaftIosNativeNavFlag): the server flag
    /// `mobile_ios_native_nav_v1` (default off, last evaluation kept on the device) or the
    /// Settings > Mobile switch (Beta), iPhone only. Off, no page gets a bridge or the real bar and the
    /// app behaves as before. A Debug build also takes `RAFT_NATIVE_NAV=1|0` from the launch
    /// environment (CI captures); a release build never reads it.
    @objc static let enabled: Bool = {
        #if DEBUG
        let launchOverride = ProcessInfo.processInfo.environment["RAFT_NATIVE_NAV"]
        #else
        let launchOverride: String? = nil
        #endif
        let decided = RaftIosNativeNavFlagKt.raftIosNativeNavLaunchDecision(launchOverride: launchOverride)
        print("RAFT_NATIVE_NAV decided=\(decided)")
        return decided
    }()

    /// Before the first decision (iOSApp init): only an iPhone offers the switch.
    static func installHostSupport() {
        RaftIosNativeNavFlag.shared.hostSupported = UIDevice.current.userInterfaceIdiom == .phone
    }

    /// The mapped pages (shared RaftIosNativeNavFlag.pageUsesNativeNavBar), with the switch on for
    /// this process; iPhone only (the switch is never on elsewhere; the idiom check stays as a guard).
    static func usesNativeNavBar(pageName: String) -> Bool {
        UIDevice.current.userInterfaceIdiom == .phone
            && RaftIosNativeNavFlag.shared.pageUsesNativeNavBar(enabled: enabled, pageName: pageName)
    }

    /// Pages whose title is large and collapses with their primary list (the tab root, lists).
    /// The conversation stays inline: its list is reversed (newest at the bottom), so a large
    /// title would only show after scrolling back to the first message (Messages is inline too).
    private static let largeTitlePageNames: Set<String> = [
        "compose_native_nav_proto_home",
        "compose_channel_members_parity_visual",
        "compose_thread_members",
    ]

    static func usesLargeTitle(pageName: String) -> Bool {
        largeTitleMirror && largeTitlePageNames.contains(pageName)
    }

    /// Off by default: runs 41118356672 / 41124126889 (iOS 27 simulator) showed UIKit does not
    /// track a content scroll view whose offset is written programmatically, even when it reports
    /// isTracking / isDragging: the bar height, the large-title view's frame / alpha / transform
    /// and the safe area stay put mid-collapse; past the range the title toggles to inline and on
    /// the way back the large row came back blank. A pushed page never got its large title at
    /// all (large-title view height 0). So lists use inline titles; `RAFT_PROTO_LARGE_TITLE=1`
    /// brings the scroll mirror back to reproduce that.
    static let largeTitleMirror: Bool =
        ProcessInfo.processInfo.environment["RAFT_PROTO_LARGE_TITLE"]?.trimmingCharacters(in: .whitespaces) == "1"


    /// In a capture with the prototype off, the same pages get a script-only bridge so the
    /// scripted scroll (and the real-app script's head actions) run in both modes.
    static func scriptsPage(pageName: String) -> Bool {
        (demoScene != nil || realScene != nil) && RaftIosNativeNavFlag.shared.isMappedPage(pageName: pageName)
    }

    /// `RAFT_PROTO_REAL_SCENE=<name>`: script the REAL signed-in app (with
    /// `RAFT_PROTO_FAKE_BACKEND=1`, on fabricated data); see RaftNativeNavProtoReal.
    static var realScene: String? {
        let scene = ProcessInfo.processInfo.environment["RAFT_PROTO_REAL_SCENE"]?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return scene.isEmpty ? nil : scene
    }

    static var demoScene: String? {
        let scene = ProcessInfo.processInfo.environment["RAFT_PROTO_SCENE"]?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return scene.isEmpty ? nil : scene
    }
}

/// Puts what the page's shared head publishes into the real navigation item, and mirrors the
/// page's primary Compose list into a hidden UIScrollView so UIKit's large title collapses with it.
final class RaftNativeNavBarHost: NSObject, RaftNativeNavBarListener {
    private weak var controller: UIViewController?
    let bridge: RaftNativeNavBarBridge
    private let hostId: String
    /// The page asks for a large title (tab root Home, the members list).
    private(set) var largeTitle: Bool

    // Mirror state
    private var mirror: RaftScrollMirror?
    private var expandedBarHeight: CGFloat = 0
    private var notFollowedChecks = 0
    private var followedChecks = 0
    private var reportedOffset: CGFloat = 0
    private var reportedContentHeight: CGFloat = 0
    private var expandedTop: CGFloat = 0
    private var collapseRange: CGFloat = 0
    private var metricsSource = "none"
    private var stuckReports = 0
    private var lastLoggedOffset: CGFloat = -1000
    private var lastExtras: [String: Any] = [:]
    private var lastTitle = ""
    private var lastSubtitle: String?
    private var lastActionsJson = "[]"

    init(controller: UIViewController, bridge: RaftNativeNavBarBridge, hostId: String, largeTitle: Bool) {
        self.controller = controller
        self.bridge = bridge
        self.hostId = hostId
        self.largeTitle = largeTitle
        super.init()
        controller.navigationItem.largeTitleDisplayMode = largeTitle ? .always : .never
    }

    func attach() {
        bridge.attachListener(listener: self)
        if let page = controller as? RaftPageViewController {
            page.raftNativeNavBarLayoutHook = { [weak self] reason in self?.pageDidLayout(reason: reason) }
        }
    }

    deinit {
        bridge.detachListener()
        RaftNativeNavBarRegistry.shared.unregister(hostId: hostId, bridge: bridge)
    }

    /// The stack's child that owns the navigation item (a tab root's UITabBarController).
    private var owner: UIViewController? {
        guard var owner = controller else { return nil }
        while let parent = owner.parent, !(parent is UINavigationController) {
            owner = parent
        }
        return owner
    }

    // MARK: Head

    func onNativeNavBarChanged(
        title: String,
        subtitle: String?,
        actionsJson: String,
        extrasJson: String,
        titleMenuJson: String,
        hasBack: Bool,
        nested: Bool,
        titleImage: RaftNativeTabBarAvatar?
    ) {
        if titleImage !== lastTitleImageSource {
            lastTitleImageSource = titleImage
            lastTitleImage = titleImage.flatMap { RaftNativeNavTitleView.image(from: $0) }
        }
        lastTitle = title
        lastSubtitle = subtitle
        lastActionsJson = actionsJson
        lastTitleMenuJson = titleMenuJson
        lastHasBack = hasBack
        lastNested = nested
        lastExtras = ((try? JSONSerialization.jsonObject(with: Data(extrasJson.utf8))) as? [String: Any]) ?? [:]
        clearGeneration += 1
        setHeadHidden(false)
        applyHead()
    }

    /// No head on screen (a shell tab that draws its own Compose head): hide the bar. Deferred a
    /// turn, so a tab switch (old head leaves, new head publishes in the same frame) never blinks.
    func onNativeNavBarCleared() {
        clearGeneration += 1
        lastAnnouncedStatus = nil
        let generation = clearGeneration
        DispatchQueue.main.async { [weak self] in
            guard let self, self.clearGeneration == generation else { return }
            self.setHeadHidden(true)
            RaftNativeNavProtoDemo.marker("RAFT_PROTO_HEAD cleared")
        }
    }

    private func setHeadHidden(_ hidden: Bool) {
        guard let page = controller as? RaftPageViewController else { return }
        if hidden {
            page.raftNativeNavBarInterceptsBack = false
        }
        guard page.raftNativeNavBarHeadHidden != hidden else { return }
        page.raftNativeNavBarHeadHidden = hidden
        if let owner, let nav = owner.navigationController, nav.topViewController === owner {
            nav.setNavigationBarHidden(hidden, animated: false)
        }
    }

    private var lastTitleMenuJson = "[]"
    private var lastCopyText: String?
    /// The title view's tile / avatar as the app drew it (RaftNativeNavBarTitleImageCapture).
    private var lastTitleImageSource: RaftNativeTabBarAvatar?
    private var lastTitleImage: UIImage?
    private var lastBarWidth: CGFloat = 0
    private var lastSideInsets: CGFloat = 0
    private var lastIsStackRoot = false
    private var lastCompact = false
    private var hasLeadingTitleView = false
    private var lastHasBack = false
    private var lastNested = false
    private var lastAnnouncedStatus: String? = nil
    private var clearGeneration = 0

    private func applyHead() {
        guard let controller, let owner else { return }
        if owner !== controller,
           let tabs = owner as? UITabBarController,
           tabs.selectedViewController !== controller {
            // A demo tab root: only the selected tab names the root.
            return
        }
        let item = owner.navigationItem
        let isStackRoot = owner.navigationController?.viewControllers.first === owner
        // The Compose head's type on the bar's own title (artin, task #98: too small).
        if let bar = owner.navigationController?.navigationBar {
            RaftNativeNavBarType.style(bar)
        }
        item.title = lastTitle
        // Ask for the previous title on the next page's Back.
        item.backButtonTitle = lastTitle
        item.backButtonDisplayMode = .default
        item.largeTitleDisplayMode = largeTitle ? .always : .never
        let refreshing = (lastExtras["refreshing"] as? Bool) ?? false
        let status = (lastExtras["status"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let badge = lastExtras["badge"] as? String
        let leading = lastExtras["leading"] as? [String: Any]
        let titleTap = (lastExtras["titleTap"] as? Bool) ?? false
        // A reply thread's conversation name (web ThreadPanelHeader): the subtitle opens the parent
        // message in its channel or DM, so it needs the title view's own subtitle label.
        let subtitleTap = (lastExtras["subtitleTap"] as? Bool) ?? false
        // A title that opens a menu drawn by the page (Home's server switcher): its chevron,
        // "down" while closed, "up" while open.
        let chevron = lastExtras["chevron"] as? String
        let copyText = (lastExtras["copyText"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        lastCopyText = copyText
        let titleMenu = RaftNativeNavBarHost.parseActions(lastTitleMenuJson)
        var subtitle = lastSubtitle
        let isTopController = owner.navigationController == nil || owner.navigationController?.topViewController === owner
        if isTopController && status != lastAnnouncedStatus {
            lastAnnouncedStatus = status
            if let status {
                UIAccessibility.post(notification: .announcement, argument: status)
            }
        } else if !isTopController {
            lastAnnouncedStatus = status
        }
        // Left-aligned titles (artin, phase 2 review: the centred title reads wrong for Raft).
        // iOS 16+: the editor style puts the title (and its title menu chevron) right after Back,
        // with the system's own truncation. A head with extras (channel tile / avatar, count,
        // spinner, status, a title tap, copyable title) draws them in a leading title view instead
        // (a custom-view bar item without the iOS 26 glass capsule), and the centred title is suppressed.
        var editorStyle = false
        if #available(iOS 16.0, *) {
            item.style = .editor
            editorStyle = true
        }
        var leadingTitleView: RaftNativeNavTitleView?
        let hasAvatarMenu = !titleMenu.isEmpty && (leading?["kind"] as? String) == "agent_conversation"
        // iOS 16–18 do not have UINavigationItem.subtitle (introduced in iOS 26); route any
        // non-empty subtitle through RaftNativeNavTitleView so subtitles stay visible there.
        let supportsSystemSubtitle = item.responds(to: NSSelectorFromString("setSubtitle:"))
        let hasSubtitle = subtitle.map { !$0.isEmpty } ?? false
        let needsSubtitleInTitleView = hasSubtitle && !supportsSystemSubtitle
        if largeTitle {
            // A large title cannot carry a title view: the count goes in the subtitle line.
            item.titleView = nil
            if let badge, subtitle == nil { subtitle = badge }
        } else if !titleMenu.isEmpty && !hasAvatarMenu && editorStyle {
            item.titleView = nil
        } else if (titleMenu.isEmpty || hasAvatarMenu) && (leading != nil || refreshing || status != nil || badge != nil || titleTap || subtitleTap || chevron != nil || copyText != nil || needsSubtitleInTitleView || !editorStyle) {
            // A compact-height bar (landscape iPhone) has room for one line only.
            let compact = (owner.navigationController ?? owner).traitCollection.verticalSizeClass == .compact
            let avatarMenu = hasAvatarMenu ? UIMenu(children: menuElements(titleMenu)) : nil
            let view = RaftNativeNavTitleView(
                title: lastTitle, subtitle: compact ? nil : lastSubtitle, leading: leading, leadingImage: lastTitleImage,
                badge: badge, refreshing: refreshing, status: status, compact: compact, chevron: chevron,
                avatarMenu: avatarMenu, avatarAccessibilityLabel: leading?["accessibilityLabel"] as? String,
                titleTap: titleTap, subtitleTap: subtitleTap
            )
            var subtitleTapGesture: UITapGestureRecognizer?
            if subtitleTap, let subtitleLabel = view.subtitleLabel {
                subtitleLabel.isUserInteractionEnabled = true
                let gesture = UITapGestureRecognizer(target: self, action: #selector(subtitleTapped))
                subtitleLabel.addGestureRecognizer(gesture)
                subtitleTapGesture = gesture
            }
            if titleTap {
                // When the leading avatar owns its own UIMenu (Lounge / Private switcher), bind
                // the title tap to the text stack so tapping the avatar pill still opens its menu.
                let tapTarget: UIView = hasAvatarMenu ? (view.textStackView ?? view) : view
                tapTarget.isUserInteractionEnabled = true
                let gesture = UITapGestureRecognizer(target: self, action: #selector(titleTapped))
                if let subtitleTapGesture {
                    gesture.require(toFail: subtitleTapGesture)
                }
                tapTarget.addGestureRecognizer(gesture)
            }
            if copyText != nil {
                let copyTarget: UIView = hasAvatarMenu ? (view.textStackView ?? view) : view
                copyTarget.isUserInteractionEnabled = true
                let longPress = UILongPressGestureRecognizer(target: self, action: #selector(titleLongPressed(_:)))
                longPress.minimumPressDuration = 0.45
                copyTarget.addGestureRecognizer(longPress)
            }
            leadingTitleView = view
            // An empty title view keeps UIKit from drawing the title a second time in the middle.
            item.titleView = UIView(frame: .zero)
        } else {
            item.titleView = nil
        }
        // iOS 26 navigation subtitles; looked up at run time so the prototype builds on any SDK.
        // A title view carries its own subtitle (else UIKit draws it a second time under it).
        if supportsSystemSubtitle {
            item.setValue(item.titleView == nil ? subtitle : nil, forKey: "subtitle")
        }

        // Title menu (Home's server switcher): the system chevron beside the title.
        // When the menu is attached to the B1 conversation avatar pill (`hasAvatarMenu`), it lives
        // on the avatar button inside `RaftNativeNavTitleView` rather than `titleMenuProvider`.
        var leadingItems: [UIBarButtonItem] = []
        if #available(iOS 16.0, *) {
            if titleMenu.isEmpty || hasAvatarMenu {
                item.titleMenuProvider = nil
            } else {
                let rows = menuElements(titleMenu)
                item.titleMenuProvider = { _ in UIMenu(children: rows) }
            }
        } else if !titleMenu.isEmpty && !hasAvatarMenu {
            let switcher = UIBarButtonItem(title: lastTitle, image: nil, primaryAction: nil, menu: UIMenu(children: menuElements(titleMenu)))
            leadingItems.append(switcher)
        }

        // Back: a pushed page pops with the stack's Back; a head that intercepts Back (an in-page
        // sub-view or an open phone side-card cover) runs its own Back and yields system swipe-back
        // so an edge swipe dismisses the cover instead of popping the page; at the stack's root the
        // head's Back is a leading button.
        let interceptsBack = lastHasBack && lastNested && !isStackRoot
        var ownBackButton = false
        var useCustomBack = false
        if lastHasBack && isStackRoot {
            useCustomBack = true
        } else if #available(iOS 16.0, *) {
            item.hidesBackButton = false
            if interceptsBack {
                item.backAction = UIAction { [weak self] _ in _ = self?.bridge.actionTapped(id: "back") }
            } else {
                item.backAction = nil
            }
        } else if interceptsBack {
            useCustomBack = true
        } else {
            item.hidesBackButton = false
        }
        if useCustomBack {
            let back = UIBarButtonItem(
                title: nil,
                // The Compose head's Back glyph (RaftBackButton: arrow-left).
                image: RaftNativeNavIcon.image(asset: "lucide-arrow-left", symbol: "chevron.backward"),
                primaryAction: UIAction { [weak self] _ in _ = self?.bridge.actionTapped(id: "back") },
                menu: nil
            )
            back.accessibilityLabel = "Back"
            if #available(iOS 16.0, *) {
                back.menuRepresentation = UIAction(
                    title: back.accessibilityLabel ?? "Back",
                    image: RaftNativeNavIcon.image(
                        asset: "lucide-arrow-left",
                        symbol: "chevron.backward",
                        pointSize: RaftNativeNavIcon.menuPointSize
                    )
                ) { [weak self] _ in _ = self?.bridge.actionTapped(id: "back") }
            }
            leadingItems.insert(back, at: 0)
            if !isStackRoot {
                item.hidesBackButton = true
            }
            ownBackButton = true
        }
        if let page = owner as? RaftPageViewController {
            page.raftNativeNavBarInterceptsBack = interceptsBack
        }

        let actions = RaftNativeNavBarHost.parseActions(lastActionsJson)
        let compact = (owner.navigationController ?? owner).traitCollection.verticalSizeClass == .compact
        let measuredBarWidth = owner.navigationController?.navigationBar.bounds.width ?? 0
        let loadedViewWidth = owner.isViewLoaded ? owner.view.bounds.width : 0
        let fallbackSceneWidth: CGFloat = Self.preferredSceneWidth()
        let barWidth = measuredBarWidth > 0 ? measuredBarWidth : (loadedViewWidth > 0 ? loadedViewWidth : fallbackSceneWidth)
        let sideInsets: CGFloat =
            owner.isViewLoaded
                ? (owner.view.safeAreaInsets.left + owner.view.safeAreaInsets.right)
                : 0
        lastIsStackRoot = isStackRoot
        lastCompact = compact
        lastBarWidth = barWidth
        lastSideInsets = sideInsets
        hasLeadingTitleView = leadingTitleView != nil
        let leadingActions = actions.filter { $0.placement == "leading" }
        let trailingActions = actions.filter { $0.placement == "trailing" }
        let overflow = actions.filter { $0.placement == "overflow" }
        if let leadingTitleView {
            // Room left for it: the bar minus Back, extra leading actions, trailing buttons,
            // overflow ⋯, and side safe areas; it truncates its title inside that (recomputed when
            // the bar's width changes). Guard owner.isViewLoaded so prefill before pushViewController
            // does not trigger a premature loadView() or collapse maxWidth to 80pt.
            let isLiquidGlassBar: Bool
            if #available(iOS 26.0, *) {
                isLiquidGlassBar = true
            } else {
                isLiquidGlassBar = false
            }
            let trailingMetrics: [RaftNativeNavBarLayout.TrailingButtonMetric] = trailingActions.map { action in
                let hasGlyph = RaftNativeNavIcon.image(asset: action.asset, symbol: action.symbol) != nil
                let textWidth: CGFloat? = hasGlyph
                    ? nil
                    : (action.label as NSString).size(withAttributes: [.font: UIFont.systemFont(ofSize: 17)]).width
                return RaftNativeNavBarLayout.TrailingButtonMetric(
                    hasCount: action.count != nil && action.children.isEmpty && hasGlyph,
                    textWidth: textWidth
                )
            }
            leadingTitleView.maxWidth = RaftNativeNavBarLayout.titleMaxWidth(
                barWidth: barWidth,
                sideInsets: sideInsets,
                isLiquidGlassBar: isLiquidGlassBar,
                hasSystemBack: !isStackRoot && !item.hidesBackButton,
                hasOwnBack: ownBackButton,
                extraLeadingCount: leadingActions.count,
                trailingButtons: trailingMetrics,
                hasOverflow: !overflow.isEmpty,
                hasLargeTitleSpinner: largeTitle && refreshing
            )
            let titleItem = UIBarButtonItem(customView: leadingTitleView)
            if #available(iOS 26.0, *) {
                titleItem.hidesSharedBackground = true
            }
            leadingItems.append(titleItem)
        }
        leadingItems.append(contentsOf: leadingActions.map { barItem($0) })
        item.leftBarButtonItems = leadingItems.isEmpty ? nil : leadingItems
        item.leftItemsSupplementBackButton = true

        var barItems: [UIBarButtonItem] = []
        if !overflow.isEmpty {
            let menu = UIMenu(children: menuElements(overflow))
            let overflowHasAttention = overflow.contains { $0.attention || (($0.badge ?? 0) > 0) }
            let overflowBadgeSum = overflow.compactMap { $0.badge }.filter { $0 > 0 }.reduce(0, +)
            let moreImage = RaftNativeNavIcon.image(asset: "lucide-ellipsis", symbol: "ellipsis")
            let more: UIBarButtonItem
            if #available(iOS 26.0, *) {
                more = UIBarButtonItem(title: nil, image: moreImage, primaryAction: nil, menu: menu)
                if overflowHasAttention {
                    MainActor.assumeIsolated { more.badge = .indicator() }
                }
            } else if overflowHasAttention {
                more = customBarItem(
                    label: "More",
                    image: moreImage,
                    primaryAction: nil,
                    menu: menu,
                    enabled: true,
                    checked: false,
                    badge: nil,
                    attention: true,
                    accessibilityValue: overflowBadgeSum > 0 ? "\(overflowBadgeSum)" : "Attention"
                )
            } else {
                more = UIBarButtonItem(title: nil, image: moreImage, primaryAction: nil, menu: menu)
            }
            more.accessibilityLabel = "More"
            if overflowHasAttention && more.accessibilityValue == nil {
                more.accessibilityValue = overflowBadgeSum > 0 ? "\(overflowBadgeSum)" : "Attention"
            }
            if #available(iOS 16.0, *) {
                more.menuRepresentation = UIMenu(
                    title: more.accessibilityLabel ?? "More",
                    image: RaftNativeNavIcon.image(
                        asset: "lucide-ellipsis",
                        symbol: "ellipsis",
                        pointSize: RaftNativeNavIcon.menuPointSize
                    ),
                    children: menuElements(overflow)
                )
            }
            barItems.append(more)
        }
        // rightBarButtonItems run from the trailing edge in: the ⋯ outermost, then the buttons
        // so that they read in listed order.
        barItems.append(contentsOf: trailingActions.reversed().map { barItem($0) })
        if largeTitle && refreshing {
            let spinner = UIActivityIndicatorView(style: .medium)
            spinner.startAnimating()
            barItems.append(UIBarButtonItem(customView: spinner))
        }
        item.rightBarButtonItems = barItems
        let trailingIds = actions.filter { $0.placement == "trailing" }.map(\.id).joined(separator: ",")
        let overflowIds = overflow.map(\.id).joined(separator: ",")
        RaftNativeNavProtoDemo.marker(
            "RAFT_PROTO_HEAD title=\(lastTitle) large=\(largeTitle) titleView=\(item.titleView != nil) " +
                "trailing=[\(trailingIds)] overflow=[\(overflowIds)] titleMenu=\(titleMenu.count) " +
                "ownBack=\(ownBackButton) backAction=\(lastHasBack && lastNested && !isStackRoot) refreshing=\(refreshing)"
        )
    }

    /// The page became the shown one again (a demo tab selected): apply its last head.
    func reapply() {
        if !lastTitle.isEmpty { applyHead() }
    }

    @objc private func titleTapped() {
        _ = bridge.actionTapped(id: "title")
    }

    @objc private func subtitleTapped() {
        _ = bridge.actionTapped(id: "subtitle")
    }

    @objc private func titleLongPressed(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began, let text = lastCopyText, !text.isEmpty else { return }
        UIPasteboard.general.string = text
        let haptic = UIImpactFeedbackGenerator(style: .light)
        haptic.impactOccurred()
        UIAccessibility.post(notification: .announcement, argument: "Copied")
        _ = bridge.actionTapped(id: "title-copy")
    }

    private struct Action {
        let id: String
        let label: String
        let subtitle: String?
        /// The design-system glyph (`lucide-<name>` in the asset catalog), preferred over [symbol].
        let asset: String?
        let symbol: String?
        let badge: Int?
        /// A plain count beside the glyph, not unread (the channel's members), already capped ("99+").
        let count: String?
        let attention: Bool
        let enabled: Bool
        let checked: Bool
        let destructive: Bool
        let dividerBefore: Bool
        let placement: String
        let children: [Action]
    }

    private static func parseAction(_ row: [String: Any]) -> Action? {
        guard let id = row["id"] as? String else { return nil }
        let children = (row["children"] as? [[String: Any]])?.compactMap { parseAction($0) } ?? []
        return Action(
            id: id,
            label: row["label"] as? String ?? id,
            subtitle: (row["subtitle"] as? String).flatMap { $0.isEmpty ? nil : $0 },
            asset: row["imageAsset"] as? String,
            symbol: row["systemSymbol"] as? String,
            badge: (row["badge"] as? NSNumber)?.intValue,
            count: (row["count"] as? String).flatMap { $0.isEmpty ? nil : $0 },
            attention: (row["attention"] as? Bool) ?? false,
            enabled: (row["enabled"] as? Bool) ?? true,
            checked: (row["checked"] as? Bool) ?? false,
            destructive: (row["destructive"] as? Bool) ?? false,
            dividerBefore: (row["dividerBefore"] as? Bool) ?? false,
            placement: row["placement"] as? String ?? "trailing",
            children: children
        )
    }

    private static func parseActions(_ json: String) -> [Action] {
        guard let rows = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [[String: Any]] else {
            return []
        }
        return rows.compactMap { parseAction($0) }
    }

    /// Groups menu rows into inline sections wherever `dividerBefore` is true, drawing UIKit's
    /// native menu separators between groups.
    private func menuElements(_ actions: [Action]) -> [UIMenuElement] {
        RaftNativeNavBarMenuSections.build(actions, dividerBefore: { $0.dividerBefore }, element: { menuElement($0) })
    }

    /// A ⋯ / title-menu row (a submenu when it has children).
    private func menuElement(_ action: Action) -> UIMenuElement {
        let image = RaftNativeNavIcon.image(asset: action.asset, symbol: action.symbol, pointSize: RaftNativeNavIcon.menuPointSize)
        if !action.children.isEmpty {
            return UIMenu(title: action.label, image: image, children: menuElements(action.children))
        }
        let title: String
        if action.subtitle != nil {
            if let badge = action.badge, badge > 0 {
                title = "\(action.label) · \(badge)"
            } else if action.attention {
                title = "\(action.label) ●"
            } else {
                title = action.label
            }
        } else {
            title = action.label
        }
        let row = UIAction(title: title, image: image) { [weak self] _ in
            _ = self?.bridge.actionTapped(id: action.id)
        }
        var attributes: UIMenuElement.Attributes = []
        if !action.enabled { attributes.insert(.disabled) }
        if action.destructive { attributes.insert(.destructive) }
        row.attributes = attributes
        row.state = action.checked ? .on : .off
        if #available(iOS 16.0, *) {
            if let subtitle = action.subtitle {
                row.subtitle = subtitle
            } else if let badge = action.badge, badge > 0 {
                row.subtitle = "\(badge)"
            } else if let count = action.count {
                row.subtitle = count
            } else if action.attention {
                row.subtitle = "●"
            }
        }
        return row
    }

    /// A bar button: its design-system glyph, else its SF Symbol, else its label as text; a submenu
    /// opens on tap; a count badge or attention dot, checked toggle state, or a plain count beside
    /// the glyph ([countBarItem]).
    private func barItem(_ action: Action) -> UIBarButtonItem {
        let image = RaftNativeNavIcon.image(asset: action.asset, symbol: action.symbol)
        if let count = action.count, action.children.isEmpty, let image {
            return countBarItem(action, image: image, count: count)
        }
        let submenu: UIMenu? = !action.children.isEmpty
            ? UIMenu(title: action.label, children: menuElements(action.children))
            : nil
        let primaryAction: UIAction? = submenu == nil
            ? UIAction { [weak self] _ in _ = self?.bridge.actionTapped(id: action.id) }
            : nil
        let badgeCount = (action.badge ?? 0) > 0 ? action.badge : nil
        let hasBadgeOrAttention = badgeCount != nil || action.attention
        let accessibilityValue: String? = {
            if let badgeCount { return "\(badgeCount)" }
            if action.attention { return "Attention" }
            return nil
        }()

        // On iOS < 26, UIBarButtonItem has no native badge/attention indicator (and iOS 15 has no
        // UIBarButtonItem.isSelected), so route badged/attention (or iOS 15 checked) items through
        // RaftNativeNavBarButton so Home bell counts & indicators remain visible on all iOS versions.
        let needsCustomButton: Bool
        if #available(iOS 26.0, *) {
            needsCustomButton = false
        } else if #available(iOS 16.0, *) {
            needsCustomButton = hasBadgeOrAttention
        } else {
            needsCustomButton = hasBadgeOrAttention || action.checked
        }
        if needsCustomButton {
            let item = customBarItem(
                label: action.label,
                image: image,
                primaryAction: primaryAction,
                menu: submenu,
                enabled: action.enabled,
                checked: action.checked,
                badge: badgeCount,
                attention: action.attention,
                accessibilityValue: accessibilityValue
            )
            if #available(iOS 16.0, *) {
                item.menuRepresentation = menuElement(action)
            }
            return item
        }

        let button = UIBarButtonItem(
            title: image == nil ? action.label : nil,
            image: image,
            primaryAction: primaryAction,
            menu: submenu
        )
        button.isEnabled = action.enabled
        button.accessibilityLabel = action.label
        button.accessibilityValue = accessibilityValue
        if #available(iOS 16.0, *) {
            button.isSelected = action.checked
            button.menuRepresentation = menuElement(action)
        }
        if action.checked {
            button.accessibilityTraits.insert(.selected)
        }
        if #available(iOS 26.0, *) {
            if let badgeCount {
                // The bridge always calls on the main thread; the Badge factory is main-actor.
                MainActor.assumeIsolated { button.badge = .count(badgeCount) }
            } else if action.attention {
                MainActor.assumeIsolated { button.badge = .indicator() }
            }
        }
        return button
    }

    /// Custom bar button item for iOS < 26 badge pills, attention dots, and checked toggles with
    /// a >=44pt effective touch target.
    private func customBarItem(
        label: String,
        image: UIImage?,
        primaryAction: UIAction?,
        menu: UIMenu?,
        enabled: Bool,
        checked: Bool,
        badge: Int?,
        attention: Bool,
        accessibilityValue: String?
    ) -> UIBarButtonItem {
        var config = UIButton.Configuration.plain()
        if let image {
            config.image = image
            config.contentInsets = NSDirectionalEdgeInsets(top: 6, leading: 6, bottom: 6, trailing: 6)
        } else {
            config.title = label
            config.contentInsets = NSDirectionalEdgeInsets(top: 6, leading: 8, bottom: 6, trailing: 8)
        }
        config.baseForegroundColor = checked ? .tintColor : .label
        let button = RaftNativeNavBarButton(configuration: config, primaryAction: primaryAction)
        if let menu {
            button.menu = menu
            button.showsMenuAsPrimaryAction = true
        }
        button.isEnabled = enabled
        button.accessibilityLabel = label
        button.accessibilityValue = accessibilityValue
        button.applyCheckedAppearance(checked)
        button.applyBadge(count: badge, attention: attention)
        button.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            button.widthAnchor.constraint(greaterThanOrEqualToConstant: 36),
            button.heightAnchor.constraint(greaterThanOrEqualToConstant: 36),
        ])
        let item = UIBarButtonItem(customView: button)
        item.isEnabled = enabled
        item.accessibilityLabel = label
        item.accessibilityValue = accessibilityValue
        if checked {
            item.accessibilityTraits.insert(.selected)
        }
        return item
    }

    /// The Members button: its glyph and the member count beside it in muted text, as the web
    /// header draws it (Space Mono Bold `text-mono-meta`), not the system's red
    /// badge, which read as that many unread (#proj-mobile:#162).
    private func countBarItem(_ action: Action, image: UIImage, count: String) -> UIBarButtonItem {
        var config = UIButton.Configuration.plain()
        config.image = image
        config.imagePadding = 4
        config.contentInsets = NSDirectionalEdgeInsets(top: 4, leading: 6, bottom: 4, trailing: 6)
        config.baseForegroundColor = action.checked ? .tintColor : .label
        var title = AttributedString(count)
        // Space Mono: every figure is one width already (the web's tabular-nums).
        title.font = RaftNativeNavBarType.font(RaftNativeNavBarType.count, fallbackWeight: .bold)
        title.foregroundColor = action.checked ? UIColor.tintColor : UIColor.secondaryLabel
        config.attributedTitle = title
        let button = RaftNativeNavBarButton(
            configuration: config,
            primaryAction: UIAction { [weak self] _ in _ = self?.bridge.actionTapped(id: action.id) }
        )
        button.isEnabled = action.enabled
        button.accessibilityLabel = action.label
        button.accessibilityValue = count
        button.applyCheckedAppearance(action.checked)
        if action.attention || (action.badge ?? 0) > 0 {
            button.applyBadge(count: action.badge, attention: action.attention)
        }
        let item = UIBarButtonItem(customView: button)
        item.isEnabled = action.enabled
        item.accessibilityLabel = action.label
        item.accessibilityValue = count
        if action.checked {
            item.accessibilityTraits.insert(.selected)
        }
        if #available(iOS 16.0, *) {
            item.menuRepresentation = menuElement(action)
        }
        return item
    }

    // MARK: Large-title mirror

    func onNativeNavBarScroll(offset: Double, contentHeight: Double, dragging: Bool) {
        reportedOffset = CGFloat(offset)
        reportedContentHeight = CGFloat(contentHeight)
        if let mirror, mirror.simulatedDragging != dragging {
            mirror.simulatedDragging = dragging
            RaftNativeNavProtoDemo.marker("RAFT_PROTO_MIRROR dragging=\(dragging)")
        }
        applyMirror()
        if largeTitle, collapseRange > 0 {
            // Read back what UIKit did with the bar once it has laid out.
            DispatchQueue.main.async { [weak self] in self?.verifyMirror() }
        }
    }

    private func ensureMirror() {
        guard largeTitle, mirror == nil, let controller, controller.isViewLoaded else { return }
        let scroll = RaftScrollMirror(frame: controller.view.bounds)
        scroll.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        scroll.isUserInteractionEnabled = false
        scroll.scrollsToTop = false
        scroll.showsVerticalScrollIndicator = false
        scroll.showsHorizontalScrollIndicator = false
        scroll.backgroundColor = .clear
        scroll.contentInsetAdjustmentBehavior = .always
        scroll.accessibilityElementsHidden = true
        // Behind the Compose content: never seen, never touched.
        controller.view.insertSubview(scroll, at: 0)
        mirror = scroll
        controller.setContentScrollView(scroll, for: .top)
        if let owner, owner !== controller {
            owner.setContentScrollView(scroll, for: .top)
        }
        RaftNativeNavProtoDemo.marker("RAFT_PROTO_MIRROR_ATTACHED page=\(type(of: controller))")
    }

    private func applyMirror() {
        guard let mirror, let controller else { return }
        let bounds = controller.view.bounds
        let base = expandedTop > 0 ? expandedTop : mirror.adjustedContentInset.top
        let height = max(bounds.height + collapseRange + 400, reportedContentHeight + base + 200)
        if abs(mirror.contentSize.height - height) > 1 || mirror.contentSize.width != bounds.width {
            mirror.contentSize = CGSize(width: bounds.width, height: height)
        }
        let target = -base + reportedOffset
        if abs(mirror.contentOffset.y - target) > 0.25 {
            mirror.contentOffset = CGPoint(x: 0, y: target)
        }
    }

    private static func preferredSceneWidth() -> CGFloat {
        let windowScenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let preferred =
            windowScenes.first(where: { $0.activationState == .foregroundActive })
            ?? windowScenes.first(where: { $0.activationState == .foregroundInactive })
            ?? windowScenes.first
        let keyWindowWidth =
            preferred?.windows.first(where: { $0.isKeyWindow })?.bounds.width
            ?? preferred?.windows.first?.bounds.width
            ?? 0
        let width = keyWindowWidth > 0 ? keyWindowWidth : (preferred?.coordinateSpace.bounds.width ?? 0)
        return width > 0 ? width : 390
    }

    /// RaftPageViewController laid out / appeared.
    private func pageDidLayout(reason: String) {
        // Rotation / a new bar width / mounted into UINavigationController after prefill:
        // style the bar and re-measure the leading title's room if geometry or stack root changed.
        if let owner, let bar = owner.navigationController?.navigationBar, !lastTitle.isEmpty {
            RaftNativeNavBarType.style(bar)
            let sideInsets = owner.isViewLoaded ? (owner.view.safeAreaInsets.left + owner.view.safeAreaInsets.right) : 0
            let isStackRoot = owner.navigationController?.viewControllers.first === owner
            let compact = (owner.navigationController ?? owner).traitCollection.verticalSizeClass == .compact
            let leadingGeometryChanged =
                hasLeadingTitleView && (
                    abs(bar.bounds.width - lastBarWidth) > 1
                        || abs(sideInsets - lastSideInsets) > 1
                        || compact != lastCompact
                )
            if leadingGeometryChanged || isStackRoot != lastIsStackRoot {
                applyHead()
            }
        }
        guard largeTitle, let controller else { return }
        ensureMirror()
        guard let mirror else { return }
        if mirror.frame != controller.view.bounds { mirror.frame = controller.view.bounds }
        measureMetricsIfNeeded(reason: reason)
        applyMirror()
        if reason == "appear" {
            // A pushed page appears while the push still runs: measure once the transition settles
            // rather than guessing with a fixed wall-clock delay.
            if let coordinator = controller.navigationController?.transitionCoordinator ?? controller.transitionCoordinator {
                coordinator.animate(alongsideTransition: nil) { [weak self] _ in
                    DispatchQueue.main.async {
                        self?.measureMetricsIfNeeded(reason: "settled")
                        self?.applyMirror()
                    }
                }
            } else {
                DispatchQueue.main.async { [weak self] in
                    self?.measureMetricsIfNeeded(reason: "settled")
                    self?.applyMirror()
                }
            }
        }
    }

    private var settled: Bool {
        guard let controller, let nav = controller.navigationController else { return false }
        return controller.view.window != nil && nav.transitionCoordinator == nil && !nav.isNavigationBarHidden
    }

    private func measureMetricsIfNeeded(reason: String) {
        guard collapseRange == 0, metricsSource != "failed", reportedOffset == 0, settled, let controller else { return }
        let top = controller.view.safeAreaInsets.top
        guard top > 0 else { return }
        let (range, source) = RaftNativeNavBarHost.largeTitleHeight(in: controller.navigationController?.navigationBar)
        expandedTop = top
        collapseRange = range
        metricsSource = source
        expandedBarHeight = controller.navigationController?.navigationBar.frame.height ?? 0
        bridge.setLargeTitleMetrics(expandedTop: Double(top), collapseRange: Double(range))
        RaftNativeNavProtoDemo.marker(
            "RAFT_PROTO_LARGE_TITLE expandedTop=\(top) range=\(range) source=\(source) reason=\(reason)"
        )
    }

    /// The large title's own row in the bar (UIKit's private large-title view), else the
    /// iOS 26 default; corrected below from what the bar really does once fully collapsed.
    static func largeTitleView(in bar: UINavigationBar?) -> UIView? {
        guard let bar else { return nil }
        var found: UIView?
        func walk(_ view: UIView) {
            if found != nil { return }
            if NSStringFromClass(type(of: view)).contains("LargeTitle") {
                found = view
                return
            }
            view.subviews.forEach(walk)
        }
        walk(bar)
        return found
    }

    private static func largeTitleHeight(in bar: UINavigationBar?) -> (CGFloat, String) {
        guard let bar else { return (52, "default") }
        var found: UIView?
        func walk(_ view: UIView) {
            if found != nil { return }
            let name = NSStringFromClass(type(of: view))
            if name.contains("LargeTitle"), !view.isHidden, view.bounds.height > 20, view.bounds.height < 140 {
                found = view
                return
            }
            view.subviews.forEach(walk)
        }
        walk(bar)
        if let found { return (found.bounds.height, NSStringFromClass(type(of: found))) }
        return (52, "default")
    }

    private func verifyMirror() {
        guard largeTitle, collapseRange > 0, settled, let controller else { return }
        let actual = controller.view.safeAreaInsets.top
        let expected = expandedTop - min(reportedOffset, collapseRange)
        let bar = controller.navigationController?.navigationBar
        let barHeight = bar?.frame.height ?? 0
        var largeTitleState = "-"
        if let large = RaftNativeNavBarHost.largeTitleView(in: bar) {
            largeTitleState = String(format: "h=%.1f alpha=%.2f ty=%.1f", large.frame.height, large.alpha, large.transform.ty)
        }
        if abs(reportedOffset - lastLoggedOffset) >= 6 || (reportedOffset == 0 && lastLoggedOffset != 0) {
            lastLoggedOffset = reportedOffset
            RaftNativeNavProtoDemo.marker(
                String(format: "RAFT_PROTO_MIRROR offset=%.1f expectedTop=%.1f safeTop=%.1f mirrorY=%.1f barH=%.1f largeTitle=",
                       reportedOffset, expected, actual, mirror?.contentOffset.y ?? 0, barHeight) + largeTitleState
            )
        }
        // Does UIKit follow the mirror continuously? Checked mid-collapse: the bar (or the safe
        // area) must have shrunk by part of the way. Three misses: inline title instead.
        if reportedOffset >= collapseRange * 0.4, reportedOffset <= collapseRange * 0.9, metricsSource != "failed" {
            let shrunk = (expandedBarHeight - barHeight) + (expandedTop - actual)
            if shrunk >= collapseRange * 0.15 {
                followedChecks += 1
                notFollowedChecks = 0
            } else {
                notFollowedChecks += 1
                if notFollowedChecks >= 3, followedChecks == 0 {
                    RaftNativeNavProtoDemo.marker("RAFT_PROTO_WARN mirror_not_tracked_midway offset=\(reportedOffset)")
                    fallBackToInline()
                    return
                }
            }
        }
        if reportedOffset >= collapseRange + 4 {
            if (expandedTop - actual) + (expandedBarHeight - barHeight) < 0.5 {
                // UIKit did not follow the mirror at all.
                stuckReports += 1
                if stuckReports >= 20 { fallBackToInline() }
            } else {
                stuckReports = 0
                // Fully collapsed now: the bar's real collapse range.
                let real = expandedTop - actual
                if actual < expandedTop - 0.5, abs(real - collapseRange) > 0.5 {
                    RaftNativeNavProtoDemo.marker("RAFT_PROTO_LARGE_TITLE refine range=\(collapseRange)->\(real)")
                    collapseRange = real
                    metricsSource = "observed"
                    bridge.setLargeTitleMetrics(expandedTop: Double(expandedTop), collapseRange: Double(real))
                }
            }
        }
    }

    /// The mirror did not move the bar: inline title, the page follows the live safe area again.
    private func fallBackToInline() {
        RaftNativeNavProtoDemo.marker("RAFT_PROTO_WARN mirror_not_followed fallback=inline")
        metricsSource = "failed"
        largeTitle = false
        collapseRange = 0
        bridge.setLargeTitleMetrics(expandedTop: 0, collapseRange: 0)
        owner?.navigationItem.largeTitleDisplayMode = .never
        controller?.navigationItem.largeTitleDisplayMode = .never
        applyHead()
    }

    /// Capture script: scrolls the page's primary list like a finger would.
    @discardableResult
    func scriptedScroll(dy: CGFloat) -> Bool {
        bridge.scriptedScroll(dy: Double(dy))
    }

    func scriptedScrollEnd() {
        bridge.scriptedScrollEnd()
    }
}

/// The hidden scroll view UIKit's large title tracks. It is never touched; while the page's
/// Compose list is being dragged / flung it reports itself as tracking and dragging, as a real
/// scroll view under a finger would (UIKit tracks a dragged content scroll view interactively).
final class RaftScrollMirror: UIScrollView {
    var simulatedDragging = false
    override var isTracking: Bool { simulatedDragging || super.isTracking }
    override var isDragging: Bool { simulatedDragging || super.isDragging }
}

/// The bar's type: the Compose head's tokens (shared RaftNativeNavBarTypography: `text-headline`
/// Space Grotesk Bold 17 for the title, `text-caption` for the line under it) instead of the
/// system's 17pt semibold (artin, task #98: the title read too small).
enum RaftNativeNavBarType {
    private static let styledBars = NSHashTable<UINavigationBar>.weakObjects()

    static func font(_ spec: RaftNativeNavBarFont, size: CGFloat? = nil, fallbackWeight: UIFont.Weight) -> UIFont {
        let pointSize = size ?? CGFloat(spec.size)
        if let name = spec.fontName, let font = UIFont(name: name, size: pointSize) {
            return font
        }
        return .systemFont(ofSize: pointSize, weight: fallbackWeight)
    }

    static var title: RaftNativeNavBarFont { RaftNativeNavBarTypography.shared.title() }
    static var subtitle: RaftNativeNavBarFont { RaftNativeNavBarTypography.shared.subtitle() }
    /// A bar button's plain count (the member count): `text-mono-meta`, Space Mono Bold.
    static var count: RaftNativeNavBarFont { RaftNativeNavBarTypography.shared.barCount() }

    static var titleFont: UIFont { font(title, fallbackWeight: .bold) }
    static var subtitleFont: UIFont { font(subtitle, fallbackWeight: .medium) }

    /// The title attributes of [bar]'s appearances (inline, large, iOS 26 subtitle), once per bar.
    /// Copies of the bar's own appearances, so its background (the iOS 26 glass) stays the system's.
    static func style(_ bar: UINavigationBar) {
        guard !styledBars.contains(bar) else { return }
        styledBars.add(bar)
        let titleSpec = title
        var titleAttributes: [NSAttributedString.Key: Any] = [.font: font(titleSpec, fallbackWeight: .bold)]
        if titleSpec.kern != 0 { titleAttributes[.kern] = CGFloat(titleSpec.kern) }
        var largeAttributes = titleAttributes
        // A large title keeps UIKit's size (34pt), in the app's face.
        largeAttributes[.font] = font(titleSpec, size: 34, fallbackWeight: .bold)
        let subtitleAttributes: [NSAttributedString.Key: Any] = [.font: subtitleFont]
        func styled(_ appearance: UINavigationBarAppearance) -> UINavigationBarAppearance {
            let copy = appearance.copy()
            copy.titleTextAttributes = appearance.titleTextAttributes.merging(titleAttributes) { $1 }
            copy.largeTitleTextAttributes = appearance.largeTitleTextAttributes.merging(largeAttributes) { $1 }
            // iOS 26 navigation subtitles; looked up at run time like the item's subtitle.
            if copy.responds(to: NSSelectorFromString("setSubtitleTextAttributes:")) {
                copy.setValue(subtitleAttributes, forKey: "subtitleTextAttributes")
            }
            return copy
        }
        bar.standardAppearance = styled(bar.standardAppearance)
        if let compact = bar.compactAppearance { bar.compactAppearance = styled(compact) }
        if let edge = bar.scrollEdgeAppearance { bar.scrollEdgeAppearance = styled(edge) }
        if let compactEdge = bar.compactScrollEdgeAppearance { bar.compactScrollEdgeAppearance = styled(compactEdge) }
    }
}

/// The conversation's title: channel glyph tile / DM avatar / server tile, title over subtitle,
/// the refresh spinner, a count badge (what the Compose head carried beside its title), and the
/// chevron of a title that opens a menu (Home's server switcher). The channel tile / DM avatar is
/// the app's own drawing when it has arrived ([leadingImage]); until then a stand-in in the same
/// shape (the sticker: 4pt corners, 1.5pt ink edge).
final class RaftNativeNavTitleView: UIStackView {
    private let compact: Bool
    private let titleTap: Bool
    private let subtitleTap: Bool
    private let hasAvatarMenu: Bool
    private let titleText: String
    private let statusText: String?

    /// The subtitle line, when there is one (the host makes it tappable).
    private(set) var subtitleLabel: UILabel?
    /// The title + subtitle stack (used as the tap target when the leading avatar owns a menu).
    private(set) var textStackView: UIStackView?
    private weak var titleLabel: UILabel?
    private weak var statusLabel: UILabel?
    private weak var badgeLabel: UILabel?
    private weak var dynamicLeadingBorderView: UIView?
    private weak var dynamicLeadingAttentionDot: UIView?

    /// The app-drawn tile / avatar's size in points (shared RaftNativeNavBarTitleImageSize).
    static let leadingImagePoints: CGFloat = 28

    /// A captured tile / avatar (non-premultiplied ARGB at the device scale) as a UIImage.
    static func image(from pixels: RaftNativeTabBarAvatar) -> UIImage? {
        let count = Int(pixels.argb.size)
        let argb = (0..<count).map { pixels.argb.get(index: Int32($0)) }
        guard let decoded = RaftIosServerAvatarImage.image(argb: argb, width: Int(pixels.width), height: Int(pixels.height)),
              let cgImage = decoded.cgImage else { return nil }
        let scale = max(1, CGFloat(pixels.width) / leadingImagePoints)
        return UIImage(cgImage: cgImage, scale: scale, orientation: .up)
    }

    init(
        title: String, subtitle: String?, leading: [String: Any]?, leadingImage: UIImage? = nil, badge: String?,
        refreshing: Bool, status: String? = nil, compact: Bool = false, chevron: String? = nil,
        avatarMenu: UIMenu? = nil, avatarAccessibilityLabel: String? = nil,
        titleTap: Bool = false, subtitleTap: Bool = false
    ) {
        self.compact = compact
        self.titleTap = titleTap
        self.subtitleTap = subtitleTap
        self.hasAvatarMenu = avatarMenu != nil
        self.titleText = title
        self.statusText = status.flatMap { $0.isEmpty ? nil : $0 }
        super.init(frame: .zero)
        axis = .horizontal
        alignment = .center
        spacing = 8
        let leadingSize: CGFloat = compact ? 22 : Self.leadingImagePoints
        if let leading, let built = Self.leadingView(leading, image: leadingImage, size: leadingSize) {
            dynamicLeadingBorderView = built.dynamicBorderView
            dynamicLeadingAttentionDot = built.attentionDotView
            let leadingItem: UIView
            if let avatarMenu {
                leadingItem = Self.avatarMenuButton(
                    avatarView: built.view,
                    avatarSize: leadingSize,
                    menu: avatarMenu,
                    accessibilityLabel: avatarAccessibilityLabel
                )
            } else {
                leadingItem = built.view
            }
            leadingItem.setContentCompressionResistancePriority(.required, for: .horizontal)
            leadingItem.setContentHuggingPriority(.required, for: .horizontal)
            addArrangedSubview(leadingItem)
        }
        let text = UIStackView()
        text.axis = .vertical
        text.alignment = .leading
        text.spacing = 0
        text.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        if let statusText {
            let row = UIStackView()
            row.axis = .horizontal
            row.alignment = .center
            row.spacing = 6
            let spinner = UIActivityIndicatorView(style: .medium)
            spinner.color = .secondaryLabel
            spinner.transform = CGAffineTransform(scaleX: 0.72, y: 0.72)
            spinner.setContentCompressionResistancePriority(.required, for: .horizontal)
            spinner.setContentHuggingPriority(.required, for: .horizontal)
            spinner.hidesWhenStopped = false
            if !UIAccessibility.isReduceMotionEnabled {
                spinner.startAnimating()
            }
            let label = UILabel()
            label.textColor = .secondaryLabel
            label.lineBreakMode = .byTruncatingTail
            label.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
            row.addArrangedSubview(spinner)
            row.addArrangedSubview(label)
            text.addArrangedSubview(row)
            statusLabel = label
        } else {
            let label = UILabel()
            label.textColor = .label
            label.lineBreakMode = .byTruncatingTail
            label.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
            text.addArrangedSubview(label)
            titleLabel = label
        }
        if let subtitle, !subtitle.isEmpty {
            let sub = RaftNativeNavHitTargetLabel()
            sub.text = subtitle
            sub.textColor = .secondaryLabel
            sub.lineBreakMode = .byTruncatingTail
            sub.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
            text.addArrangedSubview(sub)
            subtitleLabel = sub
        }
        textStackView = text
        addArrangedSubview(text)
        if let chevron {
            // After the title, as UIKit's own title-menu chevron sits.
            // The design-system chevron (lucide-chevron-down / -up), the SF Symbol only as fallback.
            let up = chevron == "up"
            let image = UIImageView(
                image: RaftNativeNavIcon.image(asset: up ? "lucide-chevron-up" : "lucide-chevron-down", symbol: nil, pointSize: 14)
                    ?? UIImage(systemName: up ? "chevron.up" : "chevron.down", withConfiguration: UIImage.SymbolConfiguration(pointSize: 12, weight: .semibold))
            )
            image.tintColor = .secondaryLabel
            image.setContentCompressionResistancePriority(.required, for: .horizontal)
            image.setContentHuggingPriority(.required, for: .horizontal)
            setCustomSpacing(4, after: text)
            addArrangedSubview(image)
        }
        if let badge, !badge.isEmpty {
            let label = UILabel()
            label.text = " \(badge) "
            label.textColor = .secondaryLabel
            label.layer.borderColor = UIColor.separator.cgColor
            label.layer.borderWidth = 1
            label.layer.cornerRadius = 9
            label.textAlignment = .center
            label.setContentCompressionResistancePriority(.required, for: .horizontal)
            label.setContentHuggingPriority(.required, for: .horizontal)
            label.heightAnchor.constraint(equalToConstant: 18).isActive = true
            label.widthAnchor.constraint(greaterThanOrEqualToConstant: 22).isActive = true
            addArrangedSubview(label)
            badgeLabel = label
        }
        if refreshing && statusText == nil {
            let spinner = UIActivityIndicatorView(style: .medium)
            spinner.transform = CGAffineTransform(scaleX: 0.8, y: 0.8)
            spinner.setContentCompressionResistancePriority(.required, for: .horizontal)
            spinner.setContentHuggingPriority(.required, for: .horizontal)
            spinner.startAnimating()
            addArrangedSubview(spinner)
        }
        applyDynamicTypography()

        let primaryAccessibilityText = [statusText ?? title, badge].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
        let fullAccessibilityLabel = [statusText ?? title, subtitle, badge].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
        let chevronAccessibilityValue = chevron.map { $0 == "up" ? "expanded" : "collapsed" }
        if !hasAvatarMenu && !subtitleTap {
            isAccessibilityElement = true
            accessibilityLabel = fullAccessibilityLabel
            accessibilityTraits = titleTap ? .button : .header
            accessibilityValue = chevronAccessibilityValue
        } else {
            isAccessibilityElement = false
            if subtitleTap {
                if let primaryLabel = statusLabel ?? titleLabel {
                    primaryLabel.isAccessibilityElement = true
                    primaryLabel.accessibilityLabel = primaryAccessibilityText
                    primaryLabel.accessibilityTraits = titleTap ? .button : .header
                    primaryLabel.accessibilityValue = chevronAccessibilityValue
                }
                if let subtitleLabel {
                    subtitleLabel.isAccessibilityElement = true
                    subtitleLabel.accessibilityTraits = .button
                }
            } else {
                text.isAccessibilityElement = true
                text.accessibilityLabel = fullAccessibilityLabel
                text.accessibilityTraits = titleTap ? .button : .header
                text.accessibilityValue = chevronAccessibilityValue
            }
        }
    }

    @available(*, unavailable)
    required init(coder: NSCoder) {
        fatalError("init(coder:) is not supported")
    }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        guard isUserInteractionEnabled || titleTap || subtitleTap || hasAvatarMenu else {
            return super.point(inside: point, with: event)
        }
        return RaftNativeNavBarLayout.expandedHitBounds(bounds, minimumDimension: 44).contains(point)
    }

    override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if traitCollection.hasDifferentColorAppearance(comparedTo: previousTraitCollection) {
            badgeLabel?.layer.borderColor = UIColor.separator.cgColor
            dynamicLeadingBorderView?.layer.borderColor = UIColor.label.cgColor
            dynamicLeadingAttentionDot?.layer.borderColor = UIColor.systemBackground.cgColor
        }
        if traitCollection.preferredContentSizeCategory != previousTraitCollection?.preferredContentSizeCategory {
            applyDynamicTypography()
            if maxWidth < .greatestFiniteMagnitude {
                updateSizeConstraints()
            }
        }
    }

    private func applyDynamicTypography() {
        let titleSpec = RaftNativeNavBarType.title
        let titleBase = RaftNativeNavBarType.font(titleSpec, fallbackWeight: .bold)
        let titleFont = UIFontMetrics(forTextStyle: .headline).scaledFont(
            for: titleBase,
            maximumPointSize: compact ? 18 : 22
        )
        let titleAttributes: [NSAttributedString.Key: Any] = [
            .font: titleFont,
            .kern: CGFloat(titleSpec.kern),
        ]
        if let statusLabel, let statusText {
            statusLabel.attributedText = NSAttributedString(string: statusText, attributes: titleAttributes)
        }
        if let titleLabel {
            titleLabel.attributedText = NSAttributedString(string: titleText, attributes: titleAttributes)
        }
        if let subtitleLabel {
            subtitleLabel.font = UIFontMetrics(forTextStyle: .caption1).scaledFont(
                for: RaftNativeNavBarType.subtitleFont,
                maximumPointSize: compact ? 13 : 16
            )
        }
        if let badgeLabel {
            let badgeBase = RaftNativeNavBarType.font(RaftNativeNavBarType.subtitle, fallbackWeight: .semibold)
            badgeLabel.font = UIFontMetrics(forTextStyle: .caption2).scaledFont(
                for: badgeBase,
                maximumPointSize: compact ? 12 : 14
            )
        }
    }

    private var widthConstraint: NSLayoutConstraint?
    private var heightConstraint: NSLayoutConstraint?

    /// The most it may take in the bar (set by the host); the title truncates inside it. Pinned by
    /// constraints: a bar item wider than its room makes UIKit drop the title and other buttons.
    var maxWidth: CGFloat = .greatestFiniteMagnitude {
        didSet {
            updateSizeConstraints()
        }
    }

    private func updateSizeConstraints() {
        invalidateIntrinsicContentSize()
        let size = intrinsicContentSize
        let targetHeight = min(size.height, compact ? 30 : 40)
        translatesAutoresizingMaskIntoConstraints = false
        widthConstraint?.isActive = false
        heightConstraint?.isActive = false
        widthConstraint = widthAnchor.constraint(equalToConstant: size.width)
        heightConstraint = heightAnchor.constraint(equalToConstant: targetHeight)
        widthConstraint?.isActive = true
        heightConstraint?.isActive = true
        frame.size = CGSize(width: size.width, height: targetHeight)
    }

    /// Its own fitting size up to [maxWidth], so the bar keeps it at the leading edge.
    override var intrinsicContentSize: CGSize {
        // Summed from the arranged views (asking the stack itself would recurse into this).
        let views = arrangedSubviews
        let sizes = views.map { $0.systemLayoutSizeFitting(UIView.layoutFittingCompressedSize) }
        var totalSpacing: CGFloat = 0
        if views.count > 1 {
            for index in 0..<(views.count - 1) {
                let custom = customSpacing(after: views[index])
                totalSpacing += (custom != UIStackView.spacingUseDefault && custom != UIStackView.spacingUseSystem) ? custom : spacing
            }
        }
        let width = sizes.reduce(0) { $0 + $1.width } + totalSpacing
        return CGSize(width: min(ceil(width), maxWidth), height: ceil(sizes.map(\.height).max() ?? 0))
    }

    private static func color(_ argb: Any?, fallback: UIColor) -> UIColor {
        guard var hex = argb as? String else { return fallback }
        hex = hex.trimmingCharacters(in: CharacterSet(charactersIn: "#"))
        guard hex.count == 8, let value = UInt32(hex, radix: 16) else { return fallback }
        return UIColor(
            red: CGFloat((value >> 16) & 0xFF) / 255,
            green: CGFloat((value >> 8) & 0xFF) / 255,
            blue: CGFloat(value & 0xFF) / 255,
            alpha: CGFloat((value >> 24) & 0xFF) / 255
        )
    }

    /// Wraps the B1 agent conversation avatar and up/down chevron into a single native menu button
    /// (`showsMenuAsPrimaryAction = true`) that opens the Lounge / Private chat / View profile UIMenu.
    private static func avatarMenuButton(
        avatarView: UIView,
        avatarSize: CGFloat,
        menu: UIMenu,
        accessibilityLabel: String?
    ) -> UIButton {
        let button = RaftNativeNavBarButton(type: .system)
        button.menu = menu
        button.showsMenuAsPrimaryAction = true
        button.layer.cornerRadius = 6
        button.accessibilityLabel = accessibilityLabel
        button.translatesAutoresizingMaskIntoConstraints = false

        avatarView.isUserInteractionEnabled = false
        let chevronImage = RaftNativeNavIcon.image(asset: "lucide-chevrons-up-down", symbol: nil, pointSize: 12)
            ?? UIImage(systemName: "chevron.up.chevron.down", withConfiguration: UIImage.SymbolConfiguration(pointSize: 11, weight: .semibold))
        let chevronView = UIImageView(image: chevronImage)
        chevronView.tintColor = .secondaryLabel
        chevronView.contentMode = .scaleAspectFit
        chevronView.isUserInteractionEnabled = false
        chevronView.translatesAutoresizingMaskIntoConstraints = false

        let row = UIStackView(arrangedSubviews: [avatarView, chevronView])
        row.axis = .horizontal
        row.alignment = .center
        row.spacing = 4
        row.isUserInteractionEnabled = false
        row.translatesAutoresizingMaskIntoConstraints = false
        button.addSubview(row)

        let chevronSize: CGFloat = 12
        let width = avatarSize + 4 + chevronSize + 6
        let height = avatarSize + 4
        NSLayoutConstraint.activate([
            chevronView.widthAnchor.constraint(equalToConstant: chevronSize),
            chevronView.heightAnchor.constraint(equalToConstant: chevronSize),
            row.leadingAnchor.constraint(equalTo: button.leadingAnchor, constant: 2),
            row.trailingAnchor.constraint(equalTo: button.trailingAnchor, constant: -4),
            row.centerYAnchor.constraint(equalTo: button.centerYAnchor),
            button.widthAnchor.constraint(equalToConstant: width),
            button.heightAnchor.constraint(equalToConstant: height),
        ])
        return button
    }

    private struct BuiltLeadingView {
        let view: UIView
        let dynamicBorderView: UIView?
        let attentionDotView: UIView?
    }

    /// The tile / avatar: the app's drawing ([image]) when it has arrived, else a stand-in in the
    /// Compose head's shape (raft-ui sticker: 4pt corners, 1.5pt ink edge): the channel tile with
    /// its Lucide glyph, or the avatar's fill with the initials the app sent in Space Grotesk (none
    /// for an agent or a person, whose fallback face is the app's to draw: robot / placeholder).
    private static func leadingView(_ leading: [String: Any], image: UIImage?, size: CGFloat) -> BuiltLeadingView? {
        let kind = leading["kind"] as? String
        guard kind == "channel" || kind == "avatar" || kind == "server" || kind == "agent_conversation" else { return nil }
        if let image {
            let view = UIImageView(image: image)
            view.contentMode = .scaleAspectFit
            view.translatesAutoresizingMaskIntoConstraints = false
            NSLayoutConstraint.activate([
                view.widthAnchor.constraint(equalToConstant: size),
                view.heightAnchor.constraint(equalToConstant: size),
            ])
            return BuiltLeadingView(view: view, dynamicBorderView: nil, attentionDotView: nil)
        }
        // Pre-capture stand-in for the native Home title's server tile until Compose's Coil-backed
        // capture arrives (never downloads through URLSession.shared and never flashes the initial
        // letter when a server image URL is configured).
        if kind == "server" { return serverTile(leading, size: size) }
        let hasExplicitInk = (leading["inkArgb"] as? String)?.isEmpty == false
        let ink = color(leading["inkArgb"], fallback: .label)
        let tile = UIView()
        tile.layer.cornerRadius = 4
        tile.layer.borderWidth = 1.5
        tile.layer.borderColor = ink.cgColor
        tile.clipsToBounds = true
        tile.translatesAutoresizingMaskIntoConstraints = false
        var constraints = [
            tile.widthAnchor.constraint(equalToConstant: size),
            tile.heightAnchor.constraint(equalToConstant: size),
        ]
        if kind == "channel" {
            tile.backgroundColor = color(leading["tileArgb"], fallback: .systemYellow)
            let glyphSize = (size / 2).rounded()
            let glyph = UIImageView(image: RaftNativeNavIcon.image(asset: leading["imageAsset"] as? String, symbol: "number", pointSize: glyphSize))
            glyph.tintColor = ink
            glyph.translatesAutoresizingMaskIntoConstraints = false
            tile.addSubview(glyph)
            constraints += [
                glyph.centerXAnchor.constraint(equalTo: tile.centerXAnchor),
                glyph.centerYAnchor.constraint(equalTo: tile.centerYAnchor),
            ]
        } else {
            tile.backgroundColor = color(leading["fillArgb"], fallback: .systemPurple)
            let label = UILabel()
            let words = ((leading["label"] as? String) ?? "").split(separator: " ").prefix(2)
            label.text = words.compactMap { $0.first.map(String.init) }.joined().uppercased()
            label.font = RaftNativeNavBarType.font(RaftNativeNavBarType.title, size: (size * 0.42).rounded(), fallbackWeight: .bold)
            label.textColor = ink
            label.translatesAutoresizingMaskIntoConstraints = false
            tile.addSubview(label)
            constraints += [
                label.centerXAnchor.constraint(equalTo: tile.centerXAnchor),
                label.centerYAnchor.constraint(equalTo: tile.centerYAnchor),
            ]
        }
        NSLayoutConstraint.activate(constraints)
        return BuiltLeadingView(
            view: tile,
            dynamicBorderView: hasExplicitInk ? nil : tile,
            attentionDotView: nil
        )
    }

    private static func serverTile(_ leading: [String: Any], size: CGFloat) -> BuiltLeadingView {
        // raft-ui server avatar stand-in before the Coil-backed RaftNativeNavBarTitleImageCapture
        // bitmap arrives: shows the server initial only when no server image URL is configured,
        // otherwise keeps a neutral ink tile until the cached image lands.
        let showAttention = (leading["attention"] as? Bool) == true
        let container = UIView()
        container.translatesAutoresizingMaskIntoConstraints = false
        let tileSize = showAttention ? max(20, size - 3) : size
        let tile = UIView()
        tile.backgroundColor = color(leading["fillArgb"], fallback: .black)
        tile.layer.cornerRadius = 4
        tile.layer.borderWidth = 1.5
        tile.layer.borderColor = color(leading["fillArgb"], fallback: .black).cgColor
        tile.clipsToBounds = true
        tile.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(tile)
        var constraints: [NSLayoutConstraint] = [
            container.widthAnchor.constraint(equalToConstant: size),
            container.heightAnchor.constraint(equalToConstant: size),
            tile.widthAnchor.constraint(equalToConstant: tileSize),
            tile.heightAnchor.constraint(equalToConstant: tileSize),
        ]
        if showAttention {
            constraints += [
                tile.leadingAnchor.constraint(equalTo: container.leadingAnchor),
                tile.bottomAnchor.constraint(equalTo: container.bottomAnchor),
            ]
        } else {
            constraints += [
                tile.centerXAnchor.constraint(equalTo: container.centerXAnchor),
                tile.centerYAnchor.constraint(equalTo: container.centerYAnchor),
            ]
        }
        let hasImageUrl = ((leading["imageUrl"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false)
        if !hasImageUrl {
            let label = UILabel()
            label.text = String(((leading["label"] as? String) ?? "").trimmingCharacters(in: .whitespaces).prefix(1)).uppercased()
            label.font = .monospacedSystemFont(ofSize: size >= 28 ? 14 : 12, weight: .bold)
            label.textColor = color(leading["inkArgb"], fallback: .systemYellow)
            label.translatesAutoresizingMaskIntoConstraints = false
            tile.addSubview(label)
            constraints += [
                label.centerXAnchor.constraint(equalTo: tile.centerXAnchor),
                label.centerYAnchor.constraint(equalTo: tile.centerYAnchor),
            ]
        }
        var attentionDot: UIView?
        if showAttention {
            let dot = UIView()
            dot.backgroundColor = .systemRed
            dot.layer.cornerRadius = 4
            dot.layer.borderWidth = 1
            dot.layer.borderColor = UIColor.systemBackground.cgColor
            dot.translatesAutoresizingMaskIntoConstraints = false
            container.addSubview(dot)
            constraints += [
                dot.widthAnchor.constraint(equalToConstant: 8),
                dot.heightAnchor.constraint(equalToConstant: 8),
                dot.topAnchor.constraint(equalTo: container.topAnchor),
                dot.trailingAnchor.constraint(equalTo: container.trailingAnchor),
            ]
            attentionDot = dot
        }
        NSLayoutConstraint.activate(constraints)
        return BuiltLeadingView(view: container, dynamicBorderView: nil, attentionDotView: attentionDot)
    }
}

/// DEMO SHELL, not the production one: the real app's tab bar is RaftIosTabBarController over the
/// signed-in app shell page (5 tabs with Search and the server tab), which needs a session and is
/// untouched by the prototype. This login-free stand-in only hosts the fixture pages.
/// The demo's tab root: the Home, Activity, Tasks and More tabs as CMP fixture pages (each
/// publishes its own head: Home the server title menu and the bell). With the prototype off every
/// page draws its own Compose head as today.
final class RaftNativeNavProtoRootController: UITabBarController, UITabBarControllerDelegate {
    private let native: Bool

    init(native: Bool) {
        self.native = native
        super.init(nibName: nil, bundle: nil)
        viewControllers = [
            Self.tab("compose_native_nav_proto_home", "Home", "house"),
            Self.tab("compose_native_nav_proto_activity", "Activity", "waveform.path.ecg.rectangle"),
            Self.tab("compose_native_nav_proto_tasks", "Tasks", "checkmark.square"),
            Self.tab("compose_native_nav_proto_more", "More", "ellipsis.circle"),
        ]
        delegate = self
        // FD's will-appear hook shows / hides the bar by this when the root reappears.
        fd_prefersNavigationBarHidden = !native
        if native {
            navigationItem.title = "Home"
            navigationItem.backButtonDisplayMode = .default
            navigationItem.largeTitleDisplayMode = RaftNativeNavProto.largeTitleMirror ? .always : .never
        }
    }

    private static func tab(_ pageName: String, _ title: String, _ symbol: String) -> UIViewController {
        let page = RaftPageControllerFactory.controller(pageName: pageName, pageData: ["pageName": pageName])
        page.tabBarItem = UITabBarItem(title: title, image: UIImage(systemName: symbol), selectedImage: UIImage(systemName: "\(symbol).fill"))
        return page
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not supported")
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        navigationController?.setNavigationBarHidden(!native, animated: animated)
    }

    func tabBarController(_ tabBarController: UITabBarController, didSelect viewController: UIViewController) {
        // The selected tab's head names the root.
        ((viewController as? RaftPageViewController)?.raftNativeNavBarHost as? RaftNativeNavBarHost)?.reapply()
    }

    /// Demo script: select tab [index] as a tap on the bar would.
    func selectTab(_ index: Int) {
        guard let controllers = viewControllers, index < controllers.count else { return }
        selectedIndex = index
        tabBarController(self, didSelect: controllers[index])
    }
}

/// A pan whose state and translation the demo script sets: handed to UIKit's own interactive pop
/// handler (the private target FDFullscreenPopGesture also forwards to), it drives the same
/// interactive transition a finger swipe from the left edge does, without a finger.
private final class RaftProtoScriptedPan: UIPanGestureRecognizer {
    var scriptedState: UIGestureRecognizer.State = .possible
    var scriptedTranslationX: CGFloat = 0
    var scriptedVelocityX: CGFloat = 0

    override var state: UIGestureRecognizer.State {
        get { scriptedState }
        set { scriptedState = newValue }
    }

    override func translation(in view: UIView?) -> CGPoint { CGPoint(x: scriptedTranslationX, y: 0) }
    override func velocity(in view: UIView?) -> CGPoint { CGPoint(x: scriptedVelocityX, y: 0) }
    override func location(in view: UIView?) -> CGPoint { CGPoint(x: 8 + scriptedTranslationX, y: 420) }
    override func location(ofTouch touchIndex: Int, in view: UIView?) -> CGPoint { location(in: view) }
    override var numberOfTouches: Int { 1 }
}

enum RaftNativeNavProtoDemo {
    static func marker(_ text: String) {
        guard RaftNativeNavProto.demoScene != nil || RaftNativeNavProto.realScene != nil else { return }
        print(text)
        fflush(stdout)
    }

    static func push(_ pageName: String, on nav: UINavigationController, animated: Bool) {
        let page = RaftPageControllerFactory.controller(pageName: pageName, pageData: ["pageName": pageName])
        nav.pushViewController(page, animated: animated)
    }

    static func after(_ seconds: Double, _ work: @escaping () -> Void) {
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: work)
    }

    /// Swipes the top page back with UIKit's interactive pop: to [progress] (0...1) over
    /// [duration] seconds, then finishes (or holds there when [finish] is false).
    static func scriptedSwipeBack(
        _ nav: UINavigationController,
        progress: CGFloat,
        duration: Double,
        finish: Bool,
        completion: @escaping () -> Void = {}
    ) {
        guard let pop = nav.interactivePopGestureRecognizer,
              let targets = pop.value(forKey: "targets") as? [NSObject],
              let target = targets.first?.value(forKey: "target") as? NSObject
        else {
            marker("RAFT_PROTO_WARN scripted_swipe_unavailable")
            completion()
            return
        }
        let handler = NSSelectorFromString("handleNavigationTransition:")
        let pan = RaftProtoScriptedPan(target: nil, action: nil)
        pan.cancelsTouchesInView = false
        nav.view.addGestureRecognizer(pan)
        let width = nav.view.bounds.width
        pan.scriptedState = .began
        target.perform(handler, with: pan)
        let steps = max(1, Int(duration * 60))
        func step(_ index: Int) {
            if index > steps {
                if finish {
                    // Run 41084382910: an `.ended` scripted pan made UIKit cancel the pop (it bounced
                    // back in both modes). The handler's target is the navigation controller's
                    // percent-driven interactive transition: finish it the way a release past the
                    // threshold does.
                    if let interaction = target as? UIPercentDrivenInteractiveTransition {
                        interaction.finish()
                    } else {
                        pan.scriptedState = .ended
                        pan.scriptedVelocityX = 900
                        target.perform(handler, with: pan)
                    }
                    marker("RAFT_PROTO_SWIPE_END finished_via=\(target is UIPercentDrivenInteractiveTransition ? "interaction" : "gesture") class=\(type(of: target))")
                    after(0.8) {
                        nav.view.removeGestureRecognizer(pan)
                        completion()
                    }
                } else {
                    completion()
                }
                return
            }
            let t = CGFloat(index) / CGFloat(steps)
            // ease-out, like a finger slowing down
            let eased = 1 - (1 - t) * (1 - t)
            pan.scriptedTranslationX = width * progress * eased
            pan.scriptedVelocityX = 300
            pan.scriptedState = .changed
            target.perform(handler, with: pan)
            after(1.0 / 60.0) { step(index + 1) }
        }
        after(1.0 / 60.0) { step(1) }
    }

    /// The native-bar host of the page on top (a tab root's selected page).
    static func topHost(_ nav: UINavigationController) -> RaftNativeNavBarHost? {
        var top = nav.topViewController
        if let tabs = top as? UITabBarController { top = tabs.selectedViewController }
        return (top as? RaftPageViewController)?.raftNativeNavBarHost as? RaftNativeNavBarHost
    }

    /// Drags the top page's primary list by [distance] points (positive: the finger moves up)
    /// over [duration] seconds, through the page's nested-scroll chain, then releases it.
    static func scriptedScroll(
        _ nav: UINavigationController,
        distance: CGFloat,
        duration: Double,
        completion: @escaping () -> Void = {}
    ) {
        guard let host = topHost(nav) else {
            marker("RAFT_PROTO_WARN scripted_scroll_unavailable")
            completion()
            return
        }
        let steps = max(1, Int(duration * 60))
        var done: CGFloat = 0
        func step(_ index: Int) {
            if index > steps {
                host.scriptedScrollEnd()
                marker("RAFT_PROTO_SCROLL_END distance=\(distance)")
                after(0.4) { completion() }
                return
            }
            let t = CGFloat(index) / CGFloat(steps)
            // ease in-out, like a finger starting and slowing down
            let eased = t < 0.5 ? 2 * t * t : 1 - pow(-2 * t + 2, 2) / 2
            let target = distance * eased
            if !host.scriptedScroll(dy: target - done) {
                marker("RAFT_PROTO_WARN scripted_scroll_no_list")
                completion()
                return
            }
            done = target
            after(1.0 / 60.0) { step(index + 1) }
        }
        after(1.0 / 60.0) { step(1) }
    }

    private static func root(_ nav: UINavigationController) -> RaftNativeNavProtoRootController? {
        nav.viewControllers.first as? RaftNativeNavProtoRootController
    }

    private static func pop(_ nav: UINavigationController) {
        nav.popViewController(animated: true)
    }

    /// Runs [steps] (delay before each, work) one after the other.
    static func sequence(_ steps: [(Double, () -> Void)], done: @escaping () -> Void = {}) {
        guard let first = steps.first else {
            done()
            return
        }
        after(first.0) {
            first.1()
            sequence(Array(steps.dropFirst()), done: done)
        }
    }

    /// Phase 2 video: the four tabs, a Settings page and back, Saved and back, the conversation,
    /// its members, a swipe back, channel settings and back, an agent profile and back.
    private static func video(_ nav: UINavigationController) {
        sequence([
            (2.5, { root(nav)?.selectTab(1) }),
            (2.2, { root(nav)?.selectTab(2) }),
            (2.2, { root(nav)?.selectTab(3) }),
            (2.2, { push("compose_native_nav_proto_settings_detail", on: nav, animated: true) }),
            (2.5, { pop(nav) }),
            (1.6, { root(nav)?.selectTab(0) }),
            (1.8, { push("compose_native_nav_proto_saved", on: nav, animated: true) }),
            (2.5, { pop(nav) }),
            (1.6, { push("compose_native_nav_proto_thread", on: nav, animated: true) }),
            (3.0, { push("compose_channel_members_parity_visual", on: nav, animated: true) }),
            (2.8, { scriptedSwipeBack(nav, progress: 0.75, duration: 1.1, finish: true) }),
            (2.6, { push("compose_native_nav_proto_channel_settings", on: nav, animated: true) }),
            (2.5, { pop(nav) }),
            (1.6, { pop(nav) }),
            (1.6, { push("compose_native_nav_proto_agent", on: nav, animated: true) }),
            (3.0, { pop(nav) }),
        ]) {
            after(2.0) { marker("RAFT_PROTO_DONE scene=video") }
        }
    }

    static func run(scene: String, nav: UINavigationController) {
        let mode = RaftNativeNavProto.enabled ? "native" : "now"
        marker("RAFT_PROTO_START scene=\(scene) mode=\(mode)")
        func ready(_ seconds: Double) {
            after(seconds) { marker("RAFT_PROTO_READY scene=\(scene)") }
        }
        switch scene {
        case "home":
            ready(4)
        case "activity", "tasks", "more":
            let index = ["activity": 1, "tasks": 2, "more": 3][scene] ?? 0
            after(1.5) { root(nav)?.selectTab(index) }
            ready(5)
        case "settings":
            after(1.5) { root(nav)?.selectTab(3) }
            after(2.5) { push("compose_native_nav_proto_settings_detail", on: nav, animated: false) }
            ready(6)
        case "saved":
            after(1) { push("compose_native_nav_proto_saved", on: nav, animated: false) }
            ready(5)
        case "agent":
            after(1) { push("compose_native_nav_proto_agent", on: nav, animated: false) }
            ready(5)
        case "thread":
            after(1) { push("compose_native_nav_proto_thread", on: nav, animated: false) }
            ready(5)
        case "members":
            // The conversation publishes its title first, so Members' Back can name it.
            after(1) { push("compose_native_nav_proto_thread", on: nav, animated: false) }
            after(3) { push("compose_channel_members_parity_visual", on: nav, animated: true) }
            ready(7)
        case "channelsettings":
            after(1) { push("compose_native_nav_proto_thread", on: nav, animated: false) }
            after(3) { push("compose_native_nav_proto_channel_settings", on: nav, animated: true) }
            ready(7)
        case "midswipe":
            after(1) { push("compose_native_nav_proto_thread", on: nav, animated: false) }
            after(5) {
                scriptedSwipeBack(nav, progress: 0.45, duration: 0.6, finish: false) {
                    after(0.8) { marker("RAFT_PROTO_READY scene=midswipe") }
                }
            }
        case "video":
            video(nav)
        default:
            marker("RAFT_PROTO_WARN unknown_scene=\(scene)")
        }
    }
}

struct RaftNativeNavProtoDemoView: UIViewControllerRepresentable {
    var scene: String

    func makeUIViewController(context: Context) -> UINavigationController {
        let root = RaftNativeNavProtoRootController(native: RaftNativeNavProto.enabled)
        let nav = UINavigationController(rootViewController: root)
        if RaftNativeNavProto.enabled {
            nav.navigationBar.prefersLargeTitles = RaftNativeNavProto.largeTitleMirror
        } else {
            nav.setNavigationBarHidden(true, animated: false)
        }
        RaftNativeNavProtoDemo.run(scene: scene, nav: nav)
        return nav
    }

    func updateUIViewController(_ uiViewController: UINavigationController, context: Context) {}
}

// MARK: - PROTOTYPE: the REAL signed-in app, scripted (capture only)

/// Drives the real app shell (production tab bar, real pages) on the capture's fabricated data
/// (`RAFT_PROTO_FAKE_BACKEND=1`) the way a person would: the head actions run through the page's
/// bar bridge (the same handlers the bar buttons / title menu rows run; with the prototype off
/// the page registers them there without drawing anything), pages open with the pageData the
/// app's own navigation builds, tabs switch through the production tab bar's own selection path.
/// Prints `RAFT_PROTO_SHOT name=<n>` when a frame is ready to capture.
enum RaftNativeNavProtoReal {
    private static var started = false

    static func startIfRequested() {
        guard let scene = RaftNativeNavProto.realScene, !started else { return }
        started = true
        RaftNativeNavProtoDemo.marker("RAFT_PROTO_START scene=\(scene) mode=\(RaftNativeNavProto.enabled ? "native" : "now") real=1")
        waitForShell(attempt: 0)
    }

    /// Shots the workflow has taken (it drops `raft-shot-<name>.done` into the app's tmp dir).
    private static func shotTaken(_ name: String) -> Bool {
        FileManager.default.fileExists(atPath: NSTemporaryDirectory() + "raft-shot-\(name).done")
    }

    private static func shot(_ name: String) {
        RaftNativeNavProtoDemo.marker("RAFT_PROTO_SHOT name=\(name) dir=\(NSTemporaryDirectory())")
    }

    /// Like [RaftNativeNavProtoDemo.sequence], but a step whose delay is negative is a shot: the
    /// script waits (up to 15 s) until the workflow has taken it, so no frame is ever early or late.
    private static func steps(_ list: [(Double, () -> Void)], shots: [Int: String], index: Int = 0, done: @escaping () -> Void) {
        guard index < list.count else {
            done()
            return
        }
        let (delay, work) = list[index]
        RaftNativeNavProtoDemo.after(delay) {
            work()
            if let name = shots[index] {
                waitShot(name, attempt: 0) { steps(list, shots: shots, index: index + 1, done: done) }
            } else {
                steps(list, shots: shots, index: index + 1, done: done)
            }
        }
    }

    private static func waitShot(_ name: String, attempt: Int, then: @escaping () -> Void) {
        if shotTaken(name) || attempt >= 75 {
            if attempt >= 75 { RaftNativeNavProtoDemo.marker("RAFT_PROTO_WARN shot_timeout name=\(name)") }
            RaftNativeNavProtoDemo.after(0.3, then)
            return
        }
        RaftNativeNavProtoDemo.after(0.2) { waitShot(name, attempt: attempt + 1, then: then) }
    }

    private static func findNav(_ controller: UIViewController?) -> UINavigationController? {
        guard let controller else { return nil }
        if let nav = controller as? UINavigationController,
           let root = nav.viewControllers.first as? RaftPageViewController, root.raftIsAppShellPage {
            return nav
        }
        for child in controller.children {
            if let found = findNav(child) { return found }
        }
        return findNav(controller.presentedViewController)
    }

    private static var window: UIWindow? {
        UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first { $0.isKeyWindow } ?? UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows).first
    }

    private static func waitForShell(attempt: Int) {
        if let nav = findNav(window?.rootViewController), RaftIosTabBarController.scriptCurrent != nil {
            RaftNativeNavProtoDemo.marker("RAFT_PROTO_REAL shell_ready attempt=\(attempt)")
            RaftNativeNavProtoDemo.after(6) { run(nav) }
            return
        }
        if attempt > 120 {
            RaftNativeNavProtoDemo.marker("RAFT_PROTO_WARN real_shell_missing")
            RaftNativeNavProtoDemo.marker("RAFT_PROTO_DONE scene=real")
            return
        }
        RaftNativeNavProtoDemo.after(0.5) { waitForShell(attempt: attempt + 1) }
    }

    private static func host(_ controller: UIViewController?) -> RaftNativeNavBarHost? {
        (controller as? RaftPageViewController)?.raftNativeNavBarHost as? RaftNativeNavBarHost
    }

    /// Runs a head action of the page on top (the shell page when nothing is pushed).
    private static func tap(_ nav: UINavigationController, _ id: String) {
        let ok = host(nav.topViewController)?.bridge.actionTapped(id: id) ?? false
        RaftNativeNavProtoDemo.marker("RAFT_PROTO_REAL tap id=\(id) ok=\(ok)")
    }

    private static func open(_ nav: UINavigationController, _ target: String, _ pageName: String) {
        guard let json = RaftCaptureBackend.shared.pageDataJson(target: target),
              let data = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [AnyHashable: Any],
              let top = nav.topViewController
        else {
            RaftNativeNavProtoDemo.marker("RAFT_PROTO_WARN real_open_failed target=\(target)")
            return
        }
        RaftPageRouter().openPage(withName: pageName, pageData: data, controller: top)
    }

    private static func selectTab(_ key: String) {
        let ok = RaftIosTabBarController.scriptCurrent?.scriptSelectTab(key) ?? false
        RaftNativeNavProtoDemo.marker("RAFT_PROTO_REAL tab key=\(key) ok=\(ok)")
    }

    private static func rotate(_ orientation: UIInterfaceOrientationMask) {
        guard #available(iOS 16.0, *), let scene = window?.windowScene else { return }
        scene.requestGeometryUpdate(.iOS(interfaceOrientations: orientation)) { error in
            RaftNativeNavProtoDemo.marker("RAFT_PROTO_WARN rotate_failed \(error.localizedDescription)")
        }
        window?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
    }

    /// Native bar: opens the title menu the way a tap on the title does (if UIKit lets the
    /// script); with the prototype off the Compose server switcher opens instead.
    private static func openServerMenu(_ nav: UINavigationController) {
        guard RaftNativeNavProto.enabled else {
            tap(nav, "server-all")
            return
        }
        var opened = false
        func walk(_ view: UIView) {
            if opened { return }
            if let control = view as? UIControl, control.showsMenuAsPrimaryAction, control.contextMenuInteraction != nil {
                if #available(iOS 17.4, *) {
                    control.performPrimaryAction()
                    opened = true
                    return
                }
            }
            view.subviews.forEach(walk)
        }
        walk(nav.navigationBar)
        RaftNativeNavProtoDemo.marker("RAFT_PROTO_REAL title_menu_opened=\(opened)")
    }

    private static func closeServerMenu(_ nav: UINavigationController) {
        guard RaftNativeNavProto.enabled else { return }
        func walk(_ view: UIView) {
            if let control = view as? UIControl, control.showsMenuAsPrimaryAction {
                control.contextMenuInteraction?.dismissMenu()
            }
            view.subviews.forEach(walk)
        }
        walk(nav.navigationBar)
    }

    private static func run(_ nav: UINavigationController) {
        let pop: () -> Void = { nav.popViewController(animated: true) }
        let list: [(Double, () -> Void)] = [
            (0.0, { shot("home") }),
            (1.5, { openServerMenu(nav) }),
            (1.5, { shot("servermenu") }),
            (1.5, { closeServerMenu(nav); tap(nav, "server:\(RaftCaptureFakeServerIds.bots)") }),
            (3.5, { shot("server2") }),
            (1.5, { tap(nav, "server:\(RaftCaptureFakeServerIds.design)") }),
            (3.5, { tap(nav, "home-bell") }),
            (1.5, { shot("bell") }),
            (1.5, { tap(nav, "home-bell") }),
            (1.5, { open(nav, "thread:ch_capture_design", "compose_thread") }),
            (3.5, { shot("thread") }),
            (1.5, { tap(nav, "members") }),
            (3.0, { shot("members") }),
            (1.5, pop),
            (2.0, { tap(nav, "thread-settings") }),
            (3.0, { shot("channelsettings") }),
            (1.5, pop),
            (2.0, { RaftNativeNavProtoDemo.scriptedSwipeBack(nav, progress: 0.75, duration: 1.1, finish: true) }),
            (2.5, { shot("swipeback") }),
            (1.5, { open(nav, "thread:ch_capture_long", "compose_thread") }),
            (3.5, { shot("longname") }),
            (1.5, { rotate(.landscapeRight) }),
            (3.0, { shot("rotated") }),
            (1.5, { rotate(.portrait) }),
            (3.0, pop),
            (2.0, { open(nav, "drafts", "compose_home_drafts") }),
            (3.0, { shot("drafts") }),
            (1.5, pop),
            (2.0, { open(nav, "settings-account", "compose_settings_account") }),
            (3.0, { shot("settings") }),
            (1.5, pop),
            (2.0, { selectTab("search") }),
            (2.5, { shot("search") }),
            (1.5, { selectTab("home") }),
            (2.5, { shot("homeagain") }),
        ]
        steps(list, shots: [0: "home", 2: "servermenu", 4: "server2", 7: "bell", 10: "thread", 12: "members", 15: "channelsettings", 18: "swipeback", 20: "longname", 22: "rotated", 26: "drafts", 29: "settings", 32: "search", 34: "homeagain"]) {
            RaftNativeNavProtoDemo.after(1.0) { RaftNativeNavProtoDemo.marker("RAFT_PROTO_DONE scene=real") }
        }
    }
}

/// The capture's fabricated server ids (RaftCaptureFakeServer in the fixture build).
enum RaftCaptureFakeServerIds {
    static let design = "srv_capture_design"
    static let bots = "srv_capture_bots"
}
