import AVFAudio
import AVFoundation
import AudioToolbox
import Foundation
import shared

/// Pure audio math & configuration helpers for iOS composer voice dictation (`#wg-mobile-sync:#334`, `dm:@artin:#177`).
///
/// Mirrors shared Kotlin `VoiceDictationV2AudioMath.kt` for un-AGC'd `.record` + `.measurement`
/// capture: raw PCM16 bytes forwarded to ASR are NEVER altered, while visual halo levels use an
/// un-AGC'd noise floor (`0.0045`, ~ -47 dBFS) and adaptive ceiling (`0.045...0.25`, starting at `0.055`).
enum RaftIosVoiceDictationPolicy {
    static let sampleRateHz: Int = 16_000
    static let chunkDurationMs: Int = 100
    static let chunkByteSize: Int = sampleRateHz * 2 * chunkDurationMs / 1_000
    static let rmsNoiseFloor: Float = 0.0045
    static let rmsCeilingMin: Float = 0.045
    static let rmsCeilingInitial: Float = 0.055
    static let rmsCeilingMax: Float = 0.25
    static let rmsCeiling: Float = rmsCeilingInitial
    static let rmsExponent: Double = 0.60
    static let attackMs: Double = 50.0
    static let releaseMs: Double = 220.0
    static let peakAttackMs: Double = 150.0
    static let peakDecayMs: Double = 3_000.0
    static let silenceSnapEpsilon: Float = 0.005
    static let captureProfileRawToken: String = "raw"
    static let captureProfileVoiceProcessingToken: String = "voice_processing"
    /// Max consecutive `AVAudioEngineConfigurationChange` restart attempts without intervening PCM
    /// before gracefully stopping with `route_change` (`#wg-live:#95`).
    static let maxConsecutiveRouteRestartsWithoutAudio: Int = 1

    /// Resolves `AVAudioSession` category, mode, and options for a requested capture profile token
    /// (`"voice_processing"` vs `"raw"` / unknown).
    ///
    /// `.voiceChat` enables iOS on-device voice processing and requires `.playAndRecord`; `"raw"`
    /// and any unknown token keep the un-AGC'd `.record` + `.measurement` path unchanged.
    static func audioSessionConfiguration(
        for captureProfile: String
    ) -> (category: AVAudioSession.Category, mode: AVAudioSession.Mode, options: AVAudioSession.CategoryOptions) {
        if captureProfile == captureProfileVoiceProcessingToken {
            return (
                category: .playAndRecord,
                mode: .voiceChat,
                options: [.allowBluetooth, .allowBluetoothA2DP, .defaultToSpeaker]
            )
        }
        return (
            category: .record,
            mode: .measurement,
            options: []
        )
    }

    /// Computes raw normalized RMS in `0...1` for signed 16-bit little-endian mono PCM bytes.
    static func computePcm16RawRms(data: Data) -> Float {
        let sampleCount = data.count / MemoryLayout<Int16>.size
        guard sampleCount > 0 else { return 0 }
        let sumSquares: Double = data.withUnsafeBytes { rawBuffer in
            guard rawBuffer.count >= sampleCount * 2 else { return 0 }
            var total: Double = 0
            for index in 0..<sampleCount {
                let offset = index * 2
                let lo = UInt16(rawBuffer[offset])
                let hi = UInt16(rawBuffer[offset + 1])
                let sample = Int16(bitPattern: (hi << 8) | lo)
                let normalized = Double(sample) / 32768.0
                total += normalized * normalized
            }
            return total
        }
        let rms = Float(sqrt(sumSquares / Double(sampleCount)))
        return min(1, max(0, rms))
    }

    /// Maps raw PCM RMS into perceptual visual level (`0...1`) against `[rmsNoiseFloor, ceiling]`.
    static func normalizeRms(_ rawRms: Float, ceiling: Float = rmsCeiling) -> Float {
        guard rawRms.isFinite, rawRms > rmsNoiseFloor else { return 0 }
        let safeCeiling = ceiling.isFinite ? max(rmsCeilingMin, ceiling) : rmsCeiling
        let span = safeCeiling - rmsNoiseFloor
        guard span > 0 else { return 0 }
        let linear = min(1, max(0, (rawRms - rmsNoiseFloor) / span))
        let curved = Float(pow(Double(linear), rmsExponent))
        return min(1, max(0, curved))
    }

    /// Computes calibrated visual audio level (`0...1`) directly from a PCM16 LE mono chunk.
    static func computePcm16AudioLevel(data: Data) -> Float {
        normalizeRms(computePcm16RawRms(data: data))
    }

    /// Asymmetric attack/release smoother (~50 ms attack, ~220 ms release at 100 ms frames).
    static func smoothAudioLevel(previous: Float, target: Float, dtMs: Double = Double(chunkDurationMs)) -> Float {
        let prev = previous.isFinite ? min(1, max(0, previous)) : 0
        let next = target.isFinite ? min(1, max(0, target)) : 0
        let dt = (dtMs.isFinite && dtMs > 0) ? dtMs : Double(chunkDurationMs)
        let tau = next >= prev ? attackMs : releaseMs
        let alpha = 1.0 - exp(-dt / tau)
        let smoothed = prev + (next - prev) * Float(alpha)
        if next == 0 && smoothed < silenceSnapEpsilon {
            return 0
        }
        return min(1, max(0, smoothed))
    }

    /// Splits incoming PCM16 bytes into fixed `chunkSize` frames (and optionally flushes the final
    /// even-byte `< chunkSize` PCM16 tail) while metering visual levels without ever mutating the
    /// raw PCM bytes forwarded to ASR.
    static func drainPcm16Chunks(
        pendingBytes: inout Data,
        appending incoming: Data = Data(),
        meter: inout RaftIosVoiceDictationAudioLevelMeter,
        chunkSize: Int = chunkByteSize,
        includeTail: Bool = false
    ) -> [(Data, Float)] {
        if !incoming.isEmpty {
            pendingBytes.append(incoming)
        }
        let sampleBytes = MemoryLayout<Int16>.size
        let safeChunkSize = max(sampleBytes, chunkSize - (chunkSize % sampleBytes))
        var emitted: [(Data, Float)] = []
        while pendingBytes.count >= safeChunkSize {
            let chunk = Data(pendingBytes.prefix(safeChunkSize))
            pendingBytes.removeFirst(safeChunkSize)
            let level = meter.processPcm16(data: chunk)
            emitted.append((chunk, level))
        }
        if includeTail {
            let evenCount = pendingBytes.count - (pendingBytes.count % sampleBytes)
            if evenCount > 0 {
                let tail = Data(pendingBytes.prefix(evenCount))
                pendingBytes.removeFirst(evenCount)
                let level = meter.processPcm16(data: tail)
                emitted.append((tail, level))
            }
            pendingBytes.removeAll(keepingCapacity: false)
        }
        return emitted
    }

    /// Flushes remaining buffered frames from an `AVAudioConverter` via `.endOfStream` into
    /// little-endian signed 16-bit mono PCM bytes.
    static func drainConverterEndOfStreamPcm16(
        converter: AVAudioConverter,
        targetFormat: AVAudioFormat,
        maxIterations: Int = 16
    ) -> Data {
        let frameCapacity = AVAudioFrameCount(max(64, chunkByteSize / MemoryLayout<Int16>.size))
        guard let outputBuffer = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: frameCapacity) else {
            return Data()
        }
        var drained = Data()
        for _ in 0..<max(1, maxIterations) {
            outputBuffer.frameLength = 0
            var convertError: NSError?
            let status = converter.convert(to: outputBuffer, error: &convertError) { _, outStatus in
                outStatus.pointee = .endOfStream
                return nil
            }
            if status == .error || convertError != nil {
                break
            }
            if outputBuffer.frameLength > 0, let channelData = outputBuffer.int16ChannelData {
                let byteCount = Int(outputBuffer.frameLength) * MemoryLayout<Int16>.size
                if byteCount > 0 {
                    drained.append(Data(bytes: channelData[0], count: byteCount))
                }
            }
            if status == .endOfStream || outputBuffer.frameLength == 0 {
                break
            }
        }
        return drained
    }
}

/// Pure, deterministic stateful audio-level meter for un-AGC'd iOS microphone capture (`dm:@artin:#177`).
/// Mirrors shared Kotlin `DictationAudioLevelMeter` in :dictation-core `DictationAudioMath.kt`.
struct RaftIosVoiceDictationAudioLevelMeter: Sendable {
    private let defaultPeakRms: Float
    private(set) var peakRms: Float
    private(set) var smoothedLevel: Float = 0

    init(initialPeakRms: Float = RaftIosVoiceDictationPolicy.rmsCeilingInitial) {
        let clamped = initialPeakRms.isFinite
            ? min(RaftIosVoiceDictationPolicy.rmsCeilingMax, max(RaftIosVoiceDictationPolicy.rmsCeilingMin, initialPeakRms))
            : RaftIosVoiceDictationPolicy.rmsCeilingInitial
        self.defaultPeakRms = clamped
        self.peakRms = clamped
    }

    mutating func reset() {
        peakRms = defaultPeakRms
        smoothedLevel = 0
    }

    mutating func processPcm16(
        data: Data,
        dtMs: Double = Double(RaftIosVoiceDictationPolicy.chunkDurationMs)
    ) -> Float {
        processRawRms(RaftIosVoiceDictationPolicy.computePcm16RawRms(data: data), dtMs: dtMs)
    }

    mutating func processRawRms(
        _ rawRms: Float,
        dtMs: Double = Double(RaftIosVoiceDictationPolicy.chunkDurationMs)
    ) -> Float {
        let safeRms: Float = (rawRms.isFinite && rawRms > 0) ? min(1, rawRms) : 0
        let dt = (dtMs.isFinite && dtMs > 0) ? dtMs : Double(RaftIosVoiceDictationPolicy.chunkDurationMs)
        let rawTarget: Float
        if safeRms > RaftIosVoiceDictationPolicy.rmsNoiseFloor {
            if safeRms > peakRms {
                let targetPeak = min(safeRms, RaftIosVoiceDictationPolicy.rmsCeilingMax)
                let alpha = 1.0 - exp(-dt / RaftIosVoiceDictationPolicy.peakAttackMs)
                peakRms = Float(Double(peakRms) + Double(targetPeak - peakRms) * alpha)
            } else {
                let alpha = 1.0 - exp(-dt / RaftIosVoiceDictationPolicy.peakDecayMs)
                peakRms = Float(Double(peakRms) + Double(RaftIosVoiceDictationPolicy.rmsCeilingInitial - peakRms) * alpha)
            }
            peakRms = min(RaftIosVoiceDictationPolicy.rmsCeilingMax, max(RaftIosVoiceDictationPolicy.rmsCeilingMin, peakRms))
            rawTarget = RaftIosVoiceDictationPolicy.normalizeRms(safeRms, ceiling: peakRms)
        } else {
            let alpha = 1.0 - exp(-dt / RaftIosVoiceDictationPolicy.peakDecayMs)
            peakRms = min(
                RaftIosVoiceDictationPolicy.rmsCeilingMax,
                max(
                    RaftIosVoiceDictationPolicy.rmsCeilingMin,
                    Float(Double(peakRms) + Double(RaftIosVoiceDictationPolicy.rmsCeilingInitial - peakRms) * alpha)
                )
            )
            rawTarget = 0
        }
        smoothedLevel = RaftIosVoiceDictationPolicy.smoothAudioLevel(
            previous: smoothedLevel,
            target: rawTarget,
            dtMs: dt
        )
        return smoothedLevel
    }
}

/// Internal capture engine seam so `RaftIosVoiceDictationAudioRecorder` runs directly on live
/// `AVAudioEngine` in production and remains deterministically unit-testable in simulator XCTests.
internal protocol RaftIosVoiceDictationCaptureEngine: AnyObject, Sendable {
    /// Notification `object` posted with `.AVAudioEngineConfigurationChange`.
    var configurationChangeObject: AnyObject { get }

    /// Configures converter + tap and starts the engine. Returns `false` when the input format or
    /// converter is unavailable (`DEVICE_UNAVAILABLE` on initial start; triggers `route_change` on restart).
    func start(onPcm16: @escaping @Sendable (Data) -> Void) throws -> Bool

    /// Stops capture and removes the input tap (idempotent). Returns converter EOS tail bytes when `flushTail` is true.
    func stop(flushTail: Bool) -> Data
}

private final class LiveAvAudioEngineCapture: RaftIosVoiceDictationCaptureEngine, @unchecked Sendable {
    private let engine = AVAudioEngine()
    private let converterLock = NSLock()
    private var converter: AVAudioConverter?
    private var targetFormat: AVAudioFormat?
    private var tapInstalled: Bool = false
    private var stopped: Bool = false

    var configurationChangeObject: AnyObject { engine }

    func start(onPcm16: @escaping @Sendable (Data) -> Void) throws -> Bool {
        let inputNode = engine.inputNode
        let inputFormat = inputNode.outputFormat(forBus: 0)
        guard inputFormat.sampleRate > 0,
              inputFormat.channelCount > 0,
              let targetFormat = AVAudioFormat(
                  commonFormat: .pcmFormatInt16,
                  sampleRate: Double(RaftIosVoiceDictationPolicy.sampleRateHz),
                  channels: 1,
                  interleaved: true
              ),
              let converter = AVAudioConverter(from: inputFormat, to: targetFormat) else {
            return false
        }

        converterLock.lock()
        if stopped {
            converterLock.unlock()
            return false
        }
        self.converter = converter
        self.targetFormat = targetFormat
        tapInstalled = true
        converterLock.unlock()

        let tapBufferFrames = AVAudioFrameCount(max(512, Int(inputFormat.sampleRate * 0.1)))
        inputNode.installTap(onBus: 0, bufferSize: tapBufferFrames, format: inputFormat) { [weak self] buffer, _ in
            guard let self else { return }
            self.handleTapBuffer(buffer, onPcm16: onPcm16)
        }

        do {
            engine.prepare()
            try engine.start()
            return true
        } catch {
            _ = stop(flushTail: false)
            throw error
        }
    }

    func stop(flushTail: Bool) -> Data {
        converterLock.lock()
        if stopped {
            converterLock.unlock()
            return Data()
        }
        stopped = true
        let hadTap = tapInstalled
        tapInstalled = false
        converterLock.unlock()

        // Remove tap and stop outside `converterLock` so any in-flight tap callback never deadlocks.
        if hadTap {
            engine.inputNode.removeTap(onBus: 0)
        }
        engine.stop()

        converterLock.lock()
        let eosBytes: Data
        if flushTail, let converter, let targetFormat {
            eosBytes = RaftIosVoiceDictationPolicy.drainConverterEndOfStreamPcm16(
                converter: converter,
                targetFormat: targetFormat
            )
        } else {
            eosBytes = Data()
        }
        converter = nil
        targetFormat = nil
        converterLock.unlock()
        return eosBytes
    }

    private func handleTapBuffer(
        _ buffer: AVAudioPCMBuffer,
        onPcm16: @escaping @Sendable (Data) -> Void
    ) {
        guard buffer.frameLength > 0 else { return }
        var convertedBytes: Data?
        converterLock.lock()
        if !stopped,
           let converter,
           let targetFormat {
            let ratio = targetFormat.sampleRate / max(1.0, buffer.format.sampleRate)
            let estimatedFrames = AVAudioFrameCount(ceil(Double(buffer.frameLength) * ratio)) + 64
            if let outputBuffer = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: max(64, estimatedFrames)) {
                var convertError: NSError?
                var providedInput = false
                let status = converter.convert(to: outputBuffer, error: &convertError) { _, outStatus in
                    if providedInput {
                        outStatus.pointee = .noDataNow
                        return nil
                    }
                    providedInput = true
                    outStatus.pointee = .haveData
                    return buffer
                }
                if status != .error,
                   convertError == nil,
                   outputBuffer.frameLength > 0,
                   let channelData = outputBuffer.int16ChannelData {
                    let byteCount = Int(outputBuffer.frameLength) * MemoryLayout<Int16>.size
                    if byteCount > 0 {
                        convertedBytes = Data(bytes: channelData[0], count: byteCount)
                    }
                }
            }
        }
        converterLock.unlock()

        if let convertedBytes {
            onPcm16(convertedBytes)
        }
    }
}

/// Native iOS `AVAudioEngine` + `AVAudioConverter` 16 kHz PCM16 mono microphone recorder for
/// thin-client v2 composer voice dictation (`#wg-mobile-sync:#334`, `#wg-live:#95`).
///
/// Installed at launch (`iOSApp.init`) via `RaftIosVoiceDictationAudioRecorder.install()`.
final class RaftIosVoiceDictationAudioRecorder: NSObject, RaftIosVoiceDictationNativeRecorder, @unchecked Sendable {
    private final class ActiveCapture: @unchecked Sendable {
        let generation: UInt64
        let listener: RaftIosVoiceDictationRecorderListener
        let captureProfile: String
        /// Serializes `pendingBytes`, `audioLevelMeter`, `audioClosed`, and `discardChunks` between
        /// audio tap callbacks and `teardown(_:flushTail:deactivateSession:)`.
        /// Never nested with `RaftIosVoiceDictationAudioRecorder.lock` and never held across listener callbacks.
        let audioLock = NSLock()
        var startTask: Task<Void, Never>?
        var engine: (any RaftIosVoiceDictationCaptureEngine)?
        var sessionActivated: Bool = false
        var interruptionObserver: (any NSObjectProtocol)?
        var mediaResetObserver: (any NSObjectProtocol)?
        var configObserver: (any NSObjectProtocol)?
        var restartsWithoutAudio: Int = 0
        var startCompleted: Bool = false
        var interruptionInProgress: Bool = false
        var pendingInterruptionReason: String?
        var pendingBytes = Data()
        var audioLevelMeter = RaftIosVoiceDictationAudioLevelMeter()
        var audioClosed: Bool = false
        var discardChunks: Bool = false

        init(generation: UInt64, listener: RaftIosVoiceDictationRecorderListener, captureProfile: String) {
            self.generation = generation
            self.listener = listener
            self.captureProfile = captureProfile
        }
    }

    private static let sharedInstance = RaftIosVoiceDictationAudioRecorder()
    private static let sharedOpusEncoderFactory = RaftIosVoiceDictationOpusEncoderFactory()

    private let lock = NSLock()
    /// Serializes `AVAudioSession.setActive(true/false)`, `.interruptionNotification`, and
    /// `.AVAudioEngineConfigurationChange` engine restarts so audio teardown/restart never runs
    /// synchronously inside CoreAudio's notification callback and rapid stop -> start transitions
    /// stay strictly ordered.
    private let audioSessionQueue = DispatchQueue(
        label: "build.raft.ios.dictation.audio-session",
        qos: .userInitiated
    )
    private let notificationCenter: NotificationCenter
    private let audioSessionNotificationObject: AnyObject?
    private let permissionRequester: @Sendable () async -> Bool
    private let sessionActivator: @Sendable (String) throws -> String
    private let sessionDeactivator: @Sendable () -> Void
    private let engineFactory: @Sendable () -> any RaftIosVoiceDictationCaptureEngine
    private let onBeforeReportStartedForTesting: (@Sendable () -> Void)?

    private var generationCounter: UInt64 = 0
    private var activeCapture: ActiveCapture?
    private var lastActiveCaptureProfile: String?

    override convenience init() {
        self.init(
            notificationCenter: .default,
            audioSessionNotificationObject: AVAudioSession.sharedInstance(),
            permissionRequester: { await RaftIosVoiceDictationAudioRecorder.requestMicrophonePermission() },
            sessionActivator: { captureProfile in
                try RaftIosVoiceDictationAudioRecorder.activateLiveRecordingAudioSession(
                    captureProfile: captureProfile
                )
            },
            sessionDeactivator: {
                try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            },
            engineFactory: { LiveAvAudioEngineCapture() }
        )
    }

    internal init(
        notificationCenter: NotificationCenter,
        audioSessionNotificationObject: AnyObject?,
        permissionRequester: @escaping @Sendable () async -> Bool,
        sessionActivator: @escaping @Sendable (String) throws -> String,
        sessionDeactivator: @escaping @Sendable () -> Void,
        engineFactory: @escaping @Sendable () -> any RaftIosVoiceDictationCaptureEngine,
        onBeforeReportStartedForTesting: (@Sendable () -> Void)? = nil
    ) {
        self.notificationCenter = notificationCenter
        self.audioSessionNotificationObject = audioSessionNotificationObject
        self.permissionRequester = permissionRequester
        self.sessionActivator = sessionActivator
        self.sessionDeactivator = sessionDeactivator
        self.engineFactory = engineFactory
        self.onBeforeReportStartedForTesting = onBeforeReportStartedForTesting
        super.init()
    }

    deinit {
        let previous = detachActiveCapture()
        teardown(previous, flushTail: false, deactivateSession: false)
    }

    static func install() {
        RaftIosVoiceDictationRecorderHost.shared.install(recorder: sharedInstance)
        RaftIosVoiceDictationRecorderHost.shared.installOpusEncoderFactory(factory: sharedOpusEncoderFactory)
    }

    var sampleRateHz: Int32 {
        Int32(RaftIosVoiceDictationPolicy.sampleRateHz)
    }

    func hasMicrophonePermission() -> Bool {
        if #available(iOS 17.0, *) {
            return AVAudioApplication.shared.recordPermission == .granted
        } else {
            return AVAudioSession.sharedInstance().recordPermission == .granted
        }
    }

    func microphonePermissionToken() -> String? {
        if #available(iOS 17.0, *) {
            switch AVAudioApplication.shared.recordPermission {
            case .granted: return "granted"
            case .denied: return "denied"
            case .undetermined: return "undetermined"
            @unknown default: return nil
            }
        } else {
            switch AVAudioSession.sharedInstance().recordPermission {
            case .granted: return "granted"
            case .denied: return "denied"
            case .undetermined: return "undetermined"
            @unknown default: return nil
            }
        }
    }

    func activeCaptureProfileToken() -> String? {
        lock.lock()
        defer { lock.unlock() }
        return lastActiveCaptureProfile
    }

    func startCapture(listener: RaftIosVoiceDictationRecorderListener) {
        startCaptureWithProfile(
            listener: listener,
            captureProfile: RaftIosVoiceDictationPolicy.captureProfileRawToken
        )
    }

    func startCaptureWithProfile(
        listener: RaftIosVoiceDictationRecorderListener,
        captureProfile: String
    ) {
        let previous = detachActiveCapture()
        teardown(previous, flushTail: false, deactivateSession: true)

        let capture: ActiveCapture
        lock.lock()
        generationCounter &+= 1
        lastActiveCaptureProfile = nil
        capture = ActiveCapture(
            generation: generationCounter,
            listener: listener,
            captureProfile: captureProfile
        )
        activeCapture = capture
        lock.unlock()

        let task = Task { [weak self] in
            guard let self else { return }
            await self.runStart(capture: capture)
        }

        lock.lock()
        if activeCapture === capture {
            capture.startTask = task
        } else {
            task.cancel()
        }
        lock.unlock()
    }

    func stopCapture() {
        let previous = detachActiveCapture()
        teardown(previous, flushTail: true, deactivateSession: true)
    }

    /// Synchronizes with `audioSessionQueue` in unit tests so queued notification handlers settle deterministically.
    internal func flushAudioSessionQueueForTesting() {
        audioSessionQueue.sync {}
    }

    private enum StartSessionAndEngineOutcome: Sendable {
        case started
        case sessionUnavailable(String)
        case formatUnavailable
        case failed(String)
        case cancelled
    }

    private func runStart(capture: ActiveCapture) async {
        let granted = await permissionRequester()
        guard isCurrent(capture) else { return }

        if !granted {
            _ = clearIfCurrent(capture)
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.PERMISSION_DENIED,
                detail: nil
            )
            return
        }

        let outcome = await startSessionAndEngine(capture: capture)
        switch outcome {
        case .cancelled:
            return
        case .sessionUnavailable(let detail):
            _ = clearIfCurrent(capture)
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.DEVICE_UNAVAILABLE,
                detail: detail
            )
            return
        case .formatUnavailable:
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.DEVICE_UNAVAILABLE,
                detail: "Audio input format unavailable"
            )
            return
        case .failed(let detail):
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.FAILED,
                detail: detail
            )
            return
        case .started:
            break
        }

        onBeforeReportStartedForTesting?()

        // Even if an OS interruption queued behind `startSessionAndEngine` has already detached
        // `activeCapture` and is running teardown (or finished teardown and recorded
        // `pendingInterruptionReason`) before this Task resumed, keep delivering
        // `onStarted(STARTED)` so Kotlin's `startedDeferred.await()` never wedges.
        let shouldReportStarted: Bool = {
            lock.lock()
            defer { lock.unlock() }
            return activeCapture === capture
                || capture.interruptionInProgress
                || capture.pendingInterruptionReason != nil
        }()
        guard shouldReportStarted else { return }

        capture.listener.onStarted(
            status: RaftIosVoiceDictationStartStatus.shared.STARTED,
            detail: nil
        )

        var deferredInterruptionReason: String?
        lock.lock()
        capture.startCompleted = true
        deferredInterruptionReason = capture.pendingInterruptionReason
        capture.pendingInterruptionReason = nil
        lock.unlock()

        if let deferredInterruptionReason {
            capture.listener.onCaptureInterrupted(reason: deferredInterruptionReason)
        }
    }

    /// Runs audio session activation, observer registration, and `engine.start()` sequentially on
    /// `audioSessionQueue` so any interruption or configuration-change notification arriving during
    /// `engine.start()` queues deterministically behind startup rather than racing or being dropped.
    private func startSessionAndEngine(capture: ActiveCapture) async -> StartSessionAndEngineOutcome {
        let activator = sessionActivator
        let makeEngine = engineFactory
        return await withCheckedContinuation { (continuation: CheckedContinuation<StartSessionAndEngineOutcome, Never>) in
            audioSessionQueue.async { [weak self] in
                guard let self else {
                    continuation.resume(returning: .cancelled)
                    return
                }
                guard self.isCurrent(capture) else {
                    continuation.resume(returning: .cancelled)
                    return
                }

                let activatedProfile: String
                do {
                    activatedProfile = try activator(capture.captureProfile)
                } catch {
                    continuation.resume(returning: .sessionUnavailable(error.localizedDescription))
                    return
                }

                self.lock.lock()
                let stillCurrentAfterSession = self.activeCapture === capture
                if stillCurrentAfterSession {
                    capture.sessionActivated = true
                }
                self.lock.unlock()

                guard stillCurrentAfterSession else {
                    self.scheduleAudioSessionDeactivation(expectedGeneration: capture.generation)
                    continuation.resume(returning: .cancelled)
                    return
                }

                let engine = makeEngine()
                let interruptionObserver = self.addInterruptionObserver(capture: capture)
                let mediaResetObserver = self.addMediaServicesResetObserver(capture: capture)
                let configObserver = self.addConfigChangeObserver(capture: capture, engine: engine)

                // Store only observer tokens before `engine.start()` — never `capture.engine` — so
                // a concurrent `stopCapture()` off `audioSessionQueue` never mutates `AVAudioEngine`
                // while `engine.start()` is running. Notification callbacks queue behind this block
                // on serial `audioSessionQueue` until `capture.engine` is published below.
                var attachedObservers = false
                self.lock.lock()
                if self.activeCapture === capture {
                    capture.interruptionObserver = interruptionObserver
                    capture.mediaResetObserver = mediaResetObserver
                    capture.configObserver = configObserver
                    attachedObservers = true
                }
                self.lock.unlock()

                guard attachedObservers else {
                    self.notificationCenter.removeObserver(interruptionObserver)
                    self.notificationCenter.removeObserver(mediaResetObserver)
                    self.notificationCenter.removeObserver(configObserver)
                    self.teardown(capture, flushTail: false, deactivateSession: true)
                    continuation.resume(returning: .cancelled)
                    return
                }

                let formatAvailable: Bool
                do {
                    formatAvailable = try engine.start { [weak self] pcm16 in
                        self?.handlePcm16FromEngine(pcm16, capture: capture, markAudioReceived: true)
                    }
                } catch {
                    _ = engine.stop(flushTail: false)
                    let detached = self.clearIfCurrent(capture)
                    self.teardown(detached ?? capture, flushTail: false, deactivateSession: true)
                    continuation.resume(returning: .failed(error.localizedDescription))
                    return
                }

                if !formatAvailable {
                    _ = engine.stop(flushTail: false)
                    let detached = self.clearIfCurrent(capture)
                    self.teardown(detached ?? capture, flushTail: false, deactivateSession: true)
                    continuation.resume(returning: .formatUnavailable)
                    return
                }

                var stillCurrentAfterStart = false
                self.lock.lock()
                if self.activeCapture === capture {
                    capture.engine = engine
                    self.lastActiveCaptureProfile = activatedProfile
                    stillCurrentAfterStart = true
                }
                self.lock.unlock()

                guard stillCurrentAfterStart else {
                    _ = engine.stop(flushTail: false)
                    continuation.resume(returning: .cancelled)
                    return
                }

                continuation.resume(returning: .started)
            }
        }
    }

    private func addInterruptionObserver(capture: ActiveCapture) -> any NSObjectProtocol {
        notificationCenter.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: audioSessionNotificationObject,
            queue: nil
        ) { [weak self] notification in
            guard let self,
                  let rawType = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: rawType),
                  type == .began else {
                return
            }
            self.audioSessionQueue.async { [weak self] in
                self?.stopDueToCaptureInterruption(
                    capture: capture,
                    reason: RaftIosVoiceDictationInterruptionReason.shared.INTERRUPTION,
                    deactivateSession: false
                )
            }
        }
    }

    private func addMediaServicesResetObserver(capture: ActiveCapture) -> any NSObjectProtocol {
        notificationCenter.addObserver(
            forName: AVAudioSession.mediaServicesWereResetNotification,
            object: audioSessionNotificationObject,
            queue: nil
        ) { [weak self] _ in
            guard let self else { return }
            self.audioSessionQueue.async { [weak self] in
                self?.stopDueToCaptureInterruption(
                    capture: capture,
                    reason: RaftIosVoiceDictationInterruptionReason.shared.INTERRUPTION,
                    deactivateSession: false
                )
            }
        }
    }

    private func addConfigChangeObserver(
        capture: ActiveCapture,
        engine: any RaftIosVoiceDictationCaptureEngine
    ) -> any NSObjectProtocol {
        notificationCenter.addObserver(
            forName: .AVAudioEngineConfigurationChange,
            object: engine.configurationChangeObject,
            queue: nil
        ) { [weak self] _ in
            guard let self else { return }
            self.handleConfigurationChange(capture: capture, observedEngine: engine)
        }
    }

    private func handleConfigurationChange(
        capture: ActiveCapture,
        observedEngine: any RaftIosVoiceDictationCaptureEngine
    ) {
        // Dispatch off CoreAudio's configuration-change callback queue before stopping/rebuilding
        // AVAudioEngine (Apple docs forbid deallocating/rebuilding synchronously inside the handler).
        audioSessionQueue.async { [weak self] in
            guard let self else { return }
            let restartPlan: (engine: any RaftIosVoiceDictationCaptureEngine, oldObserver: (any NSObjectProtocol)?, exceededCap: Bool)? = {
                self.lock.lock()
                defer { self.lock.unlock() }
                guard self.activeCapture === capture, capture.engine === observedEngine else {
                    return nil
                }
                if capture.restartsWithoutAudio >= RaftIosVoiceDictationPolicy.maxConsecutiveRouteRestartsWithoutAudio {
                    return (observedEngine, capture.configObserver, true)
                }
                capture.restartsWithoutAudio += 1
                let oldObserver = capture.configObserver
                capture.configObserver = nil
                capture.engine = nil
                return (observedEngine, oldObserver, false)
            }()
            guard let restartPlan else { return }

            if restartPlan.exceededCap {
                self.stopDueToCaptureInterruption(
                    capture: capture,
                    reason: RaftIosVoiceDictationInterruptionReason.shared.ROUTE_CHANGE,
                    deactivateSession: true
                )
                return
            }

            if let oldObserver = restartPlan.oldObserver {
                self.notificationCenter.removeObserver(oldObserver)
            }

            // Drain any buffered converter tail from the old engine before replacing it.
            let eosBytes = restartPlan.engine.stop(flushTail: true)
            if !eosBytes.isEmpty {
                self.handlePcm16FromEngine(eosBytes, capture: capture, markAudioReceived: false)
            }
            guard self.isCurrent(capture) else { return }

            let newEngine = self.engineFactory()
            let newObserver = self.addConfigChangeObserver(capture: capture, engine: newEngine)
            var attachedObserver = false
            self.lock.lock()
            if self.activeCapture === capture {
                capture.configObserver = newObserver
                attachedObserver = true
            }
            self.lock.unlock()

            guard attachedObserver else {
                self.notificationCenter.removeObserver(newObserver)
                return
            }

            let restarted: Bool
            do {
                restarted = try newEngine.start { [weak self] pcm16 in
                    self?.handlePcm16FromEngine(pcm16, capture: capture, markAudioReceived: true)
                }
            } catch {
                restarted = false
            }

            if !restarted {
                _ = newEngine.stop(flushTail: false)
                self.stopDueToCaptureInterruption(
                    capture: capture,
                    reason: RaftIosVoiceDictationInterruptionReason.shared.ROUTE_CHANGE,
                    deactivateSession: true
                )
                return
            }

            var stillCurrentAfterRestart = false
            self.lock.lock()
            if self.activeCapture === capture {
                capture.engine = newEngine
                stillCurrentAfterRestart = true
            }
            self.lock.unlock()

            if !stillCurrentAfterRestart {
                _ = newEngine.stop(flushTail: false)
            }
        }
    }

    private func stopDueToCaptureInterruption(
        capture: ActiveCapture,
        reason: String,
        deactivateSession: Bool
    ) {
        // Atomically detach `activeCapture` and mark `interruptionInProgress` under `lock` so
        // `runStart` resuming during `teardown(...)` cannot observe `activeCapture == nil` with
        // `pendingInterruptionReason == nil` and drop both `onStarted` and `onCaptureInterrupted`.
        var detached: ActiveCapture?
        lock.lock()
        if activeCapture === capture {
            activeCapture = nil
            capture.interruptionInProgress = true
            detached = capture
        }
        lock.unlock()
        guard let detached else { return }

        teardown(detached, flushTail: true, deactivateSession: deactivateSession)

        var shouldNotifyNow = false
        lock.lock()
        detached.interruptionInProgress = false
        if detached.startCompleted {
            shouldNotifyNow = true
        } else {
            detached.pendingInterruptionReason = reason
        }
        lock.unlock()

        if shouldNotifyNow {
            detached.listener.onCaptureInterrupted(reason: reason)
        }
    }

    private func handlePcm16FromEngine(
        _ data: Data,
        capture: ActiveCapture,
        markAudioReceived: Bool
    ) {
        guard isCurrent(capture), !data.isEmpty else { return }

        if markAudioReceived {
            lock.lock()
            if activeCapture === capture, capture.restartsWithoutAudio != 0 {
                capture.restartsWithoutAudio = 0
            }
            lock.unlock()
        }

        var chunksToEmit: [(Data, Float)] = []
        capture.audioLock.lock()
        if !capture.audioClosed {
            chunksToEmit = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
                pendingBytes: &capture.pendingBytes,
                appending: data,
                meter: &capture.audioLevelMeter,
                includeTail: false
            )
        }
        capture.audioLock.unlock()

        for (chunk, level) in chunksToEmit {
            capture.audioLock.lock()
            let shouldDiscard = capture.discardChunks
            capture.audioLock.unlock()
            guard !shouldDiscard else { return }
            capture.listener.onPcmChunk(data: chunk, audioLevel: level)
        }
    }

    private func detachActiveCapture() -> ActiveCapture? {
        lock.lock()
        let previous = activeCapture
        activeCapture = nil
        lock.unlock()
        return previous
    }

    private func clearIfCurrent(_ capture: ActiveCapture) -> ActiveCapture? {
        lock.lock()
        defer { lock.unlock() }
        guard activeCapture === capture else { return nil }
        activeCapture = nil
        return capture
    }

    private func isCurrent(_ capture: ActiveCapture) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return activeCapture === capture
    }

    private func teardown(
        _ capture: ActiveCapture?,
        flushTail: Bool,
        deactivateSession: Bool
    ) {
        guard let capture else { return }

        let taskToCancel: Task<Void, Never>?
        let engineToStop: (any RaftIosVoiceDictationCaptureEngine)?
        let observersToRemove: [any NSObjectProtocol]
        let shouldDeactivateSession: Bool
        lock.lock()
        taskToCancel = capture.startTask
        capture.startTask = nil
        engineToStop = capture.engine
        capture.engine = nil
        observersToRemove = [
            capture.interruptionObserver,
            capture.mediaResetObserver,
            capture.configObserver,
        ].compactMap { $0 }
        capture.interruptionObserver = nil
        capture.mediaResetObserver = nil
        capture.configObserver = nil
        shouldDeactivateSession = capture.sessionActivated
        capture.sessionActivated = false
        lock.unlock()

        for observer in observersToRemove {
            notificationCenter.removeObserver(observer)
        }
        taskToCancel?.cancel()
        let eosBytes = engineToStop?.stop(flushTail: flushTail) ?? Data()

        var chunksToEmit: [(Data, Float)] = []
        capture.audioLock.lock()
        if !flushTail {
            capture.discardChunks = true
        }
        if !capture.audioClosed {
            capture.audioClosed = true
            if flushTail {
                chunksToEmit = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
                    pendingBytes: &capture.pendingBytes,
                    appending: eosBytes,
                    meter: &capture.audioLevelMeter,
                    includeTail: true
                )
            } else {
                capture.pendingBytes.removeAll(keepingCapacity: false)
            }
        }
        capture.audioLock.unlock()

        for (chunk, level) in chunksToEmit {
            capture.listener.onPcmChunk(data: chunk, audioLevel: level)
        }

        if shouldDeactivateSession && deactivateSession {
            scheduleAudioSessionDeactivation(expectedGeneration: capture.generation)
        }
    }

    private static func activateLiveRecordingAudioSession(captureProfile: String) throws -> String {
        let audioSession = AVAudioSession.sharedInstance()
        if captureProfile == RaftIosVoiceDictationPolicy.captureProfileVoiceProcessingToken {
            let vpConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(
                for: RaftIosVoiceDictationPolicy.captureProfileVoiceProcessingToken
            )
            do {
                try audioSession.setCategory(vpConfig.category, mode: vpConfig.mode, options: vpConfig.options)
                try audioSession.setActive(true, options: [])
                return RaftIosVoiceDictationPolicy.captureProfileVoiceProcessingToken
            } catch {
                // Fall back to raw (.record + .measurement) when .playAndRecord/.voiceChat fails.
            }
        }
        let rawConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(
            for: RaftIosVoiceDictationPolicy.captureProfileRawToken
        )
        try audioSession.setCategory(rawConfig.category, mode: rawConfig.mode, options: rawConfig.options)
        try audioSession.setActive(true, options: [])
        return RaftIosVoiceDictationPolicy.captureProfileRawToken
    }

    private func scheduleAudioSessionDeactivation(expectedGeneration: UInt64) {
        let deactivator = sessionDeactivator
        audioSessionQueue.async { [weak self] in
            guard let self else { return }
            self.lock.lock()
            let shouldStillDeactivate =
                self.generationCounter == expectedGeneration && self.activeCapture == nil
            self.lock.unlock()
            guard shouldStillDeactivate else { return }
            deactivator()
        }
    }

    private static func requestMicrophonePermission() async -> Bool {
        if #available(iOS 17.0, *) {
            switch AVAudioApplication.shared.recordPermission {
            case .granted:
                return true
            case .denied:
                return false
            case .undetermined:
                return await AVAudioApplication.requestRecordPermission()
            @unknown default:
                return false
            }
        } else {
            let session = AVAudioSession.sharedInstance()
            switch session.recordPermission {
            case .granted:
                return true
            case .denied:
                return false
            case .undetermined:
                return await withCheckedContinuation { continuation in
                    session.requestRecordPermission { granted in
                        continuation.resume(returning: granted)
                    }
                }
            @unknown default:
                return false
            }
        }
    }
}

/// Native iOS Opus encoder (`kAudioFormatOpus` via `AVAudioConverter`) for thin-client v2 composer
/// voice dictation (`dictation_opus_v0`), matching Android's 20 ms / 24 kbps raw RFC 6716 packet
/// stream (`AndroidOpusDictationEncoder`).
final class RaftIosVoiceDictationOpusEncoderFactory: NSObject, RaftIosVoiceDictationNativeOpusEncoderFactory, @unchecked Sendable {
    private static let supportedSampleRatesHz: Set<Int> = [8_000, 12_000, 16_000, 24_000, 48_000]
    private static let targetBitRateBps: Int = 24_000
    private static let frameDurationMs: Int = 20

    func createOpusEncoder(inputSampleRateHz: Int32) -> (any RaftIosVoiceDictationNativeOpusEncoder)? {
        let inputRate = Int(inputSampleRateHz)
        guard Self.supportedSampleRatesHz.contains(inputRate) else { return nil }

        // Prefer matching the input rate (16 kHz) to avoid resampling, with 48 kHz fallback if a
        // device's CoreAudio Opus encoder only accepts 48 kHz.
        var candidateOutputRates: [Int] = [inputRate]
        if inputRate != 48_000 {
            candidateOutputRates.append(48_000)
        }

        let inputFormats: [AVAudioFormat] = [
            AVAudioFormat(
                commonFormat: .pcmFormatInt16,
                sampleRate: Double(inputRate),
                channels: 1,
                interleaved: true
            ),
            AVAudioFormat(
                commonFormat: .pcmFormatFloat32,
                sampleRate: Double(inputRate),
                channels: 1,
                interleaved: false
            ),
        ].compactMap { $0 }

        for outputRate in candidateOutputRates {
            guard let outputFormat = Self.makeOpusOutputFormat(sampleRateHz: outputRate) else { continue }
            for inputFormat in inputFormats {
                guard let converter = AVAudioConverter(from: inputFormat, to: outputFormat) else { continue }
                Self.configureBitRate(converter: converter, targetBitRateBps: Self.targetBitRateBps)
                return RaftIosVoiceDictationOpusEncoder(
                    converter: converter,
                    inputFormat: inputFormat,
                    outputFormat: outputFormat,
                    wireSampleRateHz: Int32(outputRate)
                )
            }
        }
        return nil
    }

    private static func makeOpusOutputFormat(sampleRateHz: Int) -> AVAudioFormat? {
        let framesPerPacket = UInt32((sampleRateHz * frameDurationMs) / 1_000)
        guard framesPerPacket > 0 else { return nil }
        var asbd = AudioStreamBasicDescription(
            mSampleRate: Double(sampleRateHz),
            mFormatID: kAudioFormatOpus,
            mFormatFlags: 0,
            mBytesPerPacket: 0,
            mFramesPerPacket: framesPerPacket,
            mBytesPerFrame: 0,
            mChannelsPerFrame: 1,
            mBitsPerChannel: 0,
            mReserved: 0
        )
        return AVAudioFormat(streamDescription: &asbd)
    }

    private static func configureBitRate(converter: AVAudioConverter, targetBitRateBps: Int) {
        if let applicable = converter.applicableEncodeBitRates, !applicable.isEmpty {
            let best = applicable
                .map { $0.intValue }
                .min { abs($0 - targetBitRateBps) < abs($1 - targetBitRateBps) }
            if let best, best > 0 {
                converter.bitRate = best
                return
            }
        }
        converter.bitRate = targetBitRateBps
    }
}

private final class RaftIosVoiceDictationOpusEncoder: NSObject, RaftIosVoiceDictationNativeOpusEncoder, @unchecked Sendable {
    private static let maxPacketCapacity: AVAudioPacketCount = 8
    private static let minMaximumPacketSize: Int = 4_000
    private static let maxDrainIterations: Int = 8

    let wireSampleRateHz: Int32

    private let lock = NSLock()
    private var converter: AVAudioConverter?
    private let inputFormat: AVAudioFormat
    private let outputFormat: AVAudioFormat
    private let maxPacketSize: Int

    init(
        converter: AVAudioConverter,
        inputFormat: AVAudioFormat,
        outputFormat: AVAudioFormat,
        wireSampleRateHz: Int32
    ) {
        self.converter = converter
        self.inputFormat = inputFormat
        self.outputFormat = outputFormat
        self.wireSampleRateHz = wireSampleRateHz
        self.maxPacketSize = max(Int(converter.maximumOutputPacketSize), Self.minMaximumPacketSize)
    }

    func encodeFrame(pcm16LeMono: Data) -> [Data] {
        lock.lock()
        defer { lock.unlock() }
        guard let converter else { return [] }
        let sampleCount = pcm16LeMono.count / MemoryLayout<Int16>.size
        guard sampleCount > 0,
              let inputBuffer = makeInputBuffer(pcm16LeMono: pcm16LeMono, sampleCount: sampleCount) else {
            return []
        }

        var packets: [Data] = []
        var providedInput = false
        for _ in 0..<Self.maxDrainIterations {
            let compressed = AVAudioCompressedBuffer(
                format: outputFormat,
                packetCapacity: Self.maxPacketCapacity,
                maximumPacketSize: maxPacketSize
            )
            var convertError: NSError?
            let status = converter.convert(to: compressed, error: &convertError) { _, outStatus in
                if providedInput {
                    outStatus.pointee = .noDataNow
                    return nil
                }
                providedInput = true
                outStatus.pointee = .haveData
                return inputBuffer
            }
            if convertError != nil || status == .error {
                break
            }
            let emitted = extractPackets(from: compressed)
            packets.append(contentsOf: emitted)
            if status != .haveData || emitted.isEmpty {
                break
            }
        }
        return packets
    }

    func flush() -> [Data] {
        lock.lock()
        defer { lock.unlock() }
        guard let converter else { return [] }

        var packets: [Data] = []
        for _ in 0..<Self.maxDrainIterations {
            let compressed = AVAudioCompressedBuffer(
                format: outputFormat,
                packetCapacity: Self.maxPacketCapacity,
                maximumPacketSize: maxPacketSize
            )
            var convertError: NSError?
            let status = converter.convert(to: compressed, error: &convertError) { _, outStatus in
                outStatus.pointee = .endOfStream
                return nil
            }
            if convertError != nil || status == .error {
                break
            }
            let emitted = extractPackets(from: compressed)
            packets.append(contentsOf: emitted)
            if status == .endOfStream || emitted.isEmpty {
                break
            }
        }
        return packets
    }

    func releaseEncoder() {
        lock.lock()
        converter = nil
        lock.unlock()
    }

    private func makeInputBuffer(pcm16LeMono: Data, sampleCount: Int) -> AVAudioPCMBuffer? {
        let frameCount = AVAudioFrameCount(sampleCount)
        guard let buffer = AVAudioPCMBuffer(pcmFormat: inputFormat, frameCapacity: frameCount) else {
            return nil
        }
        buffer.frameLength = frameCount
        let byteCount = sampleCount * MemoryLayout<Int16>.size

        if inputFormat.commonFormat == .pcmFormatInt16, let int16Data = buffer.int16ChannelData {
            pcm16LeMono.withUnsafeBytes { raw in
                guard let base = raw.baseAddress else { return }
                memcpy(int16Data[0], base, byteCount)
            }
            return buffer
        }

        if inputFormat.commonFormat == .pcmFormatFloat32, let floatData = buffer.floatChannelData {
            let dest = floatData[0]
            pcm16LeMono.withUnsafeBytes { raw in
                guard let bytes = raw.bindMemory(to: UInt8.self).baseAddress else { return }
                for i in 0..<sampleCount {
                    let lo = UInt16(bytes[i * 2])
                    let hi = UInt16(bytes[i * 2 + 1]) << 8
                    let sample = Int16(bitPattern: lo | hi)
                    dest[i] = Float(sample) / 32_768.0
                }
            }
            return buffer
        }

        return nil
    }

    private func extractPackets(from compressed: AVAudioCompressedBuffer) -> [Data] {
        let count = Int(compressed.packetCount)
        guard count > 0 else { return [] }
        let capacity = Int(compressed.byteCapacity)
        guard let descriptions = compressed.packetDescriptions else {
            let byteLength = Int(compressed.byteLength)
            guard byteLength > 0, byteLength <= capacity else { return [] }
            return [Data(bytes: compressed.data, count: byteLength)]
        }

        var packets: [Data] = []
        packets.reserveCapacity(count)
        for i in 0..<count {
            let desc = descriptions[i]
            let start = Int(desc.mStartOffset)
            let size = Int(desc.mDataByteSize)
            guard size > 0, start >= 0, start + size <= capacity else { continue }
            packets.append(Data(bytes: compressed.data.advanced(by: start), count: size))
        }
        return packets
    }
}
