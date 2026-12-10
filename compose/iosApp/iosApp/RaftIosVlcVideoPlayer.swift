import Foundation
import shared
import UIKit

/// In-app playback of the video containers AVPlayer cannot demux (WebM, MKV, MPEG-TS/PS, FLV)
/// through MobileVLCKit (libVLC, LGPL-2.1-or-later; listed in Settings > About > Open Source
/// Licenses).
///
/// :shared decides which attachments play here (`raftVideoPlaybackEngineFor`, the VLC engine) and
/// hosts `playerView()` like it hosts AVPlayerViewController: this player owns its controls
/// (play/pause, a seek bar with the time, playback speed, full screen, and holding the right half
/// for a temporary 2x). When VLC cannot open a file the player
/// reports `onFailed()` before anything played, and the file page shows its download card with
/// Download and Open in another app instead.
enum RaftIosVlcVideo {
    /// At launch, before the first page (iOSApp.init).
    static func install() {
        RaftIosVlcVideoHost.shared.factory = RaftIosVlcKitPlayerFactory()
    }
}

private final class RaftIosVlcKitPlayerFactory: NSObject, RaftIosVlcVideoPlayerFactory {
    func createPlayer(url: String, labels: RaftIosVlcVideoLabels) -> RaftIosVlcVideoPlayer {
        RaftIosVlcKitPlayer(url: url, labels: labels)
    }
}

/// One player: the libVLC engine (RaftIosVlcEngine.m), its controls, and full screen.
private final class RaftIosVlcKitPlayer: NSObject, RaftIosVlcVideoPlayer {
    /// What Compose hosts. The controls and video (`chrome`) move from it to the full-screen
    /// controller and back; Compose only ever lays out this view.
    private let hostView = UIView()
    private let chrome: RaftIosVlcPlayerChrome
    private let engine: RaftIosVlcEngine?
    private var events: RaftIosVlcVideoEvents?
    private var fullScreenController: RaftIosVlcFullScreenController?
    private var disposed = false
    private var everPlayed = false
    private var readyReported = false
    private var failed = false
    /// The speed picked for this playback (the speed button, or :shared's `applyRate`).
    private var baseRate: Float = 1
    /// True while a long-press on the right half plays faster than `baseRate`.
    private var holdingSpeed = false
    private let labels: RaftIosVlcVideoLabels

    init(url: String, labels: RaftIosVlcVideoLabels) {
        let chrome = RaftIosVlcPlayerChrome(labels: labels)
        self.chrome = chrome
        self.labels = labels
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedUrl: URL?
        if trimmed.hasPrefix("/") {
            resolvedUrl = URL(fileURLWithPath: trimmed)
        } else if let parsed = URL(string: trimmed) {
            resolvedUrl = parsed
        } else if trimmed.lowercased().hasPrefix("file://") {
            resolvedUrl = URL(fileURLWithPath: String(trimmed.dropFirst("file://".count)))
        } else {
            resolvedUrl = nil
        }
        engine = resolvedUrl.map { RaftIosVlcEngine(url: $0, drawable: chrome.videoView) }
        super.init()
        hostView.backgroundColor = .black
        hostView.clipsToBounds = true
        hostView.raftVlcEmbed(chrome)
        chrome.onTogglePlay = { [weak self] in self?.togglePlay() }
        chrome.onSeek = { [weak self] timeMs in self?.seekTo(timeMs: timeMs) }
        chrome.onToggleFullScreen = { [weak self] in self?.toggleFullScreen() }
        chrome.onPickSpeed = { [weak self] rate in self?.pickSpeed(rate) }
        chrome.onHoldSpeed = { [weak self] holding in
            if holding {
                self?.beginHoldSpeed()
            } else {
                self?.endHoldSpeed()
            }
        }
        engine?.onPrepared = { [weak self] opened, durationMs in
            self?.prepared(opened: opened, durationMs: durationMs)
        }
        engine?.onStateChanged = { [weak self] state in self?.stateChanged(state) }
        engine?.onTimeChanged = { [weak self] currentMs, durationMs in
            self?.timeChanged(currentMs: currentMs, durationMs: durationMs)
        }
    }

    // MARK: RaftIosVlcVideoPlayer

    func playerView() -> UIView {
        hostView
    }

    func listen(events: RaftIosVlcVideoEvents?) {
        self.events = events
    }

    func prepare() {
        guard !disposed else { return }
        guard let engine else {
            fail()
            return
        }
        chrome.setBusy(true)
        engine.prepare()
    }

    func play() {
        guard !disposed, !failed || everPlayed, let engine else { return }
        chrome.setFailed(false)
        engine.play()
    }

    func pause() {
        guard !disposed else { return }
        engine?.pause()
    }

    func seekTo(timeMs: Int64) {
        guard !disposed, let engine else { return }
        engine.seek(toMs: timeMs)
        chrome.setTime(currentMs: timeMs, durationMs: engine.durationMs)
    }

    func applyMuted(muted: Bool) {
        engine?.muted = muted
    }

    func applyRate(rate: Float) {
        baseRate = rate > 0 ? rate : 1
        chrome.setSpeed(baseRate)
        cancelHoldSpeed()
        engine?.rate = baseRate
    }

    func dispose() {
        guard !disposed else { return }
        endHoldSpeed()
        disposed = true
        events = nil
        if let controller = fullScreenController {
            fullScreenController = nil
            controller.dismiss(animated: false)
        }
        chrome.stopTimers()
        engine?.shutdown()
    }

    // MARK: Engine reports

    private func prepared(opened: Bool, durationMs: Int64) {
        guard !disposed else { return }
        chrome.setBusy(false)
        guard opened else {
            RaftIosDiagnosticsRecord("warn", "RaftMedia", "vlc_open_failed stage=probe")
            fail()
            return
        }
        chrome.setTime(currentMs: 0, durationMs: durationMs)
        reportReady(durationMs: durationMs)
    }

    private func stateChanged(_ state: RaftIosVlcEngineState) {
        guard !disposed else { return }
        switch state {
        case .opening, .buffering:
            chrome.setBusy(true)
            events?.onBuffering()
        case .playing:
            everPlayed = true
            failed = false
            chrome.setBusy(false)
            chrome.setFailed(false)
            chrome.setPlaying(true)
            reportReady(durationMs: engine?.durationMs ?? 0)
            events?.onPlaying()
        case .paused:
            endHoldSpeed()
            chrome.setBusy(false)
            chrome.setPlaying(false)
            events?.onPaused()
        case .ended:
            endHoldSpeed()
            chrome.setBusy(false)
            chrome.setPlaying(false)
            events?.onEnded()
        case .failed:
            endHoldSpeed()
            RaftIosDiagnosticsRecord("warn", "RaftMedia", "vlc_playback_failed everPlayed=\(everPlayed)")
            fail()
        default:
            break
        }
    }

    private func timeChanged(currentMs: Int64, durationMs: Int64) {
        guard !disposed else { return }
        chrome.setTime(currentMs: currentMs, durationMs: durationMs)
        events?.onTime(currentMs: currentMs, durationMs: durationMs)
    }

    private func reportReady(durationMs: Int64) {
        guard !readyReported else { return }
        readyReported = true
        events?.onReady(durationMs: durationMs)
    }

    private func fail() {
        failed = true
        chrome.setBusy(false)
        chrome.setPlaying(false)
        chrome.setFailed(true)
        events?.onFailed()
    }

    // MARK: Speed

    /// The speed button's pick: holds for this playback and is reported to :shared, which keeps it
    /// across dormant eviction.
    private func pickSpeed(_ rate: Float) {
        guard !disposed, rate > 0 else { return }
        baseRate = rate
        chrome.setSpeed(rate)
        cancelHoldSpeed()
        engine?.rate = rate
        events?.onRateChanged(rate: rate)
    }

    /// A speed picked while holding ends the hold at once (its pill goes away): the pick plays now
    /// and after the finger lifts (`endHoldSpeed` then has nothing to restore).
    private func cancelHoldSpeed() {
        guard holdingSpeed else { return }
        holdingSpeed = false
        chrome.hideSpeedBadge()
    }

    /// Long-press on the right half while playing: 2x (or the picked speed when faster) until the
    /// finger lifts, with a top-centre speed pill, as on Android.
    private func beginHoldSpeed() {
        guard !disposed, !holdingSpeed, let engine, engine.playing else { return }
        holdingSpeed = true
        let target = max(baseRate, labels.longPressRate)
        engine.rate = target
        chrome.showSpeedBadge(badgeText(for: target))
    }

    private func endHoldSpeed() {
        guard holdingSpeed else { return }
        holdingSpeed = false
        chrome.hideSpeedBadge()
        if !disposed {
            engine?.rate = baseRate
        }
    }

    private func badgeText(for rate: Float) -> String {
        for (index, option) in labels.speedRates.enumerated() where abs(option.floatValue - rate) < 0.01 {
            if index < labels.speedBadges.count {
                return labels.speedBadges[index]
            }
        }
        return RaftIosVlcPlayerChrome.speedTitle(rate)
    }

    // MARK: Controls

    private func togglePlay() {
        guard let engine else { return }
        if engine.playing {
            pause()
        } else {
            play()
        }
    }

    private func toggleFullScreen() {
        endHoldSpeed()
        if fullScreenController != nil {
            exitFullScreen()
        } else {
            enterFullScreen()
        }
    }

    private func enterFullScreen() {
        guard !disposed, fullScreenController == nil, let presenter = hostView.window?.rootViewController?.raftVlcTopPresented else {
            return
        }
        let controller = RaftIosVlcFullScreenController()
        controller.modalPresentationStyle = .fullScreen
        controller.loadViewIfNeeded()
        controller.view.raftVlcEmbed(chrome)
        chrome.setFullScreen(true)
        fullScreenController = controller
        events?.onFullscreenChanged(fullscreen: true)
        presenter.present(controller, animated: true)
    }

    private func exitFullScreen() {
        guard let controller = fullScreenController else { return }
        fullScreenController = nil
        chrome.setFullScreen(false)
        controller.dismiss(animated: true) { [weak self] in
            guard let self, !self.disposed else { return }
            self.hostView.raftVlcEmbed(self.chrome)
            self.events?.onFullscreenChanged(fullscreen: false)
        }
    }
}

/// The black full-screen stage the player moves to; it rotates with the device.
private final class RaftIosVlcFullScreenController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
    }

    override var prefersStatusBarHidden: Bool { true }
    override var prefersHomeIndicatorAutoHidden: Bool { true }
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask { .allButUpsideDown }
}

/// The video surface and its controls: a centre play button, a bottom bar (play/pause, time,
/// seek slider, playback speed menu, full screen), a spinner while opening or buffering, and
/// "Playback failed". A tap shows or hides the bar; while playing it hides itself after a few
/// seconds. Holding the right half of a playing video plays faster (see `onHoldSpeed`) and shows
/// a top-centre speed pill.
private final class RaftIosVlcPlayerChrome: UIView {
    /// libVLC draws into this view.
    let videoView = UIView()
    var onTogglePlay: (() -> Void)?
    var onSeek: ((Int64) -> Void)?
    var onToggleFullScreen: (() -> Void)?
    /// The user picked a speed in the speed button's menu.
    var onPickSpeed: ((Float) -> Void)?
    /// A right-half long-press began (true) or ended (false).
    var onHoldSpeed: ((Bool) -> Void)?

    private let labels: RaftIosVlcVideoLabels
    private let bar = UIView()
    private let playButton = UIButton(type: .system)
    private let centerPlayButton = UIButton(type: .system)
    private let currentLabel = UILabel()
    private let durationLabel = UILabel()
    private let slider = UISlider()
    private let fullScreenButton = UIButton(type: .system)
    private let speedButton = UIButton(type: .system)
    private let speedBadge = UIView()
    private let speedBadgeLabel = UILabel()
    private let spinner = UIActivityIndicatorView(style: .large)
    private let failedLabel = UILabel()
    private var playing = false
    private var busy = false
    private var failed = false
    private var fullScreen = false
    private var speed: Float = 1
    private var durationMs: Int64 = 0
    private var controlsVisible = true
    private var hideWork: DispatchWorkItem?
    private var holdRecognizer: UILongPressGestureRecognizer?

    private static let autoHideDelay: TimeInterval = 3
    /// Inline players narrower than this keep the bar to play, time and full screen (as Android).
    private static let speedButtonMinInlineWidth: CGFloat = 280
    private static let longPressZoneStartFraction: CGFloat = 0.5

    init(labels: RaftIosVlcVideoLabels) {
        self.labels = labels
        super.init(frame: .zero)
        backgroundColor = .black
        build()
        setPlaying(false)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not supported")
    }

    // MARK: State

    func setPlaying(_ playing: Bool) {
        self.playing = playing
        let symbol = playing ? "pause.fill" : "play.fill"
        playButton.setImage(UIImage(systemName: symbol), for: .normal)
        playButton.accessibilityLabel = playing ? labels.pauseLabel : labels.playLabel
        updateOverlays()
        if playing {
            scheduleAutoHide()
        } else {
            showControls()
        }
    }

    func setBusy(_ busy: Bool) {
        self.busy = busy
        if busy {
            spinner.startAnimating()
        } else {
            spinner.stopAnimating()
        }
        updateOverlays()
    }

    func setFailed(_ failed: Bool) {
        self.failed = failed
        updateOverlays()
        if failed { showControls() }
    }

    func setTime(currentMs: Int64, durationMs: Int64) {
        if durationMs > 0 { self.durationMs = durationMs }
        let total = self.durationMs
        currentLabel.text = Self.format(ms: currentMs)
        durationLabel.text = Self.format(ms: total)
        slider.isEnabled = total > 0
        if !slider.isTracking, total > 0 {
            slider.value = Float(min(max(Double(currentMs) / Double(total), 0), 1))
        }
    }

    func setFullScreen(_ fullScreen: Bool) {
        self.fullScreen = fullScreen
        let symbol = fullScreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right"
        fullScreenButton.setImage(UIImage(systemName: symbol), for: .normal)
        fullScreenButton.accessibilityLabel = fullScreen ? labels.exitFullScreenLabel : labels.fullScreenLabel
        updateSpeedButtonVisibility()
        showControls()
    }

    /// Shows [speed] on the speed button and checks it in the menu.
    func setSpeed(_ speed: Float) {
        self.speed = speed
        let title = Self.speedTitle(speed)
        speedButton.setTitle(title, for: .normal)
        speedButton.accessibilityLabel = "\(labels.speedLabel): \(title)"
        speedButton.menu = buildSpeedMenu()
    }

    func showSpeedBadge(_ text: String) {
        speedBadgeLabel.text = text
        speedBadge.isHidden = false
    }

    func hideSpeedBadge() {
        speedBadge.isHidden = true
    }

    /// `1x`, `1.25x`, `1.5x`, `2x`, `3x`, `0.5x`: :shared's `raftVideoSpeedLabel` format.
    static func speedTitle(_ rate: Float) -> String {
        let hundredths = Int((max(rate, 0.25) * 100).rounded())
        let whole = hundredths / 100
        let frac = hundredths % 100
        if frac == 0 { return "\(whole)x" }
        if frac % 10 == 0 { return "\(whole).\(frac / 10)x" }
        return String(format: "%ld.%02ldx", whole, frac)
    }

    func stopTimers() {
        hideWork?.cancel()
        hideWork = nil
    }

    // MARK: Layout

    private func build() {
        videoView.backgroundColor = .black
        videoView.isUserInteractionEnabled = false
        raftVlcEmbed(videoView)

        spinner.color = .white
        spinner.hidesWhenStopped = true
        spinner.translatesAutoresizingMaskIntoConstraints = false
        addSubview(spinner)

        let centerConfig = UIImage.SymbolConfiguration(pointSize: 52, weight: .regular)
        centerPlayButton.setImage(UIImage(systemName: "play.circle.fill", withConfiguration: centerConfig), for: .normal)
        centerPlayButton.tintColor = .white
        centerPlayButton.accessibilityLabel = labels.playLabel
        centerPlayButton.translatesAutoresizingMaskIntoConstraints = false
        centerPlayButton.addTarget(self, action: #selector(togglePlayTapped), for: .touchUpInside)
        addSubview(centerPlayButton)

        failedLabel.text = labels.playbackFailedLabel
        failedLabel.textColor = .white
        failedLabel.font = .preferredFont(forTextStyle: .subheadline)
        failedLabel.textAlignment = .center
        failedLabel.numberOfLines = 2
        failedLabel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(failedLabel)

        bar.backgroundColor = UIColor.black.withAlphaComponent(0.6)
        bar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(bar)

        for button in [playButton, fullScreenButton] {
            button.tintColor = .white
            button.translatesAutoresizingMaskIntoConstraints = false
        }
        playButton.addTarget(self, action: #selector(togglePlayTapped), for: .touchUpInside)
        fullScreenButton.addTarget(self, action: #selector(fullScreenTapped), for: .touchUpInside)
        setFullScreen(false)

        speedButton.tintColor = .white
        speedButton.titleLabel?.font = .monospacedDigitSystemFont(ofSize: 13, weight: .semibold)
        speedButton.showsMenuAsPrimaryAction = true
        speedButton.setContentHuggingPriority(.required, for: .horizontal)
        speedButton.setContentCompressionResistancePriority(.required, for: .horizontal)
        speedButton.translatesAutoresizingMaskIntoConstraints = false
        // The menu is open: keep the bar up until a speed is picked.
        speedButton.addTarget(self, action: #selector(speedMenuOpened), for: .menuActionTriggered)
        setSpeed(1)

        speedBadge.backgroundColor = UIColor.black.withAlphaComponent(0.72)
        speedBadge.layer.cornerRadius = 15
        speedBadge.isUserInteractionEnabled = false
        speedBadge.isHidden = true
        speedBadge.translatesAutoresizingMaskIntoConstraints = false
        let badgeIcon = UIImageView(image: UIImage(systemName: "forward.fill"))
        badgeIcon.tintColor = .systemBlue
        badgeIcon.contentMode = .scaleAspectFit
        badgeIcon.translatesAutoresizingMaskIntoConstraints = false
        speedBadgeLabel.textColor = .white
        speedBadgeLabel.font = .monospacedDigitSystemFont(ofSize: 13, weight: .semibold)
        let badgeRow = UIStackView(arrangedSubviews: [badgeIcon, speedBadgeLabel])
        badgeRow.axis = .horizontal
        badgeRow.alignment = .center
        badgeRow.spacing = 6
        badgeRow.translatesAutoresizingMaskIntoConstraints = false
        speedBadge.addSubview(badgeRow)
        addSubview(speedBadge)

        for label in [currentLabel, durationLabel] {
            label.textColor = .white
            label.font = .monospacedDigitSystemFont(ofSize: 12, weight: .semibold)
            label.text = Self.format(ms: 0)
            label.setContentHuggingPriority(.required, for: .horizontal)
            label.setContentCompressionResistancePriority(.required, for: .horizontal)
            label.translatesAutoresizingMaskIntoConstraints = false
        }

        slider.minimumTrackTintColor = .white
        slider.maximumTrackTintColor = UIColor.white.withAlphaComponent(0.3)
        slider.isEnabled = false
        slider.translatesAutoresizingMaskIntoConstraints = false
        slider.addTarget(self, action: #selector(sliderChanged), for: .valueChanged)
        slider.addTarget(self, action: #selector(sliderReleased), for: [.touchUpInside, .touchUpOutside, .touchCancel])

        let row = UIStackView(arrangedSubviews: [playButton, currentLabel, slider, durationLabel, speedButton, fullScreenButton])
        row.axis = .horizontal
        row.alignment = .center
        row.spacing = 8
        row.translatesAutoresizingMaskIntoConstraints = false
        bar.addSubview(row)

        let guide = safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            spinner.centerXAnchor.constraint(equalTo: centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: centerYAnchor),
            centerPlayButton.centerXAnchor.constraint(equalTo: centerXAnchor),
            centerPlayButton.centerYAnchor.constraint(equalTo: centerYAnchor),
            failedLabel.centerXAnchor.constraint(equalTo: centerXAnchor),
            failedLabel.centerYAnchor.constraint(equalTo: centerYAnchor),
            failedLabel.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 16),
            bar.leadingAnchor.constraint(equalTo: leadingAnchor),
            bar.trailingAnchor.constraint(equalTo: trailingAnchor),
            bar.bottomAnchor.constraint(equalTo: bottomAnchor),
            row.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 4),
            row.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -4),
            row.topAnchor.constraint(equalTo: bar.topAnchor),
            row.bottomAnchor.constraint(equalTo: guide.bottomAnchor),
            row.heightAnchor.constraint(equalToConstant: 44),
            playButton.widthAnchor.constraint(equalToConstant: 44),
            playButton.heightAnchor.constraint(equalToConstant: 44),
            fullScreenButton.widthAnchor.constraint(equalToConstant: 44),
            fullScreenButton.heightAnchor.constraint(equalToConstant: 44),
            speedButton.widthAnchor.constraint(greaterThanOrEqualToConstant: 44),
            speedButton.heightAnchor.constraint(equalToConstant: 44),
            speedBadge.centerXAnchor.constraint(equalTo: centerXAnchor),
            speedBadge.topAnchor.constraint(equalTo: guide.topAnchor, constant: 12),
            badgeRow.leadingAnchor.constraint(equalTo: speedBadge.leadingAnchor, constant: 14),
            badgeRow.trailingAnchor.constraint(equalTo: speedBadge.trailingAnchor, constant: -14),
            badgeRow.topAnchor.constraint(equalTo: speedBadge.topAnchor, constant: 7),
            badgeRow.bottomAnchor.constraint(equalTo: speedBadge.bottomAnchor, constant: -7),
            badgeIcon.widthAnchor.constraint(equalToConstant: 14),
            badgeIcon.heightAnchor.constraint(equalToConstant: 12),
        ])

        let tap = UITapGestureRecognizer(target: self, action: #selector(surfaceTapped(_:)))
        tap.cancelsTouchesInView = false
        addGestureRecognizer(tap)

        let hold = UILongPressGestureRecognizer(target: self, action: #selector(surfaceHeld(_:)))
        hold.minimumPressDuration = 0.5
        addGestureRecognizer(hold)
        holdRecognizer = hold
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        updateSpeedButtonVisibility()
    }

    private func updateSpeedButtonVisibility() {
        let hidden = !fullScreen && bounds.width < Self.speedButtonMinInlineWidth
        if speedButton.isHidden != hidden { speedButton.isHidden = hidden }
    }

    private func buildSpeedMenu() -> UIMenu {
        let actions = zip(labels.speedRates, labels.speedRateLabels).map { pair -> UIAction in
            let rate = pair.0.floatValue
            return UIAction(title: pair.1, state: abs(rate - speed) < 0.01 ? .on : .off) { [weak self] _ in
                guard let self else { return }
                self.onPickSpeed?(rate)
                self.showControls()
            }
        }
        return UIMenu(title: labels.speedLabel, children: actions)
    }

    private func updateOverlays() {
        failedLabel.isHidden = !failed
        centerPlayButton.isHidden = playing || busy || failed
    }

    private func showControls() {
        hideWork?.cancel()
        hideWork = nil
        setControlsVisible(true)
        if playing { scheduleAutoHide() }
    }

    private func scheduleAutoHide() {
        hideWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.playing, !self.slider.isTracking else { return }
            self.setControlsVisible(false)
        }
        hideWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.autoHideDelay, execute: work)
    }

    private func setControlsVisible(_ visible: Bool) {
        controlsVisible = visible
        let duration: TimeInterval = UIAccessibility.isReduceMotionEnabled ? 0 : 0.2
        UIView.animate(
            withDuration: duration,
            delay: 0,
            options: [.beginFromCurrentState, .allowUserInteraction]
        ) {
            self.bar.alpha = visible ? 1 : 0
        }
        bar.isUserInteractionEnabled = visible
    }

    // MARK: Actions

    @objc private func togglePlayTapped() {
        onTogglePlay?()
        showControls()
    }

    @objc private func fullScreenTapped() {
        onToggleFullScreen?()
    }

    @objc private func speedMenuOpened() {
        hideWork?.cancel()
        hideWork = nil
    }

    @objc private func surfaceHeld(_ recognizer: UILongPressGestureRecognizer) {
        switch recognizer.state {
        case .began:
            onHoldSpeed?(true)
        case .ended, .cancelled, .failed:
            onHoldSpeed?(false)
        default:
            break
        }
    }

    /// The hold starts only in the right half of a playing video (the same physical zone as Android),
    /// off the bar's controls.
    override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard gestureRecognizer === holdRecognizer else {
            return super.gestureRecognizerShouldBegin(gestureRecognizer)
        }
        guard playing, !failed, bounds.width > 0 else { return false }
        if controlsVisible, bar.bounds.contains(gestureRecognizer.location(in: bar)) { return false }
        return gestureRecognizer.location(in: self).x / bounds.width >= Self.longPressZoneStartFraction
    }

    @objc private func surfaceTapped(_ recognizer: UITapGestureRecognizer) {
        // Taps on the bar's controls are theirs.
        if controlsVisible, bar.bounds.contains(recognizer.location(in: bar)) { return }
        if controlsVisible, playing {
            hideWork?.cancel()
            setControlsVisible(false)
        } else {
            showControls()
        }
    }

    @objc private func sliderChanged() {
        hideWork?.cancel()
        currentLabel.text = Self.format(ms: Int64(Double(slider.value) * Double(durationMs)))
    }

    @objc private func sliderReleased() {
        guard durationMs > 0 else { return }
        onSeek?(Int64(Double(slider.value) * Double(durationMs)))
        if playing { scheduleAutoHide() }
    }

    private static func format(ms: Int64) -> String {
        let totalSeconds = Int(max(ms, 0) / 1000)
        let hours = totalSeconds / 3600
        let minutes = (totalSeconds % 3600) / 60
        let seconds = totalSeconds % 60
        if hours > 0 {
            return String(format: "%ld:%02ld:%02ld", hours, minutes, seconds)
        }
        return String(format: "%ld:%02ld", minutes, seconds)
    }
}

private extension UIView {
    /// Adds (or moves) `child` here, filling this view.
    func raftVlcEmbed(_ child: UIView) {
        child.removeFromSuperview()
        child.translatesAutoresizingMaskIntoConstraints = true
        child.frame = bounds
        child.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(child)
    }
}

private extension UIViewController {
    var raftVlcTopPresented: UIViewController {
        var top = self
        while let presented = top.presentedViewController, !presented.isBeingDismissed {
            top = presented
        }
        return top
    }
}
