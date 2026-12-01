import XCTest
import UIKit

final class RaftIosToastOverlayTests: XCTestCase {
    func testPassThroughWindowOnlyCapturesHitsInsideToastRectWhileVisible() {
        let window = RaftIosToastOverlayWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        let rootVC = UIViewController()
        rootVC.view.frame = window.bounds
        let contentView = UIView(frame: window.bounds)
        rootVC.view.addSubview(contentView)
        window.rootViewController = rootVC
        window.layoutIfNeeded()

        XCTAssertTrue(window.isHidden, "overlay window starts hidden when idle")
        XCTAssertEqual(window.backgroundColor, .clear)
        XCTAssertFalse(window.isOpaque)
        XCTAssertEqual(window.windowLevel.rawValue, UIWindow.Level.normal.rawValue + 1)

        // Hidden window passes every touch through even if a rect is set.
        window.toastHitRect = CGRect(x: 16, y: 740, width: 358, height: 56)
        XCTAssertNil(window.hitTest(CGPoint(x: 100, y: 760), with: nil))

        // Visible window with nil or empty rect passes every touch through.
        window.isHidden = false
        window.toastHitRect = nil
        XCTAssertNil(window.hitTest(CGPoint(x: 100, y: 760), with: nil))
        window.toastHitRect = .zero
        XCTAssertNil(window.hitTest(CGPoint(x: 100, y: 760), with: nil))

        // Visible window with active toast rect passes touches outside through and captures inside.
        window.toastHitRect = CGRect(x: 16, y: 740, width: 358, height: 56)
        XCTAssertNil(window.hitTest(CGPoint(x: 100, y: 300), with: nil))
        XCTAssertNil(window.hitTest(CGPoint(x: 10, y: 760), with: nil))
        XCTAssertNotNil(window.hitTest(CGPoint(x: 100, y: 760), with: nil))

        // Clearing rect returns immediately to pass-through.
        window.toastHitRect = nil
        XCTAssertNil(window.hitTest(CGPoint(x: 100, y: 760), with: nil))
    }

    func testControllerDefersHideUntilClearFrameAndRejectsStaleBounds() {
        let window = RaftIosToastOverlayWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        var nextFrameHides: [() -> Void] = []
        var fallbackHides: [() -> Void] = []
        let controller = RaftIosToastOverlayWindowController(
            overlayWindow: window,
            scheduleNextFrameHide: { nextFrameHides.append($0) },
            scheduleFallbackHide: { fallbackHides.append($0) }
        )

        // Bounds arriving while hidden / empty must be ignored.
        controller.handleBoundsChanged(hasBounds: true, leftPt: 16, topPt: 740, rightPt: 374, bottomPt: 796)
        XCTAssertNil(window.toastHitRect)
        XCTAssertTrue(window.isHidden)

        // Showing a toast unhides immediately and accepts non-empty bounds.
        controller.handleVisibilityChanged(
            hasToasts: true,
            sceneBounds: CGRect(x: 0, y: 0, width: 390, height: 844),
            userInterfaceStyle: .dark
        )
        XCTAssertFalse(window.isHidden)
        XCTAssertEqual(window.overrideUserInterfaceStyle, .dark)
        controller.handleBoundsChanged(hasBounds: true, leftPt: 16, topPt: 740, rightPt: 374, bottomPt: 796)
        XCTAssertEqual(window.toastHitRect, CGRect(x: 16, y: 740, width: 358, height: 56))

        // Hiding clears hit rect immediately (instant pass-through) but keeps window unhidden
        // until Compose emits its empty clear-frame bounds callback.
        controller.handleVisibilityChanged(
            hasToasts: false,
            sceneBounds: CGRect(x: 0, y: 0, width: 390, height: 844),
            userInterfaceStyle: .dark
        )
        XCTAssertNil(window.toastHitRect, "touches must pass through immediately when toast list empties")
        XCTAssertFalse(window.isHidden, "window waits for Compose clear frame before hiding")
        XCTAssertEqual(fallbackHides.count, 1)

        // Late stale non-empty bounds arriving after hasToasts=false must be rejected.
        controller.handleBoundsChanged(hasBounds: true, leftPt: 16, topPt: 740, rightPt: 374, bottomPt: 796)
        XCTAssertNil(window.toastHitRect)

        // Empty clear-frame bounds schedules the next-frame hide.
        controller.handleBoundsChanged(hasBounds: false, leftPt: 0, topPt: 0, rightPt: 0, bottomPt: 0)
        XCTAssertEqual(nextFrameHides.count, 1)
        XCTAssertFalse(window.isHidden)
        nextFrameHides.removeFirst()()
        XCTAssertTrue(window.isHidden)

        // A new toast arriving before a pending hide runs cancels the stale hide closure.
        controller.handleVisibilityChanged(hasToasts: true, sceneBounds: nil, userInterfaceStyle: .light)
        controller.handleVisibilityChanged(hasToasts: false, sceneBounds: nil, userInterfaceStyle: .light)
        controller.handleBoundsChanged(hasBounds: false, leftPt: 0, topPt: 0, rightPt: 0, bottomPt: 0)
        XCTAssertEqual(nextFrameHides.count, 1)
        controller.handleVisibilityChanged(hasToasts: true, sceneBounds: nil, userInterfaceStyle: .light)
        nextFrameHides.removeFirst()()
        XCTAssertFalse(window.isHidden, "stale hide closure must not hide a newly shown toast")
        for fallback in fallbackHides {
            fallback()
        }
        XCTAssertFalse(window.isHidden, "stale fallback hide closure must not hide a newly shown toast")
    }

    func testAppearanceWindowPolicySkipsSystemOverlayWindowsAndKeepsToastWindowClear() {
        final class FakeRemoteKeyboardWindow: UIWindow {}
        final class FakeTextEffectsWindow: UIWindow {}

        let appWindow = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        appWindow.windowLevel = .normal
        let toastWindow = RaftIosToastOverlayWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        let keyboardWindow = FakeRemoteKeyboardWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        keyboardWindow.windowLevel = UIWindow.Level(rawValue: 10_000_001)
        keyboardWindow.backgroundColor = nil
        let textEffectsWindow = FakeTextEffectsWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        textEffectsWindow.windowLevel = .normal
        textEffectsWindow.backgroundColor = .clear

        let darkCanvas = UIColor(red: 21.0 / 255.0, green: 31.0 / 255.0, blue: 39.0 / 255.0, alpha: 1.0)
        let lightCanvas = UIColor.white
        let windows: [UIWindow] = [appWindow, toastWindow, keyboardWindow, textEffectsWindow]

        RaftIosAppearanceWindowPolicy.applyAppearance(style: .dark, canvas: darkCanvas, to: windows)
        XCTAssertEqual(appWindow.overrideUserInterfaceStyle, .dark)
        XCTAssertEqual(appWindow.backgroundColor, darkCanvas)
        XCTAssertEqual(toastWindow.overrideUserInterfaceStyle, .dark)
        XCTAssertEqual(toastWindow.backgroundColor, .clear, "toast overlay window must stay transparent")
        XCTAssertEqual(keyboardWindow.overrideUserInterfaceStyle, .unspecified, "system keyboard window must not be mutated")
        XCTAssertNil(keyboardWindow.backgroundColor, "system keyboard window must never receive an opaque canvas")
        XCTAssertEqual(textEffectsWindow.overrideUserInterfaceStyle, .unspecified, "system overlay subclass must not be mutated")
        XCTAssertEqual(textEffectsWindow.backgroundColor, .clear, "system overlay subclass must stay transparent")

        RaftIosAppearanceWindowPolicy.applyAppearance(style: .unspecified, canvas: lightCanvas, to: windows)
        XCTAssertEqual(appWindow.overrideUserInterfaceStyle, .unspecified)
        XCTAssertEqual(appWindow.backgroundColor, lightCanvas)
        XCTAssertEqual(toastWindow.overrideUserInterfaceStyle, .unspecified)
        XCTAssertEqual(toastWindow.backgroundColor, .clear)
        XCTAssertNil(keyboardWindow.backgroundColor)
        XCTAssertEqual(textEffectsWindow.backgroundColor, .clear)
    }

    func testAppearanceCanvasFollowsTheTraitItIsDrawnIn() {
        // Under System on a light-mode iPad the window / page containers must not keep a dark
        // canvas (resume after UIKit's background snapshot pass flipped the trait): the canvas
        // resolves from the trait at draw time, and an explicit choice's window override wins.
        let lightCanvas = UIColor(red: 1.0, green: 250.0 / 255.0, blue: 239.0 / 255.0, alpha: 1.0)
        let darkCanvas = UIColor(red: 21.0 / 255.0, green: 31.0 / 255.0, blue: 39.0 / 255.0, alpha: 1.0)
        var appDark = false
        let canvas = RaftIosAppearanceWindowPolicy.traitResolvedCanvas(
            light: { lightCanvas },
            dark: { darkCanvas },
            unspecifiedIsDark: { appDark }
        )
        XCTAssertEqual(canvas.resolvedColor(with: UITraitCollection(userInterfaceStyle: .light)), lightCanvas)
        XCTAssertEqual(canvas.resolvedColor(with: UITraitCollection(userInterfaceStyle: .dark)), darkCanvas)

        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        window.windowLevel = .normal
        // The window keeps the trait-resolved colour itself, not one mode's snapshot of it.
        RaftIosAppearanceWindowPolicy.applyAppearance(style: .unspecified, canvas: canvas, to: [window])
        XCTAssertEqual(window.backgroundColor?.resolvedColor(with: UITraitCollection(userInterfaceStyle: .light)), lightCanvas)
        XCTAssertEqual(window.backgroundColor?.resolvedColor(with: UITraitCollection(userInterfaceStyle: .dark)), darkCanvas)
        XCTAssertEqual(canvas.resolvedColor(with: UITraitCollection(userInterfaceStyle: .unspecified)), lightCanvas)
        appDark = true
        XCTAssertEqual(canvas.resolvedColor(with: UITraitCollection(userInterfaceStyle: .unspecified)), darkCanvas)
        XCTAssertEqual(canvas.resolvedColor(with: UITraitCollection(userInterfaceStyle: .light)), lightCanvas)
    }
}
