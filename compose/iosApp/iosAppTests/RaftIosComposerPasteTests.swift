import UIKit
import XCTest
import shared

/// Paste in the composer's editor with text on the clipboard: the edit menu / keyboard Paste is
/// offered (`canPerformAction(paste:)`) and pastes the text. 1.24.0 build 2 lost both on iPhone
/// (the composer's image paste wiring, #4609/#4619). Runs a real Compose text field in this host
/// app, with the image paste hook RaftIosAppDelegate installed at launch.
///
/// Each step waits for the UI state it acts on (the editor focused, the hook offering Paste, the
/// image delivered), up to `patience`. The only set pauses are lower bounds the host defines: its
/// delayed focus capture (`focusedEditor`) and one image paste per press (`pauseForTheNextPress`).
final class RaftIosComposerPasteTests: XCTestCase {
    private var window: UIWindow?
    private var savedItems: [[String: Any]] = []

    /// How long one step may take on a loaded CI simulator before the case fails. Each wait polls
    /// the state it needs and returns as soon as it holds, so a passing run never waits this out.
    /// UIKit gives no callback for a first responder change, a restarted input session or the
    /// keyboard reconnecting, so the waits poll. Run 44830456744 (2026-11-20, Xcode 27.0): the
    /// simulator's keyboard service dropped its connection during the first cases (`XPC
    /// connection invalidated`, `_UIRemoteKeyboards proxy` errors for about 27 s), a restarted
    /// session took longer than the 5 s it was given, and a ⌘V sent once after a fixed pause found
    /// no target. A refocus (`refocusAfter`) can only take once the keyboard service is back, so a
    /// step has to outlast such an outage (about 27 s there) plus one refocus period and a focus:
    /// 30 s did not leave that room.
    private static let patience: TimeInterval = 45

    /// How long the key probe window may go without a first responder before the probe is asked
    /// for the focus again (`raftComposerPasteProbeRefocus`), and the least time between two such
    /// asks. Runs 46569211300, 46578746898 and 46601639511 (2026-12-01): the editor was the first
    /// responder (`focusedEditor` and the first `pasteReadyEditor` passed), then UIKit resigned it
    /// while the keyboard service's connection dropped (`XPC connection invalidated`,
    /// `_UIRemoteKeyboards proxy` errors) and it never came back for the 30 s waited: Compose still
    /// had the field focused, so nothing asked for the focus again. A user taps the field again;
    /// the probe takes the focus off and gives it back. Longer than a normal focus takes on a slow
    /// runner (the first focus of a run, keyboard included, under 2 s in the passing runs). A first
    /// responder with no input session (its text unreadable) counts as no focus: the editor view
    /// UIKit keeps while the keyboard connection is gone answers nothing.
    private static let refocusAfter: TimeInterval = 3
    private static let refocusEvery: TimeInterval = 4

    /// Times this case asked the probe for the focus again, and the keyboard notifications seen
    /// (for a failure message).
    private var refocuses = 0
    private var keyboardEvents: [String] = []
    private var keyboardObservers: [NSObjectProtocol] = []

    override func setUp() {
        super.setUp()
        savedItems = UIPasteboard.general.items
        refocuses = 0
        keyboardEvents = []
        started = ProcessInfo.processInfo.systemUptime
        // A case starts with no editor left focused by an earlier case or suite (any window).
        Self.allWindows().forEach { $0.endEditing(true) }
        let events: [(Notification.Name, String)] = [
            (UIResponder.keyboardWillShowNotification, "willShow"),
            (UIResponder.keyboardDidShowNotification, "didShow"),
            (UIResponder.keyboardWillHideNotification, "willHide"),
            (UIResponder.keyboardDidHideNotification, "didHide"),
        ]
        keyboardObservers = events.map { name, label in
            NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                guard let self else { return }
                self.keyboardEvents.append(String(format: "%@@%.1f", label, ProcessInfo.processInfo.systemUptime - self.started))
            }
        }
    }

    /// When the case began (uptime), for the times in a failure message.
    private var started: TimeInterval = 0

    override func tearDown() {
        keyboardObservers.forEach { NotificationCenter.default.removeObserver($0) }
        keyboardObservers = []
        if refocuses > 0 { print("RAFT_PASTE_TEST \(name) refocuses=\(refocuses) keyboard=\(keyboardEvents)") }
        if let window {
            window.endEditing(true)
            window.isHidden = true
            window.rootViewController = nil
        }
        window = nil
        UIPasteboard.general.items = savedItems
        super.tearDown()
    }

    /// The composer as shipped: its clipboard and the image paste hook together.
    func testComposerOffersAndPastesText() throws {
        try assertPastesText(composerClipboard: true, reportsFocus: true)
    }

    /// Only an image on the clipboard: the composer still offers Paste (it opens the image editor).
    func testComposerOffersPasteForAnImage() throws {
        let image = UIGraphicsImageRenderer(size: CGSize(width: 4, height: 4)).image { context in
            UIColor.red.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 4, height: 4))
        }
        UIPasteboard.general.items = []
        UIPasteboard.general.image = image
        let editor = try focusedEditor(composerClipboard: true, reportsFocus: true)
        _ = try pasteReadyEditor("Paste offered for an image (\(type(of: editor)))")
    }

    // MARK: The edit menu a long press shows (iOS 16+: UIEditMenuInteraction on CMPEditMenuView)
    //
    // With only images on the clipboard the menu has exactly one Paste, as WeChat / Slack / Messages
    // do: the composer's, in the system Paste's place and with its title. UIKit's own Paste is in
    // the menu it builds every time (its suggested actions), but whether UIKit shows it for
    // images-only varies (on this iPhone simulator not in an empty field, yes with text; on iPad
    // iOS 26.1 yes), so it is replaced, never shown next to ours. Choosing it opens the image in the
    // composer (a host image paste is delivered).

    /// (a) Empty composer, only an image on the clipboard: the menu UIKit gets has the system's
    /// Paste, which UIKit would not show here; exactly one Paste on screen, ours, titled as the
    /// system's, and choosing it opens the image in the composer.
    func testEmptyComposerMenuOffersOnePasteForAnImage() throws {
        try assertMenuPastesImage(initialText: "")
    }

    /// Only PNG bytes on the clipboard (`public.png`, no UIImage), as another app's copy puts
    /// there: ⌘V (the system's `paste:`) reads them and the image goes to the composer.
    func testCommandVPastesPngBytesWithoutAUIImage() throws {
        let png = try XCTUnwrap(Self.redImage().pngData())
        UIPasteboard.general.items = []
        UIPasteboard.general.setData(png, forPasteboardType: "public.png")
        try assertCommandVPastesAnImage()
    }

    private func assertCommandVPastesAnImage() throws {
        XCTAssertTrue(RaftIosComposerImagePasteKt.raftIosClipboardHoldsOnlyImages(), "only images: \(UIPasteboard.general.types)")
        let editor = try focusedEditor(composerClipboard: false, reportsFocus: true)
        _ = try pasteReadyEditor("Paste offered (\(type(of: editor)))")
        // The next paste is its own press (one claim per press).
        pauseForTheNextPress()
        _ = try pasteReadyEditor("⌘V reaches the composer's editor")
        let count = RaftIosComposerPasteProbeKt.raftComposerPasteProbeImagePasteCount()
        XCTAssertTrue(UIApplication.shared.sendAction(Self.paste, to: nil, from: nil, for: nil), "paste: has a target")
        XCTAssertTrue(
            waitFor(seconds: Self.patience) { RaftIosComposerPasteProbeKt.raftComposerPasteProbeImagePasteCount() > count },
            "⌘V: the image went to the composer (images=1, image editor flow)"
        )
    }

    private static let paste = #selector(UIResponderStandardEditActions.paste(_:))
    private static let composerPasteIdentifier = UIAction.Identifier("build.raft.composer.paste")

    /// The title the composer gives its own Paste (RaftIosImagePaste.pasteTitle): UIKit's, else the app's.
    private static var expectedPasteTitle: String {
        let missing = "\u{0}"
        for bundle in [Bundle(for: UIView.self), Bundle(identifier: "com.apple.UIKitCore"), Bundle(identifier: "com.apple.UIKit")] {
            guard let bundle else { continue }
            let title = bundle.localizedString(forKey: "Paste", value: missing, table: nil)
            if title != missing, !title.isEmpty { return title }
        }
        return RaftIosComposerImagePasteKt.raftComposerPasteLabel()
    }

    private func assertMenuPastesImage(
        initialText: String,
        restartInputSession: Bool = false,
        file: StaticString = #filePath,
        line: UInt = #line
    ) throws {
        guard #available(iOS 16.0, *) else { throw XCTSkip("UIEditMenuInteraction is iOS 16+") }
        UIPasteboard.general.items = []
        UIPasteboard.general.image = Self.redImage()
        var editor = try focusedEditor(composerClipboard: false, reportsFocus: true, initialText: initialText)
        if restartInputSession { editor = try restartedEditor(after: editor, text: initialText, file: file, line: line) }
        // With only an image on the clipboard only the host's hook offers Paste: it has the editor,
        // so the menu UIKit asks it for is the composer's.
        _ = try pasteReadyEditor("Paste offered for an image (\(type(of: editor)))", file: file, line: line)
        let shown = try showEditMenu(file: file, line: line)
        let menu = shown.menu
        let pastes = Self.pasteItems(in: menu.children)
        XCTAssertEqual(pastes.count, 1, "one Paste: \(Self.describe(menu))", file: file, line: line)
        let ours = try XCTUnwrap(pastes.first as? UIAction, "the composer's Paste: \(Self.describe(menu))", file: file, line: line)
        XCTAssertEqual(ours.identifier, Self.composerPasteIdentifier, file: file, line: line)
        XCTAssertEqual(ours.title, Self.systemPasteTitle(in: shown.original?.children ?? shown.suggested) ?? Self.expectedPasteTitle,
                       "titled as the system's Paste", file: file, line: line)
        XCTAssertTrue(
            waitFor(seconds: Self.patience) { self.visiblePasteLabels() == [ours.title] },
            "exactly one Paste (\(ours.title)) on screen; visible \(visibleMenuLabels())",
            file: file, line: line
        )
        // Choosing it runs its handler (as UIKit does on a tap).
        let before = RaftIosComposerPasteProbeKt.raftComposerPasteProbeImagePasteCount()
        Self.run(ours)
        XCTAssertTrue(
            waitFor(seconds: Self.patience) { RaftIosComposerPasteProbeKt.raftComposerPasteProbeImagePasteCount() > before },
            "the image went to the composer (image editor flow)",
            file: file, line: line
        )
        XCTAssertEqual(try fieldText(file: file, line: line), initialText, "the field's text unchanged", file: file, line: line)
    }

    private struct ShownMenu {
        let menu: UIMenu
        let suggested: [UIMenuElement]
        let original: UIMenu?
    }

    /// Shows the probe field's menu as CMP does after a long press and returns the menu UIKit got
    /// from the editor (RaftIosImagePaste's hook posts it, with UIKit's suggested actions and
    /// Compose's own menu).
    @available(iOS 16.0, *)
    private func showEditMenu(file: StaticString = #filePath, line: UInt = #line) throws -> ShownMenu {
        var received: ShownMenu?
        let observer = NotificationCenter.default.addObserver(
            forName: Notification.Name("RaftComposerEditMenu"), object: nil, queue: .main
        ) { note in
            guard let menu = note.object as? UIMenu else { return }
            received = ShownMenu(
                menu: menu,
                suggested: note.userInfo?["suggested"] as? [UIMenuElement] ?? [],
                original: note.userInfo?["original"] as? UIMenu
            )
        }
        defer { NotificationCenter.default.removeObserver(observer) }
        XCTAssertTrue(waitFor(seconds: Self.patience) { RaftIosComposerPasteProbeKt.raftComposerPasteProbeShowEditMenu() },
                      "probe laid out", file: file, line: line)
        _ = waitFor(seconds: Self.patience) { received != nil }
        return try XCTUnwrap(received, "UIKit asked the composer editor for its edit menu; \(editorState())", file: file, line: line)
    }

    /// Every Paste in [elements]: the system's (`paste:` command, or an action UIKit identifies as
    /// paste) and the composer's own.
    private static func pasteItems(in elements: [UIMenuElement]) -> [UIMenuElement] {
        elements.flatMap { element -> [UIMenuElement] in
            if let command = element as? UICommand { return command.action == paste ? [command] : [] }
            if let action = element as? UIAction {
                let id = action.identifier.rawValue.lowercased()
                return action.identifier == composerPasteIdentifier || id == "paste" || id.hasSuffix(".paste") ? [action] : []
            }
            if let menu = element as? UIMenu { return pasteItems(in: menu.children) }
            return []
        }
    }

    private static func systemPasteTitle(in elements: [UIMenuElement]) -> String? {
        for element in pasteItems(in: elements) {
            if let command = element as? UICommand, !command.title.isEmpty { return command.title }
            if let action = element as? UIAction, action.identifier != composerPasteIdentifier, !action.title.isEmpty { return action.title }
        }
        return nil
    }

    /// The distinct Paste labels on screen (any label that says paste, in English or the expected title).
    private func visiblePasteLabels() -> Set<String> {
        let expected = Self.expectedPasteTitle
        return Set(visibleMenuLabels().filter { $0 == expected || $0.localizedCaseInsensitiveContains("paste") })
    }

    private static func commands(in elements: [UIMenuElement]) -> [UICommand] {
        elements.flatMap { element -> [UICommand] in
            if let command = element as? UICommand { return [command] }
            if let menu = element as? UIMenu { return commands(in: menu.children) }
            return []
        }
    }

    /// Runs [action]'s handler as a tap does (UIAction has no public perform).
    private static func run(_ action: UIAction) {
        let perform = NSSelectorFromString("performWithSender:target:")
        if action.responds(to: perform) {
            action.perform(perform, with: nil, with: nil)
        } else if let handler = action.value(forKey: "handler") {
            typealias Handler = @convention(block) (UIAction) -> Void
            unsafeBitCast(handler as AnyObject, to: Handler.self)(action)
        } else {
            XCTFail("cannot run \(action.title)")
        }
    }

    private static func titles(in elements: [UIMenuElement]) -> [String] {
        elements.flatMap { element -> [String] in
            if let menu = element as? UIMenu { return titles(in: menu.children) }
            return [element.title]
        }
    }

    private static func actions(in elements: [UIMenuElement]) -> [UIAction] {
        elements.flatMap { element -> [UIAction] in
            if let action = element as? UIAction { return [action] }
            if let menu = element as? UIMenu { return actions(in: menu.children) }
            return []
        }
    }

    private static func describe(_ menu: UIMenu) -> String { describe(menu.children) }

    private static func describe(_ elements: [UIMenuElement]) -> String {
        func walk(_ elements: [UIMenuElement]) -> [String] {
            elements.flatMap { element -> [String] in
                if let command = element as? UICommand { return ["\(command.title)(\(NSStringFromSelector(command.action)))"] }
                if let action = element as? UIAction { return ["\(action.title)[\(action.identifier.rawValue)]"] }
                if let submenu = element as? UIMenu { return walk(submenu.children) }
                return [element.title]
            }
        }
        return walk(elements).joined(separator: ", ")
    }

    /// Labels on screen in every window: the presented edit menu's items among them.
    private func visibleMenuLabels() -> [String] {
        var labels: [String] = []
        func collect(_ object: NSObject, depth: Int) {
            guard depth < 40 else { return }
            if let label = object.accessibilityLabel, !label.isEmpty { labels.append(label) }
            if let text = (object as? UILabel)?.text, !text.isEmpty { labels.append(text) }
            if let button = object as? UIButton, let title = button.configuration?.title ?? button.title(for: .normal) {
                labels.append(title)
            }
            if let view = object as? UIView {
                if view.isHidden || view.alpha < 0.01 { return }
                view.subviews.forEach { collect($0, depth: depth + 1) }
            }
        }
        let windows = Self.allWindows()
        windows.filter { !$0.isHidden }.forEach { collect($0, depth: 0) }
        return labels
    }

    private static func redImage() -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: 4, height: 4)).image { context in
            UIColor.red.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 4, height: 4))
        }
    }

    private func assertPastesText(composerClipboard: Bool, reportsFocus: Bool, file: StaticString = #filePath, line: UInt = #line) throws {
        let text = "raft paste \(Int.random(in: 1000...9999))"
        UIPasteboard.general.items = []
        UIPasteboard.general.string = text
        let editor = try focusedEditor(composerClipboard: composerClipboard, reportsFocus: reportsFocus)
        let target = try pasteReadyEditor(
            "Paste offered with text on the clipboard (\(type(of: editor)))", file: file, line: line
        )
        target.perform(Self.paste, with: nil)
        let window = try XCTUnwrap(self.window, "the probe window", file: file, line: line)
        XCTAssertNotNil(
            awaitEditor(in: window) { self.editorText($0) == text },
            "the clipboard's text pasted; \(editorState())",
            file: file, line: line
        )
    }

    /// Shows the probe in a window of its own and returns its editor once the field has the
    /// focus: the editor view is the key window's first responder with its input session up (it
    /// reads [initialText]).
    private func focusedEditor(composerClipboard: Bool, reportsFocus: Bool, initialText: String = "") throws -> UIResponder {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        let window = scene.map { UIWindow(windowScene: $0) } ?? UIWindow(frame: UIScreen.main.bounds)
        window.frame = UIScreen.main.bounds
        window.windowLevel = .alert + 1
        window.rootViewController = RaftIosComposerPasteProbeKt.raftComposerPasteProbeViewController(
            composerClipboard: composerClipboard,
            reportsFocus: reportsFocus,
            initialText: initialText
        )
        window.makeKeyAndVisible()
        self.window = window
        try awaitShown(window)
        let found = try XCTUnwrap(
            awaitEditor(in: window) { self.editorText($0) == initialText },
            "the probe's text field took the focus; \(editorState())"
        )
        // The host captures the editor at the composer's focus report, on the next turn and 0.3 s
        // later (RaftIosImagePaste). The report comes before the editor takes the focus, so 0.6 s
        // on they have all run: a lower bound, which a slower run only lengthens. The restart cases
        // need it: a capture after their restart would record the new editor itself.
        _ = waitFor(seconds: 0.6) { false }
        return found
    }

    /// Waits until [window] can take the focus at all: its scene in the foreground and active, the
    /// window key (made key again if another window took it) and the probe's view laid out in it.
    /// A text field asks for the focus on its first composition; before this holds UIKit does not
    /// make its editor first responder, and the focus waits would start counting from a window
    /// that is not there yet.
    private func awaitShown(_ window: UIWindow, file: StaticString = #filePath, line: UInt = #line) throws {
        let shown = waitFor(seconds: Self.patience) {
            if window.windowScene.map({ $0.activationState != .foregroundActive }) ?? false { return false }
            if !window.isKeyWindow { window.makeKey() }
            guard window.isKeyWindow, let view = window.rootViewController?.viewIfLoaded else { return false }
            return view.window === window && !view.bounds.isEmpty
        }
        if !shown { XCTFail("the probe window was shown and key; \(editorState())", file: file, line: line) }
    }

    /// Restarts the probe field's input session (its keyboard options change; the focus stays) and
    /// returns the new editor view Compose made for it, once that view is the first responder with
    /// the new session up (it reads [text], the field's text). On a loaded simulator that took
    /// longer than the 5 s once allowed here (run 44830456744), and the case went on with the old
    /// editor. No focus report runs for the new one: the host's captures of the first focus are
    /// past (focusedEditor).
    private func restartedEditor(
        after editor: UIResponder,
        text: String,
        file: StaticString = #filePath,
        line: UInt = #line
    ) throws -> UIResponder {
        let window = try XCTUnwrap(self.window, "the probe window", file: file, line: line)
        RaftIosComposerPasteProbeKt.raftComposerPasteProbeRestartInputSession()
        var restarted: UIResponder?
        let replaced = waitFor(seconds: Self.patience) {
            restarted = Self.firstResponder(in: window)
            guard let found = restarted, found !== editor else { return false }
            return self.editorText(found) == text
        }
        return try XCTUnwrap(
            replaced ? restarted : nil,
            "a new editor view for the restarted session took the focus (still the old one: " +
                "\(Self.firstResponder(in: window) === editor)); \(editorState())",
            file: file, line: line
        )
    }

    /// The probe's editor once the system's `paste:` (⌘V, sent to the first responder) would reach
    /// it: the first responder of the key probe window, offering Paste. Looked up again on each
    /// try, since a restarted session or a reconnecting keyboard brings a new editor view; fails
    /// the case when none is ready within `patience`. Send in the same main-thread turn as this
    /// returns: with no run loop pass in between, the responder chain checked is the one the send
    /// walks.
    private func pasteReadyEditor(_ what: String, file: StaticString = #filePath, line: UInt = #line) throws -> UIResponder {
        let window = try XCTUnwrap(self.window, "the probe window", file: file, line: line)
        let ready = awaitEditor(in: window) { $0.canPerformAction(Self.paste, withSender: nil) }
        return try XCTUnwrap(ready, "\(what); \(editorState())", file: file, line: line)
    }

    /// The first responder of [window] once the window is key and it is an editor that [accepts],
    /// within `patience`; nil when none is. Looked up again on each try. While the window has no
    /// first responder with an input session for `refocusAfter`, the probe is asked for the focus
    /// again (and the window made key if it is not): the editor UIKit resigned under a dropped
    /// keyboard connection does not come back on its own. Only the focus is restored; what
    /// [accepts] checks of a live editor is not, so a case still fails when the editor it gets
    /// does not paste. Returns right after the check that held, with no run loop pass (not an
    /// XCTWaiter: its run loop turns after the predicate holds could change the first responder
    /// before the caller sends `paste:`).
    private func awaitEditor(in window: UIWindow, _ accepts: (UIResponder) -> Bool) -> UIResponder? {
        var ready: UIResponder?
        let now = { ProcessInfo.processInfo.systemUptime }
        var lastFocused = now()
        var lastRefocus = -Double.infinity
        _ = waitFor(seconds: Self.patience) {
            ready = nil
            let editor = window.isKeyWindow ? Self.firstResponder(in: window) : nil
            if let editor, accepts(editor) {
                ready = editor
                return true
            }
            if let editor, self.editorText(editor) != nil {
                lastFocused = now()
            } else if now() - lastFocused >= Self.refocusAfter, now() - lastRefocus >= Self.refocusEvery {
                lastRefocus = now()
                self.refocus(window)
            }
            return false
        }
        return ready
    }

    /// Asks the probe for the focus again: the window made key, the field's focus taken off and
    /// given back (a new input session, and a new focus report the host captures the editor at).
    private func refocus(_ window: UIWindow) {
        refocuses += 1
        print("RAFT_PASTE_TEST \(name) refocus #\(refocuses): \(editorState())")
        if !window.isKeyWindow { window.makeKey() }
        RaftIosComposerPasteProbeKt.raftComposerPasteProbeRefocus()
    }

    /// The host takes one image paste per press: one within 600 ms of the last
    /// (ThreadComposerImagePasteDedupeMs) is dropped. This lets that window pass so the next paste
    /// is a press of its own: a lower bound, which a slower run only lengthens.
    private func pauseForTheNextPress() {
        _ = waitFor(seconds: 1) { false }
    }

    /// The probe field's text as its editor reads it, once there is a live editor to read it from
    /// (the first responder in the probe window, with its input session up).
    private func fieldText(file: StaticString = #filePath, line: UInt = #line) throws -> String {
        let window = try XCTUnwrap(self.window, "the probe window", file: file, line: line)
        let editor = awaitEditor(in: window) { self.editorText($0) != nil }
        return try XCTUnwrap(editor.flatMap { editorText($0) }, "the field's editor, to read its text; \(editorState())", file: file, line: line)
    }

    /// The probe window as a failure message describes it.
    private func editorState() -> String {
        guard let window else { return "no probe window" }
        let editor = Self.firstResponder(in: window)
        let name = editor.map { String(describing: type(of: $0)) } ?? "none"
        let text = editor.flatMap { self.editorText($0) }.map { "\"\($0)\"" } ?? "none (no input session)"
        let windows = Self.allWindows()
        let keyWindow: UIWindow? = windows.first(where: { $0.isKeyWindow })
        let key: String = keyWindow.map { $0 === window ? "probe" : String(describing: type(of: $0)) } ?? "none"
        let responder: UIResponder? = windows.lazy.compactMap { Self.anyFirstResponder(in: $0) }.first
        let anyResponder: String = responder.map { String(describing: type(of: $0)) } ?? "none"
        let elapsed = String(format: "%.1f", ProcessInfo.processInfo.systemUptime - started)
        let composeFocused: Bool = RaftIosComposerPasteProbeKt.raftComposerPasteProbeFieldFocused()
        let inputModes: Int = UITextInputMode.activeInputModes.count
        let chain: String = Self.responderChain(from: responder)
        let scene: String = window.windowScene.map { Self.stateName($0.activationState) } ?? "none"
        let app: String = Self.stateName(UIApplication.shared.applicationState)
        let view: UIView? = window.rootViewController?.viewIfLoaded
        let inWindow: Bool = view?.window === window
        let bounds: String = view.map { NSCoder.string(for: $0.bounds) } ?? "none"
        let otherWindows: String = windows.filter { !$0.isHidden && $0 !== window }
            .map { "\(type(of: $0))@\($0.windowLevel.rawValue)" }.joined(separator: ",")
        let parts: [String] = [
            "key window \(window.isKeyWindow), first responder \(name), its text \(text)",
            "app key window \(key), first responder in any window \(anyResponder), chain \(chain)",
            "scene \(scene), app \(app), probe view in window \(inWindow) bounds \(bounds), other windows [\(otherWindows)]",
            "Compose field focused \(composeFocused), refocuses \(refocuses)",
            "keyboard \(keyboardEvents), input modes \(inputModes), at \(elapsed) s",
        ]
        return parts.joined(separator: "; ")
    }

    /// [responder] and the responders after it (`next`), by class: where a nil-targeted `paste:` goes.
    private static func responderChain(from responder: UIResponder?) -> String {
        var names: [String] = []
        var next = responder
        while let current = next, names.count < 12 {
            names.append(String(describing: type(of: current)))
            next = current.next
        }
        return names.isEmpty ? "none" : names.joined(separator: " > ")
    }

    private static func stateName(_ state: UIScene.ActivationState) -> String {
        switch state {
        case .foregroundActive: return "foregroundActive"
        case .foregroundInactive: return "foregroundInactive"
        case .background: return "background"
        case .unattached: return "unattached"
        @unknown default: return "unknown(\(state.rawValue))"
        }
    }

    private static func stateName(_ state: UIApplication.State) -> String {
        switch state {
        case .active: return "active"
        case .inactive: return "inactive"
        case .background: return "background"
        @unknown default: return "unknown(\(state.rawValue))"
        }
    }

    private static func allWindows() -> [UIWindow] {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
    }

    /// Any first responder under [view], text input or not.
    private static func anyFirstResponder(in view: UIView) -> UIResponder? {
        if view.isFirstResponder { return view }
        for subview in view.subviews {
            if let found = anyFirstResponder(in: subview) { return found }
        }
        return nil
    }

    private static func firstResponder(in view: UIView) -> UIResponder? {
        if view.isFirstResponder, view is UITextInput { return view }
        for subview in view.subviews {
            if let found = firstResponder(in: subview) { return found }
        }
        return nil
    }

    private func editorText(_ editor: UIResponder) -> String? {
        guard let input = editor as? UITextInput,
              let range = input.textRange(from: input.beginningOfDocument, to: input.endOfDocument)
        else { return nil }
        return input.text(in: range)
    }

    /// Polls [condition] on the main run loop every 50 ms until it holds or [seconds] have passed
    /// on the monotonic clock. Returns right after the check that held, with no run loop pass.
    private func waitFor(seconds: TimeInterval, _ condition: () -> Bool) -> Bool {
        let deadline = ProcessInfo.processInfo.systemUptime + seconds
        while ProcessInfo.processInfo.systemUptime < deadline {
            if condition() { return true }
            RunLoop.main.run(until: Date().addingTimeInterval(0.05))
        }
        return condition()
    }
}

