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

/// Native iOS `AVAudioEngine` + `AVAudioConverter` 16 kHz PCM16 mono microphone recorder for
/// thin-client v2 composer voice dictation (`#wg-mobile-sync:#334`).
///
/// Installed at launch (`iOSApp.init`) via `RaftIosVoiceDictationAudioRecorder.install()`.
final class RaftIosVoiceDictationAudioRecorder: NSObject, RaftIosVoiceDictationNativeRecorder, @unchecked Sendable {
    private final class ActiveCapture: @unchecked Sendable {
        let generation: UInt64
        let listener: RaftIosVoiceDictationRecorderListener
        let captureProfile: String
        /// Serializes `converter`, `targetFormat`, `pendingBytes`, `audioLevelMeter`, `audioClosed`,
        /// and `discardChunks` between audio tap callbacks and `teardown(_:flushTail:)`.
        /// Never nested with `RaftIosVoiceDictationAudioRecorder.lock` and never held across listener callbacks.
        let audioLock = NSLock()
        var startTask: Task<Void, Never>?
        var engine: AVAudioEngine?
        var converter: AVAudioConverter?
        var targetFormat: AVAudioFormat?
        var sessionActivated: Bool = false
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
    /// Serializes `AVAudioSession.setActive(true/false)` so stopping dictation can flush tail audio
    /// and return immediately to send `{"deck":"stop"}` without blocking on `mediaserverd` IPC, while
    /// keeping rapid stop -> start transitions strictly ordered.
    private let audioSessionQueue = DispatchQueue(
        label: "build.raft.ios.dictation.audio-session",
        qos: .userInitiated
    )
    private var generationCounter: UInt64 = 0
    private var activeCapture: ActiveCapture?
    private var lastActiveCaptureProfile: String?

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
        teardown(previous, flushTail: false)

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
        teardown(previous, flushTail: true)
    }

    private func runStart(capture: ActiveCapture) async {
        let granted = await Self.requestMicrophonePermission()
        guard isCurrent(capture) else { return }

        if !granted {
            _ = clearIfCurrent(capture)
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.PERMISSION_DENIED,
                detail: nil
            )
            return
        }

        let activatedProfile: String
        do {
            activatedProfile = try await activateRecordingAudioSession(captureProfile: capture.captureProfile)
        } catch {
            _ = clearIfCurrent(capture)
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.DEVICE_UNAVAILABLE,
                detail: error.localizedDescription
            )
            return
        }

        lock.lock()
        let stillCurrentAfterSession = activeCapture === capture
        if stillCurrentAfterSession {
            capture.sessionActivated = true
        }
        lock.unlock()

        if !stillCurrentAfterSession {
            scheduleAudioSessionDeactivation(expectedGeneration: capture.generation)
            return
        }

        let engine = AVAudioEngine()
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
            let detached = clearIfCurrent(capture)
            teardown(detached ?? capture, flushTail: false)
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.DEVICE_UNAVAILABLE,
                detail: "Audio input format unavailable"
            )
            return
        }

        capture.audioLock.lock()
        if !capture.audioClosed {
            capture.converter = converter
            capture.targetFormat = targetFormat
        }
        capture.audioLock.unlock()

        let tapBufferFrames = AVAudioFrameCount(max(512, Int(inputFormat.sampleRate * 0.1)))
        inputNode.installTap(onBus: 0, bufferSize: tapBufferFrames, format: inputFormat) { [weak self] buffer, _ in
            guard let self else { return }
            self.handleTapBuffer(buffer, capture: capture)
        }

        lock.lock()
        if activeCapture === capture {
            capture.engine = engine
        } else {
            lock.unlock()
            inputNode.removeTap(onBus: 0)
            engine.stop()
            teardown(capture, flushTail: false)
            return
        }
        lock.unlock()

        do {
            engine.prepare()
            try engine.start()
        } catch {
            let detached = clearIfCurrent(capture)
            teardown(detached ?? capture, flushTail: false)
            capture.listener.onStarted(
                status: RaftIosVoiceDictationStartStatus.shared.FAILED,
                detail: error.localizedDescription
            )
            return
        }

        lock.lock()
        let stillCurrentAfterStart = activeCapture === capture
        if stillCurrentAfterStart {
            lastActiveCaptureProfile = activatedProfile
        }
        lock.unlock()
        guard stillCurrentAfterStart else {
            teardown(capture, flushTail: false)
            return
        }

        capture.listener.onStarted(
            status: RaftIosVoiceDictationStartStatus.shared.STARTED,
            detail: nil
        )
    }

    private func handleTapBuffer(
        _ buffer: AVAudioPCMBuffer,
        capture: ActiveCapture
    ) {
        guard isCurrent(capture), buffer.frameLength > 0 else { return }

        var chunksToEmit: [(Data, Float)] = []
        capture.audioLock.lock()
        if !capture.audioClosed,
           let converter = capture.converter,
           let targetFormat = capture.targetFormat {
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
                        chunksToEmit = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
                            pendingBytes: &capture.pendingBytes,
                            appending: Data(bytes: channelData[0], count: byteCount),
                            meter: &capture.audioLevelMeter,
                            includeTail: false
                        )
                    }
                }
            }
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

    private func teardown(_ capture: ActiveCapture?, flushTail: Bool) {
        guard let capture else { return }

        let taskToCancel: Task<Void, Never>?
        let engineToStop: AVAudioEngine?
        let shouldDeactivateSession: Bool
        lock.lock()
        taskToCancel = capture.startTask
        capture.startTask = nil
        engineToStop = capture.engine
        capture.engine = nil
        shouldDeactivateSession = capture.sessionActivated
        capture.sessionActivated = false
        lock.unlock()

        taskToCancel?.cancel()
        if let engineToStop {
            engineToStop.inputNode.removeTap(onBus: 0)
            engineToStop.stop()
        }

        var chunksToEmit: [(Data, Float)] = []
        capture.audioLock.lock()
        if !flushTail {
            capture.discardChunks = true
        }
        if !capture.audioClosed {
            capture.audioClosed = true
            if flushTail {
                let eosBytes: Data
                if let converter = capture.converter, let targetFormat = capture.targetFormat {
                    eosBytes = RaftIosVoiceDictationPolicy.drainConverterEndOfStreamPcm16(
                        converter: converter,
                        targetFormat: targetFormat
                    )
                } else {
                    eosBytes = Data()
                }
                chunksToEmit = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
                    pendingBytes: &capture.pendingBytes,
                    appending: eosBytes,
                    meter: &capture.audioLevelMeter,
                    includeTail: true
                )
            } else {
                capture.pendingBytes.removeAll(keepingCapacity: false)
            }
            capture.converter = nil
            capture.targetFormat = nil
        }
        capture.audioLock.unlock()

        for (chunk, level) in chunksToEmit {
            capture.listener.onPcmChunk(data: chunk, audioLevel: level)
        }

        if shouldDeactivateSession {
            scheduleAudioSessionDeactivation(expectedGeneration: capture.generation)
        }
    }

    private func activateRecordingAudioSession(captureProfile: String) async throws -> String {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<String, Error>) in
            audioSessionQueue.async {
                let audioSession = AVAudioSession.sharedInstance()
                if captureProfile == RaftIosVoiceDictationPolicy.captureProfileVoiceProcessingToken {
                    let vpConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(
                        for: RaftIosVoiceDictationPolicy.captureProfileVoiceProcessingToken
                    )
                    do {
                        try audioSession.setCategory(vpConfig.category, mode: vpConfig.mode, options: vpConfig.options)
                        try audioSession.setActive(true, options: [])
                        continuation.resume(returning: RaftIosVoiceDictationPolicy.captureProfileVoiceProcessingToken)
                        return
                    } catch {
                        // Fall back to raw (.record + .measurement) when .playAndRecord/.voiceChat fails.
                    }
                }
                let rawConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(
                    for: RaftIosVoiceDictationPolicy.captureProfileRawToken
                )
                do {
                    try audioSession.setCategory(rawConfig.category, mode: rawConfig.mode, options: rawConfig.options)
                    try audioSession.setActive(true, options: [])
                    continuation.resume(returning: RaftIosVoiceDictationPolicy.captureProfileRawToken)
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    private func scheduleAudioSessionDeactivation(expectedGeneration: UInt64) {
        audioSessionQueue.async { [weak self] in
            guard let self else { return }
            self.lock.lock()
            let shouldStillDeactivate =
                self.generationCounter == expectedGeneration && self.activeCapture == nil
            self.lock.unlock()
            guard shouldStillDeactivate else { return }
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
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
