import AVKit
import Foundation
import shared

/// AVPlayerViewController's playback speed menu (iOS 16+), inline and in full screen, with the speeds
/// :shared offers on every platform (0.5x to 3x, `RaftVideoPlaybackSpeedOptions`). Set here rather
/// than in Kotlin so the iOS 16 `AVPlaybackSpeed` class stays behind `#available` and the app still
/// launches on iOS 15, where the system player has no speed menu.
enum RaftIosVideoSpeed {
    /// At launch, before the first page (iOSApp.init).
    static func install() {
        RaftIosAvPlayerSpeedMenuHost.shared.menu = RaftIosAvPlayerSpeedMenuInstaller()
    }
}

private final class RaftIosAvPlayerSpeedMenuInstaller: NSObject, RaftIosAvPlayerSpeedMenu {
    func install(controller: AVPlayerViewController, rates: [KotlinFloat], labels: [String]) {
        guard #available(iOS 16.0, *) else { return }
        let speeds = zip(rates, labels).map { pair in
            AVPlaybackSpeed(rate: pair.0.floatValue, localizedName: pair.1)
        }
        if !speeds.isEmpty {
            controller.speeds = speeds
        }
    }
}
