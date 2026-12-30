import AVFoundation
import Foundation
import XCTest
import shared

final class RaftIosVoiceDictationAudioRecorderTests: XCTestCase {
    private func makePcm16LeChunk(sample: Int16, sampleCount: Int) -> Data {
        var bytes = Data()
        bytes.reserveCapacity(sampleCount * 2)
        let littleEndian = sample.littleEndian
        for _ in 0..<sampleCount {
            withUnsafeBytes(of: littleEndian) { bytes.append(contentsOf: $0) }
        }
        return bytes
    }

    func testVoiceDictationPolicyPcm16RmsAndLevelNormalization() {
        let silence = Data(repeating: 0, count: RaftIosVoiceDictationPolicy.chunkByteSize)
        XCTAssertEqual(RaftIosVoiceDictationPolicy.computePcm16RawRms(data: silence), 0)
        XCTAssertEqual(RaftIosVoiceDictationPolicy.computePcm16AudioLevel(data: silence), 0)

        // Quiet room noise (~0.0031 amplitude <= 0.0045 floor) clamps to 0.
        let quietBytes = makePcm16LeChunk(sample: 100, sampleCount: 160)
        XCTAssertLessThan(
            RaftIosVoiceDictationPolicy.computePcm16RawRms(data: quietBytes),
            RaftIosVoiceDictationPolicy.rmsNoiseFloor
        )
        XCTAssertEqual(RaftIosVoiceDictationPolicy.computePcm16AudioLevel(data: quietBytes), 0)

        // Un-AGC'd handheld phone speech (~0.0214 RMS) produces a strong mid-range visual level.
        let speechBytes = makePcm16LeChunk(sample: 700, sampleCount: 160)
        let speechLevel = RaftIosVoiceDictationPolicy.computePcm16AudioLevel(data: speechBytes)
        XCTAssertGreaterThan(speechLevel, 0.40)
        XCTAssertLessThan(speechLevel, 0.70)

        // Peak signal saturates at 1.0.
        let loudBytes = makePcm16LeChunk(sample: 16_384, sampleCount: 160)
        XCTAssertEqual(RaftIosVoiceDictationPolicy.computePcm16AudioLevel(data: loudBytes), 1.0, accuracy: 0.0001)
    }

    func testVoiceDictationAudioLevelMeterCalibratesHandheldSpeechAdaptsLoudPeaksAndPreservesRawPcm() {
        var meter = RaftIosVoiceDictationAudioLevelMeter()
        XCTAssertEqual(meter.peakRms, RaftIosVoiceDictationPolicy.rmsCeilingInitial, accuracy: 0.0001)
        XCTAssertEqual(meter.smoothedLevel, 0)

        // 1. Quiet room noise stays cleanly at 0.
        let roomNoise = makePcm16LeChunk(sample: 100, sampleCount: 1_600)
        for _ in 0..<5 {
            XCTAssertEqual(meter.processPcm16(data: roomNoise), 0)
        }

        // 2. Normal un-AGC'd handheld speech (~0.015-0.0305 RMS) produces lively halo levels.
        let handheld500 = meter.processPcm16(data: makePcm16LeChunk(sample: 500, sampleCount: 1_600))
        let handheld700 = meter.processPcm16(data: makePcm16LeChunk(sample: 700, sampleCount: 1_600))
        let handheld1000 = meter.processPcm16(data: makePcm16LeChunk(sample: 1_000, sampleCount: 1_600))
        XCTAssertGreaterThan(handheld500, 0.30)
        XCTAssertLessThan(handheld500, 0.50)
        XCTAssertGreaterThan(handheld700, 0.40)
        XCTAssertLessThan(handheld700, 0.65)
        XCTAssertGreaterThan(handheld1000, 0.55)
        XCTAssertLessThan(handheld1000, 0.85)

        // 3. Loud close-up speech adapts peakRms upward so quieter syllables still modulate visibly.
        var loudPeakLevel: Float = 0
        for _ in 0..<6 {
            loudPeakLevel = meter.processRawRms(0.18, dtMs: 100)
        }
        XCTAssertGreaterThan(meter.peakRms, 0.15)
        XCTAssertLessThanOrEqual(meter.peakRms, RaftIosVoiceDictationPolicy.rmsCeilingMax)
        XCTAssertGreaterThan(loudPeakLevel, 0.95)

        let quieterSyllable1 = meter.processRawRms(0.08, dtMs: 100)
        let quieterSyllable2 = meter.processRawRms(0.08, dtMs: 100)
        let nextLoudSyllable = meter.processRawRms(0.18, dtMs: 100)
        XCTAssertLessThan(quieterSyllable1, loudPeakLevel - 0.08)
        XCTAssertLessThan(quieterSyllable2, quieterSyllable1)
        XCTAssertGreaterThan(nextLoudSyllable, quieterSyllable2 + 0.15)

        // 4. Silence decays smoothedLevel to 0 and peakRms back toward initial ceiling.
        let peakBeforeSilence = meter.peakRms
        for _ in 0..<30 {
            _ = meter.processRawRms(0, dtMs: 100)
        }
        XCTAssertEqual(meter.smoothedLevel, 0)
        XCTAssertLessThan(meter.peakRms, peakBeforeSilence - 0.05)
        XCTAssertGreaterThanOrEqual(meter.peakRms, RaftIosVoiceDictationPolicy.rmsCeilingInitial)

        // 5. Chunking & metering in the iOS recorder path never alters raw PCM bytes.
        var pending = Data()
        var chunkMeter = RaftIosVoiceDictationAudioLevelMeter()
        let handheldChunk = makePcm16LeChunk(sample: 700, sampleCount: 1_600)
        let firstHalf = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
            pendingBytes: &pending,
            appending: roomNoise.prefix(1_600),
            meter: &chunkMeter
        )
        XCTAssertTrue(firstHalf.isEmpty)
        let emitted = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
            pendingBytes: &pending,
            appending: roomNoise.suffix(1_600) + handheldChunk,
            meter: &chunkMeter
        )
        XCTAssertEqual(emitted.count, 2)
        XCTAssertEqual(emitted[0].0, roomNoise)
        XCTAssertEqual(emitted[0].1, 0)
        XCTAssertEqual(emitted[1].0, handheldChunk)
        XCTAssertGreaterThan(emitted[1].1, 0.35)
        XCTAssertLessThan(emitted[1].1, 0.70)
    }

    func testVoiceDictationInstallRegistersSupportedRecorder() {
        let wasInstalled = RaftIosVoiceDictationRecorderHost.shared.isInstalled()
        defer {
            if wasInstalled {
                RaftIosVoiceDictationAudioRecorder.install()
            } else {
                RaftIosVoiceDictationRecorderHost.shared.unregister()
            }
        }
        RaftIosVoiceDictationRecorderHost.shared.unregister()
        XCTAssertFalse(RaftIosVoiceDictationRecorderHost.shared.isInstalled())
        XCTAssertFalse(RaftIosVoiceDictationRecorderHost.shared.isOpusEncoderFactoryInstalled())
        RaftIosVoiceDictationAudioRecorder.install()
        XCTAssertTrue(RaftIosVoiceDictationRecorderHost.shared.isInstalled())
        XCTAssertTrue(RaftIosVoiceDictationRecorderHost.shared.isOpusEncoderFactoryInstalled())
        XCTAssertEqual(
            RaftIosVoiceDictationRecorderHost.shared.currentSampleRateHz(),
            Int32(RaftIosVoiceDictationPolicy.sampleRateHz)
        )
    }

    func testVoiceDictationOpusEncoderFactoryEncodes16kHzPcm16IntoRawOpusPackets() throws {
        let factory = RaftIosVoiceDictationOpusEncoderFactory()
        XCTAssertNil(factory.createOpusEncoder(inputSampleRateHz: 44_100))

        let encoder = try XCTUnwrap(factory.createOpusEncoder(inputSampleRateHz: 16_000))
        defer { encoder.releaseEncoder() }
        XCTAssertTrue([16_000, 48_000].contains(Int(encoder.wireSampleRateHz)))

        // 10 x 20 ms frames = 200 ms of 440 Hz sine wave at 16 kHz Int16 LE mono (6,400 bytes raw).
        let samplesPerFrame = 320
        var totalEncodedBytes = 0
        var packets: [Data] = []
        for frameIndex in 0..<10 {
            var frame = Data(capacity: samplesPerFrame * MemoryLayout<Int16>.size)
            for i in 0..<samplesPerFrame {
                let sampleIdx = frameIndex * samplesPerFrame + i
                let value = Int16(sin(2.0 * Double.pi * 440.0 * Double(sampleIdx) / 16_000.0) * 12_000.0)
                var le = value.littleEndian
                withUnsafeBytes(of: &le) { frame.append(contentsOf: $0) }
            }
            let emitted = encoder.encodeFrame(pcm16LeMono: frame)
            packets.append(contentsOf: emitted)
        }
        packets.append(contentsOf: encoder.flush())

        XCTAssertFalse(packets.isEmpty, "Opus encoder should emit at least one compressed packet")
        for packet in packets {
            XCTAssertFalse(packet.isEmpty)
            XCTAssertLessThanOrEqual(packet.count, 4_000)
            XCTAssertFalse(packet.starts(with: Data("OggS".utf8)))
            XCTAssertFalse(packet.starts(with: Data("OpusHead".utf8)))
            totalEncodedBytes += packet.count
        }
        XCTAssertLessThan(totalEncodedBytes, 3_200, "24 kbps Opus should compress 6,400 bytes of PCM16 by >50%")
    }

    func testVoiceDictationPolicyDrainPendingChunksPreservesRemainderUntilIncludeTailAndAlignsEvenBytes() {
        let speechSample = Int16(3_600).littleEndian
        var pending = Data()
        // 1 full 3,200-byte chunk + 601 trailing bytes (odd byte verifies 2-byte PCM16 alignment).
        let totalSamples = (3_200 + 600) / MemoryLayout<Int16>.size
        for _ in 0..<totalSamples {
            withUnsafeBytes(of: speechSample) { pending.append(contentsOf: $0) }
        }
        pending.append(0x7F)
        XCTAssertEqual(pending.count, 3_801)

        var meter = RaftIosVoiceDictationAudioLevelMeter()
        let liveChunks = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
            pendingBytes: &pending,
            meter: &meter,
            includeTail: false
        )
        XCTAssertEqual(liveChunks.count, 1)
        XCTAssertEqual(liveChunks[0].0.count, 3_200)
        XCTAssertGreaterThan(liveChunks[0].1, 0.2)
        XCTAssertEqual(pending.count, 601)

        let tailChunks = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
            pendingBytes: &pending,
            meter: &meter,
            includeTail: true
        )
        XCTAssertEqual(tailChunks.count, 1)
        XCTAssertEqual(tailChunks[0].0.count, 600)
        XCTAssertGreaterThan(tailChunks[0].1, 0.2)
        XCTAssertTrue(pending.isEmpty)

        // Single stray byte (< 1 Int16 sample) is discarded cleanly on tail drain.
        var singleByte = Data([0x42])
        let emptyTail = RaftIosVoiceDictationPolicy.drainPcm16Chunks(
            pendingBytes: &singleByte,
            meter: &meter,
            includeTail: true
        )
        XCTAssertTrue(emptyTail.isEmpty)
        XCTAssertTrue(singleByte.isEmpty)
    }

    func testVoiceDictationPolicyDrainConverterEndOfStreamFlushesResamplerTailCleanly() throws {
        let inputFormat = try XCTUnwrap(
            AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 48_000, channels: 1, interleaved: false)
        )
        let targetFormat = try XCTUnwrap(
            AVAudioFormat(
                commonFormat: .pcmFormatInt16,
                sampleRate: Double(RaftIosVoiceDictationPolicy.sampleRateHz),
                channels: 1,
                interleaved: true
            )
        )
        let converter = try XCTUnwrap(AVAudioConverter(from: inputFormat, to: targetFormat))

        // Feed 4,800 frames (100 ms at 48 kHz -> ~1,600 frames / 3,200 bytes at 16 kHz).
        let inputFrames: AVAudioFrameCount = 4_800
        let inputBuffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: inputFormat, frameCapacity: inputFrames))
        inputBuffer.frameLength = inputFrames
        let floatChannel = try XCTUnwrap(inputBuffer.floatChannelData)[0]
        for i in 0..<Int(inputFrames) {
            floatChannel[i] = Float(sin(2.0 * Double.pi * 440.0 * Double(i) / 48_000.0)) * 0.25
        }

        let outputBuffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: 2_048))
        var provided = false
        var convertError: NSError?
        let status = converter.convert(to: outputBuffer, error: &convertError) { _, outStatus in
            if provided {
                outStatus.pointee = .noDataNow
                return nil
            }
            provided = true
            outStatus.pointee = .haveData
            return inputBuffer
        }
        XCTAssertNotEqual(status, .error)
        XCTAssertNil(convertError)

        var totalBytes = Data()
        if outputBuffer.frameLength > 0, let channelData = outputBuffer.int16ChannelData {
            totalBytes.append(Data(bytes: channelData[0], count: Int(outputBuffer.frameLength) * MemoryLayout<Int16>.size))
        }

        let eosBytes = RaftIosVoiceDictationPolicy.drainConverterEndOfStreamPcm16(
            converter: converter,
            targetFormat: targetFormat
        )
        XCTAssertEqual(eosBytes.count % MemoryLayout<Int16>.size, 0)
        totalBytes.append(eosBytes)

        // 100 ms of 48 kHz input downsampled to 16 kHz Int16 mono should yield ~3,200 bytes total.
        XCTAssertGreaterThanOrEqual(totalBytes.count, 3_000)
        XCTAssertEqual(totalBytes.count % MemoryLayout<Int16>.size, 0)
        let level = RaftIosVoiceDictationPolicy.computePcm16AudioLevel(data: totalBytes)
        XCTAssertGreaterThan(level, 0.1)
        XCTAssertLessThanOrEqual(level, 1.0)
    }

    func testVoiceDictationPolicyAudioSessionConfigurationForCaptureProfiles() {
        let rawConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(for: "raw")
        XCTAssertEqual(rawConfig.category, .record)
        XCTAssertEqual(rawConfig.mode, .measurement)
        XCTAssertEqual(rawConfig.options, [])

        let vpConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(for: "voice_processing")
        XCTAssertEqual(vpConfig.category, .record)
        XCTAssertEqual(vpConfig.mode, .measurement)
        XCTAssertEqual(vpConfig.options, [])
        XCTAssertEqual(
            RaftIosVoiceDictationPolicy.resolvedCaptureProfile(for: "voice_processing"),
            RaftIosVoiceDictationPolicy.captureProfileRawToken
        )

        let unknownConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(for: "unknown")
        XCTAssertEqual(unknownConfig.category, .record)
        XCTAssertEqual(unknownConfig.mode, .measurement)
        XCTAssertEqual(unknownConfig.options, [])

        let emptyConfig = RaftIosVoiceDictationPolicy.audioSessionConfiguration(for: "")
        XCTAssertEqual(emptyConfig.category, .record)
        XCTAssertEqual(emptyConfig.mode, .measurement)
        XCTAssertEqual(emptyConfig.options, [])
    }

    // MARK: - Interruption & Route-Change Auto-Stop Tests (#wg-live:#95)

    private final class SendableNotificationObject: NSObject, @unchecked Sendable {}

    private final class SignalGate: @unchecked Sendable {
        private let semaphore = DispatchSemaphore(value: 0)

        func signal() {
            semaphore.signal()
        }

        @discardableResult
        func wait(timeout: DispatchTime) -> DispatchTimeoutResult {
            semaphore.wait(timeout: timeout)
        }
    }

    private final class FakeCaptureEngine: RaftIosVoiceDictationCaptureEngine, @unchecked Sendable {
        enum StartBehavior {
            case succeed
            case formatUnavailable
            case throwError(NSError)
        }

        private let lock = NSLock()
        let configObject = NSObject()
        var startBehavior: StartBehavior
        var eosTailOnFlush: Data
        var onBeforeStartReturn: (@Sendable () -> Void)?
        var onStop: (@Sendable () -> Void)?
        private var onPcm16: (@Sendable (Data) -> Void)?
        private(set) var startCalls: Int = 0
        private(set) var stopCalls: Int = 0
        private(set) var lastFlushTail: Bool?

        var configurationChangeObject: AnyObject { configObject }

        init(
            startBehavior: StartBehavior = .succeed,
            eosTailOnFlush: Data = Data(),
            onBeforeStartReturn: (@Sendable () -> Void)? = nil,
            onStop: (@Sendable () -> Void)? = nil
        ) {
            self.startBehavior = startBehavior
            self.eosTailOnFlush = eosTailOnFlush
            self.onBeforeStartReturn = onBeforeStartReturn
            self.onStop = onStop
        }

        func start(onPcm16: @escaping @Sendable (Data) -> Void) throws -> Bool {
            lock.lock()
            startCalls += 1
            let behavior = startBehavior
            let hook = onBeforeStartReturn
            if case .succeed = behavior {
                self.onPcm16 = onPcm16
            }
            lock.unlock()

            hook?()

            switch behavior {
            case .succeed:
                return true
            case .formatUnavailable:
                return false
            case .throwError(let error):
                throw error
            }
        }

        func stop(flushTail: Bool) -> Data {
            lock.lock()
            stopCalls += 1
            lastFlushTail = flushTail
            onPcm16 = nil
            let tail = flushTail ? eosTailOnFlush : Data()
            let hook = onStop
            lock.unlock()
            hook?()
            return tail
        }

        func emitPcm(_ data: Data) {
            lock.lock()
            let callback = onPcm16
            lock.unlock()
            callback?(data)
        }
    }

    private final class RecordingRecorderListener: NSObject, RaftIosVoiceDictationRecorderListener, @unchecked Sendable {
        private let lock = NSLock()
        private(set) var startedStatuses: [String] = []
        private(set) var chunks: [Data] = []
        private(set) var interruptedReasons: [String] = []
        var onStartedCallback: ((String) -> Void)?
        var onChunkCallback: ((Data) -> Void)?
        var onInterruptedCallback: ((String) -> Void)?

        func onStarted(status: String, detail: String?) {
            lock.lock()
            startedStatuses.append(status)
            let cb = onStartedCallback
            lock.unlock()
            cb?(status)
        }

        func onPcmChunk(data: Data, audioLevel: Float) {
            lock.lock()
            chunks.append(data)
            let cb = onChunkCallback
            lock.unlock()
            cb?(data)
        }

        func onCaptureInterrupted(reason: String) {
            lock.lock()
            interruptedReasons.append(reason)
            let cb = onInterruptedCallback
            lock.unlock()
            cb?(reason)
        }
    }

    private final class CounterBox: @unchecked Sendable {
        private let lock = NSLock()
        private var value: Int = 0

        func increment() {
            lock.lock()
            value += 1
            lock.unlock()
        }

        var count: Int {
            lock.lock()
            defer { lock.unlock() }
            return value
        }
    }

    private final class StringListBox: @unchecked Sendable {
        private let lock = NSLock()
        private var values: [String] = []

        func append(_ value: String) {
            lock.lock()
            values.append(value)
            lock.unlock()
        }

        var snapshot: [String] {
            lock.lock()
            defer { lock.unlock() }
            return values
        }
    }

    private final class EngineQueue: @unchecked Sendable {
        private let lock = NSLock()
        private var engines: [FakeCaptureEngine]

        init(_ engines: [FakeCaptureEngine]) {
            self.engines = engines
        }

        func next() -> FakeCaptureEngine {
            lock.lock()
            defer { lock.unlock() }
            if engines.isEmpty {
                return FakeCaptureEngine()
            }
            return engines.removeFirst()
        }
    }

    func testAudioSessionInterruptionBeganStopsCaptureFlushesTailAndReportsInterruption() {
        let center = NotificationCenter()
        let sessionObject = NSObject()
        let tailData = makePcm16LeChunk(sample: 900, sampleCount: 160) // 320 bytes < 3,200 chunk -> flushed on stop
        let engine = FakeCaptureEngine(startBehavior: .succeed, eosTailOnFlush: tailData)
        let queue = EngineQueue([engine])
        let deactivations = CounterBox()

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { $0 },
            sessionDeactivator: { deactivations.increment() },
            engineFactory: { queue.next() }
        )

        let started = expectation(description: "recorder started")
        let interrupted = expectation(description: "interruption notified")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { status in
            if status == RaftIosVoiceDictationStartStatus.shared.STARTED {
                started.fulfill()
            }
        }
        listener.onInterruptedCallback = { _ in
            interrupted.fulfill()
        }

        recorder.startCapture(listener: listener)
        wait(for: [started], timeout: 2.0)

        // `.ended` notification must be ignored while active.
        center.post(
            name: AVAudioSession.interruptionNotification,
            object: sessionObject,
            userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.ended.rawValue]
        )
        XCTAssertEqual(engine.stopCalls, 0)
        XCTAssertTrue(listener.interruptedReasons.isEmpty)

        // `.began` stops capture, flushes EOS tail before notifying, skips setActive(false), and emits "interruption".
        center.post(
            name: AVAudioSession.interruptionNotification,
            object: sessionObject,
            userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue]
        )
        wait(for: [interrupted], timeout: 2.0)

        XCTAssertEqual(engine.stopCalls, 1)
        XCTAssertEqual(engine.lastFlushTail, true)
        XCTAssertEqual(listener.chunks, [tailData])
        XCTAssertEqual(listener.interruptedReasons, [RaftIosVoiceDictationInterruptionReason.shared.INTERRUPTION])
        recorder.flushAudioSessionQueueForTesting()
        XCTAssertEqual(deactivations.count, 0, "interruption .began must not call setActive(false) over the interrupting call")

        // Duplicate interruption notification after stop must be ignored.
        center.post(
            name: AVAudioSession.interruptionNotification,
            object: sessionObject,
            userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue]
        )
        recorder.flushAudioSessionQueueForTesting()
        XCTAssertEqual(listener.interruptedReasons.count, 1)
    }

    func testMediaServicesWereResetStopsCaptureAndReportsInterruptionWithoutDeactivatingSession() {
        let center = NotificationCenter()
        let sessionObject = NSObject()
        let engine = FakeCaptureEngine(startBehavior: .succeed)
        let queue = EngineQueue([engine])
        let deactivations = CounterBox()

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { $0 },
            sessionDeactivator: { deactivations.increment() },
            engineFactory: { queue.next() }
        )

        let started = expectation(description: "started")
        let interrupted = expectation(description: "media services reset reported")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { _ in started.fulfill() }
        listener.onInterruptedCallback = { _ in interrupted.fulfill() }

        recorder.startCapture(listener: listener)
        wait(for: [started], timeout: 2.0)

        center.post(name: AVAudioSession.mediaServicesWereResetNotification, object: sessionObject)
        wait(for: [interrupted], timeout: 2.0)
        recorder.flushAudioSessionQueueForTesting()

        XCTAssertEqual(engine.stopCalls, 1)
        XCTAssertEqual(listener.interruptedReasons, [RaftIosVoiceDictationInterruptionReason.shared.INTERRUPTION])
        XCTAssertEqual(deactivations.count, 0)
    }

    func testInterruptionDuringEngineStartStillDeliversOnStartedFollowedByOnCaptureInterrupted() {
        let center = NotificationCenter()
        let sessionObject = SendableNotificationObject()
        let engine = FakeCaptureEngine(
            startBehavior: .succeed,
            onBeforeStartReturn: {
                center.post(
                    name: AVAudioSession.interruptionNotification,
                    object: sessionObject,
                    userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue]
                )
            }
        )
        let queue = EngineQueue([engine])

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { $0 },
            sessionDeactivator: {},
            engineFactory: { queue.next() }
        )

        let eventsLock = NSLock()
        var orderedEvents: [String] = []
        let started = expectation(description: "onStarted still delivered")
        let interrupted = expectation(description: "deferred interruption delivered after onStarted")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { status in
            eventsLock.lock()
            orderedEvents.append("started:\(status)")
            eventsLock.unlock()
            started.fulfill()
        }
        listener.onInterruptedCallback = { reason in
            eventsLock.lock()
            orderedEvents.append("interrupted:\(reason)")
            eventsLock.unlock()
            interrupted.fulfill()
        }

        recorder.startCapture(listener: listener)
        wait(for: [started, interrupted], timeout: 2.0)
        recorder.flushAudioSessionQueueForTesting()

        XCTAssertEqual(
            orderedEvents,
            [
                "started:\(RaftIosVoiceDictationStartStatus.shared.STARTED)",
                "interrupted:\(RaftIosVoiceDictationInterruptionReason.shared.INTERRUPTION)",
            ]
        )
        XCTAssertEqual(engine.stopCalls, 1)
    }

    func testInterruptionTeardownInProgressDuringStartResumeStillDeliversOnStartedAndFlushesBeforeInterrupted() {
        let center = NotificationCenter()
        let sessionObject = SendableNotificationObject()
        let stopEntered = SignalGate()
        let allowStopFinish = SignalGate()
        defer { allowStopFinish.signal() }

        let eosTail = makePcm16LeChunk(sample: 850, sampleCount: 160)
        let engine = FakeCaptureEngine(
            startBehavior: .succeed,
            eosTailOnFlush: eosTail,
            onBeforeStartReturn: {
                center.post(
                    name: AVAudioSession.interruptionNotification,
                    object: sessionObject,
                    userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue]
                )
            },
            onStop: {
                stopEntered.signal()
                _ = allowStopFinish.wait(timeout: .now() + 2.0)
            }
        )
        let queue = EngineQueue([engine])

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { $0 },
            sessionDeactivator: {},
            engineFactory: { queue.next() },
            onBeforeReportStartedForTesting: {
                _ = stopEntered.wait(timeout: .now() + 2.0)
            }
        )

        let eventsLock = NSLock()
        var orderedEvents: [String] = []
        let started = expectation(description: "onStarted delivered while interruption teardown is in progress")
        let interrupted = expectation(description: "onCaptureInterrupted delivered after teardown flushes tail")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { status in
            eventsLock.lock()
            orderedEvents.append("started:\(status)")
            eventsLock.unlock()
            allowStopFinish.signal()
            started.fulfill()
        }
        listener.onChunkCallback = { _ in
            eventsLock.lock()
            orderedEvents.append("chunk")
            eventsLock.unlock()
        }
        listener.onInterruptedCallback = { reason in
            eventsLock.lock()
            orderedEvents.append("interrupted:\(reason)")
            eventsLock.unlock()
            interrupted.fulfill()
        }

        recorder.startCapture(listener: listener)
        wait(for: [started, interrupted], timeout: 2.0)
        recorder.flushAudioSessionQueueForTesting()

        XCTAssertEqual(
            orderedEvents,
            [
                "started:\(RaftIosVoiceDictationStartStatus.shared.STARTED)",
                "chunk",
                "interrupted:\(RaftIosVoiceDictationInterruptionReason.shared.INTERRUPTION)",
            ]
        )
        XCTAssertEqual(listener.chunks, [eosTail])
        XCTAssertEqual(engine.stopCalls, 1)
    }

    func testAudioEngineConfigurationChangeRestartsCleanlyAndContinuesStreamingWithoutStopping() {
        let center = NotificationCenter()
        let sessionObject = NSObject()
        let eosTail = makePcm16LeChunk(sample: 600, sampleCount: 800) // 1,600 bytes (half chunk)
        let afterSwitch = makePcm16LeChunk(sample: 800, sampleCount: 800) // 1,600 bytes -> completes 3,200-byte chunk
        let engine1 = FakeCaptureEngine(startBehavior: .succeed, eosTailOnFlush: eosTail)
        let engine2 = FakeCaptureEngine(startBehavior: .succeed)
        let queue = EngineQueue([engine1, engine2])
        let deactivations = CounterBox()

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { $0 },
            sessionDeactivator: { deactivations.increment() },
            engineFactory: { queue.next() }
        )

        let started = expectation(description: "recorder started")
        let chunkReceived = expectation(description: "chunk received after clean restart")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { _ in started.fulfill() }
        listener.onChunkCallback = { _ in chunkReceived.fulfill() }

        recorder.startCapture(listener: listener)
        wait(for: [started], timeout: 2.0)

        // Route change on engine1 triggers one clean restart into engine2.
        center.post(name: .AVAudioEngineConfigurationChange, object: engine1.configurationChangeObject)
        recorder.flushAudioSessionQueueForTesting()
        XCTAssertEqual(engine1.stopCalls, 1)
        XCTAssertEqual(engine1.lastFlushTail, true)
        XCTAssertEqual(engine2.startCalls, 1)
        XCTAssertTrue(listener.interruptedReasons.isEmpty)
        XCTAssertEqual(deactivations.count, 0)

        // Stale configuration change from old engine1 must be ignored once engine2 is active.
        center.post(name: .AVAudioEngineConfigurationChange, object: engine1.configurationChangeObject)
        recorder.flushAudioSessionQueueForTesting()

        // New PCM flowing from engine2 seamlessly combines with engine1's drained tail and streams to listener.
        engine2.emitPcm(afterSwitch)
        wait(for: [chunkReceived], timeout: 2.0)
        XCTAssertEqual(listener.chunks, [eosTail + afterSwitch])
        XCTAssertTrue(listener.interruptedReasons.isEmpty)

        recorder.stopCapture()
    }

    func testAudioEngineConfigurationChangeRestartFailureStopsCaptureAndReportsRouteChange() {
        // 1. Restart throws an error from AVAudioEngine.start().
        do {
            let center = NotificationCenter()
            let sessionObject = NSObject()
            let pendingTail = makePcm16LeChunk(sample: 750, sampleCount: 200)
            let engine1 = FakeCaptureEngine(startBehavior: .succeed, eosTailOnFlush: pendingTail)
            let engine2 = FakeCaptureEngine(
                startBehavior: .throwError(NSError(domain: "AVAudioEngine", code: -10868, userInfo: nil))
            )
            let queue = EngineQueue([engine1, engine2])
            let deactivations = CounterBox()

            let recorder = RaftIosVoiceDictationAudioRecorder(
                notificationCenter: center,
                audioSessionNotificationObject: sessionObject,
                permissionRequester: { true },
                sessionActivator: { $0 },
                sessionDeactivator: { deactivations.increment() },
                engineFactory: { queue.next() }
            )

            let started = expectation(description: "started throw case")
            let routeStopped = expectation(description: "route_change reported on throw")
            let listener = RecordingRecorderListener()
            listener.onStartedCallback = { _ in started.fulfill() }
            listener.onInterruptedCallback = { _ in routeStopped.fulfill() }

            recorder.startCapture(listener: listener)
            wait(for: [started], timeout: 2.0)

            center.post(name: .AVAudioEngineConfigurationChange, object: engine1.configurationChangeObject)
            wait(for: [routeStopped], timeout: 2.0)

            XCTAssertEqual(engine1.stopCalls, 1)
            XCTAssertEqual(engine2.startCalls, 1)
            XCTAssertEqual(listener.chunks, [pendingTail])
            XCTAssertEqual(listener.interruptedReasons, [RaftIosVoiceDictationInterruptionReason.shared.ROUTE_CHANGE])
            recorder.flushAudioSessionQueueForTesting()
            XCTAssertEqual(deactivations.count, 1)
        }

        // 2. Restart fails because the new audio route reports an unavailable input format (returns false).
        do {
            let center = NotificationCenter()
            let sessionObject = NSObject()
            let engine1 = FakeCaptureEngine(startBehavior: .succeed)
            let engine2 = FakeCaptureEngine(startBehavior: .formatUnavailable)
            let queue = EngineQueue([engine1, engine2])

            let recorder = RaftIosVoiceDictationAudioRecorder(
                notificationCenter: center,
                audioSessionNotificationObject: sessionObject,
                permissionRequester: { true },
                sessionActivator: { $0 },
                sessionDeactivator: {},
                engineFactory: { queue.next() }
            )

            let started = expectation(description: "started format-unavailable case")
            let routeStopped = expectation(description: "route_change reported on unavailable format")
            let listener = RecordingRecorderListener()
            listener.onStartedCallback = { _ in started.fulfill() }
            listener.onInterruptedCallback = { _ in routeStopped.fulfill() }

            recorder.startCapture(listener: listener)
            wait(for: [started], timeout: 2.0)

            center.post(name: .AVAudioEngineConfigurationChange, object: engine1.configurationChangeObject)
            wait(for: [routeStopped], timeout: 2.0)

            XCTAssertEqual(engine1.stopCalls, 1)
            XCTAssertEqual(engine2.startCalls, 1)
            XCTAssertEqual(listener.interruptedReasons, [RaftIosVoiceDictationInterruptionReason.shared.ROUTE_CHANGE])
        }
    }

    func testAudioEngineConfigurationChangeCapsConsecutiveRestartsWithoutAudioAndResetsAfterPcm() {
        let center = NotificationCenter()
        let sessionObject = NSObject()
        let engine1 = FakeCaptureEngine(startBehavior: .succeed)
        let engine2 = FakeCaptureEngine(startBehavior: .succeed)
        let engine3 = FakeCaptureEngine(startBehavior: .succeed)
        let queue = EngineQueue([engine1, engine2, engine3])

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { $0 },
            sessionDeactivator: {},
            engineFactory: { queue.next() }
        )

        let started = expectation(description: "started")
        let resumedChunk = expectation(description: "pcm received on engine2")
        let routeStopped = expectation(description: "consecutive config change stops with route_change")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { _ in started.fulfill() }
        listener.onChunkCallback = { _ in resumedChunk.fulfill() }
        listener.onInterruptedCallback = { _ in routeStopped.fulfill() }

        recorder.startCapture(listener: listener)
        wait(for: [started], timeout: 2.0)

        // First route change -> restarts into engine2.
        center.post(name: .AVAudioEngineConfigurationChange, object: engine1.configurationChangeObject)
        recorder.flushAudioSessionQueueForTesting()
        XCTAssertEqual(engine2.startCalls, 1)

        // Receiving real PCM resets the consecutive-restart-without-audio counter.
        engine2.emitPcm(makePcm16LeChunk(sample: 700, sampleCount: 1_600))
        wait(for: [resumedChunk], timeout: 2.0)

        // Second route change (after real audio flowed) -> restarts cleanly into engine3.
        center.post(name: .AVAudioEngineConfigurationChange, object: engine2.configurationChangeObject)
        recorder.flushAudioSessionQueueForTesting()
        XCTAssertEqual(engine3.startCalls, 1)
        XCTAssertTrue(listener.interruptedReasons.isEmpty)

        // Immediate third route change with ZERO audio on engine3 hits the restart cap -> stops with route_change.
        center.post(name: .AVAudioEngineConfigurationChange, object: engine3.configurationChangeObject)
        wait(for: [routeStopped], timeout: 2.0)
        XCTAssertEqual(engine3.stopCalls, 1)
        XCTAssertEqual(listener.interruptedReasons, [RaftIosVoiceDictationInterruptionReason.shared.ROUTE_CHANGE])
    }

    func testNotificationsAfterStopCaptureAreIgnored() {
        let center = NotificationCenter()
        let sessionObject = NSObject()
        let engine = FakeCaptureEngine(startBehavior: .succeed)
        let queue = EngineQueue([engine])

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { $0 },
            sessionDeactivator: {},
            engineFactory: { queue.next() }
        )

        let started = expectation(description: "started")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { _ in started.fulfill() }

        recorder.startCapture(listener: listener)
        wait(for: [started], timeout: 2.0)

        recorder.stopCapture()
        XCTAssertEqual(engine.stopCalls, 1)

        center.post(
            name: AVAudioSession.interruptionNotification,
            object: sessionObject,
            userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue]
        )
        center.post(name: .AVAudioEngineConfigurationChange, object: engine.configurationChangeObject)
        recorder.flushAudioSessionQueueForTesting()
        XCTAssertTrue(listener.interruptedReasons.isEmpty)
    }

    func testStartCaptureWithVoiceProcessingProfileAlwaysActivatesAndReportsRawOnIos() {
        let center = NotificationCenter()
        let sessionObject = NSObject()
        let engine = FakeCaptureEngine(startBehavior: .succeed)
        let queue = EngineQueue([engine])
        let activatedProfiles = StringListBox()

        let recorder = RaftIosVoiceDictationAudioRecorder(
            notificationCenter: center,
            audioSessionNotificationObject: sessionObject,
            permissionRequester: { true },
            sessionActivator: { requested in
                activatedProfiles.append(requested)
                return requested
            },
            sessionDeactivator: {},
            engineFactory: { queue.next() }
        )

        let started = expectation(description: "started")
        let listener = RecordingRecorderListener()
        listener.onStartedCallback = { _ in started.fulfill() }

        recorder.startCaptureWithProfile(listener: listener, captureProfile: "voice_processing")
        wait(for: [started], timeout: 2.0)

        XCTAssertEqual(activatedProfiles.snapshot, [RaftIosVoiceDictationPolicy.captureProfileRawToken])
        XCTAssertEqual(recorder.activeCaptureProfileToken(), RaftIosVoiceDictationPolicy.captureProfileRawToken)

        recorder.stopCapture()
    }
}
