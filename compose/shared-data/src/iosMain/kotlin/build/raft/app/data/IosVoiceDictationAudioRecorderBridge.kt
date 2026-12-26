@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DICTATION_OPUS_SAMPLE_RATES_HZ
import build.raft.dictation.core.DictationAudioCodec
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationCaptureProfile
import build.raft.dictation.core.DictationMicPermissionState
import build.raft.dictation.core.DictationOpusEncoder
import build.raft.dictation.core.DictationOpusEncoderFactory
import build.raft.dictation.core.DictationOpusPacketClass
import build.raft.dictation.core.DictationPcmFrameAccumulator
import build.raft.dictation.core.DictationStopReason
import build.raft.dictation.core.classifyDictationOpusPacket
import build.raft.dictation.core.dictationOpusFrameByteSize
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/** Status tokens reported by the Swift iOS voice dictation audio recorder. */
object RaftIosVoiceDictationStartStatus {
    const val STARTED: String = "started"
    const val PERMISSION_DENIED: String = "permission_denied"
    const val DEVICE_UNAVAILABLE: String = "device_unavailable"
    const val FAILED: String = "failed"
}

/** Interruption reason tokens reported by the Swift iOS voice dictation audio recorder (`#wg-live:#95`). */
object RaftIosVoiceDictationInterruptionReason {
    const val INTERRUPTION: String = "interruption"
    const val ROUTE_CHANGE: String = "route_change"
}

/** Callback listener passed from Kotlin to the Swift `AVAudioEngine` dictation recorder. */
interface RaftIosVoiceDictationRecorderListener {
    fun onStarted(status: String, detail: String?)
    fun onPcmChunk(data: NSData, audioLevel: Float)
    fun onCaptureInterrupted(reason: String) {}
}

/**
 * Non-suspend ObjC-friendly native recorder seam implemented in Swift
 * (`RaftIosVoiceDictationAudioRecorder`) using `AVAudioSession` + `AVAudioEngine` + `AVAudioConverter`.
 */
interface RaftIosVoiceDictationNativeRecorder {
    val sampleRateHz: Int
    fun hasMicrophonePermission(): Boolean = false

    /**
     * Raw `recordPermission` token: `granted`, `denied` or `undetermined`
     * (`AVAudioApplication`/`AVAudioSession`); anything else/`null` means unknown.
     */
    fun microphonePermissionToken(): String? = null

    /**
     * Actual capture profile token active for the current/last start (`"raw"` or
     * `"voice_processing"`), or `null` when unknown / not started.
     */
    fun activeCaptureProfileToken(): String? = null

    fun startCapture(listener: RaftIosVoiceDictationRecorderListener)

    fun startCaptureWithProfile(
        listener: RaftIosVoiceDictationRecorderListener,
        captureProfile: String,
    ) {
        startCapture(listener)
    }

    fun stopCapture()
}

/**
 * Non-suspend ObjC-friendly native Opus encoder seam implemented in Swift using `AVAudioConverter`
 * (`kAudioFormatOpus`). Receives exact 20 ms PCM16 LE mono frames from Kotlin and returns zero or
 * more raw RFC 6716 Opus packets.
 */
interface RaftIosVoiceDictationNativeOpusEncoder {
    val wireSampleRateHz: Int
    fun encodeFrame(pcm16LeMono: NSData): List<NSData>
    fun flush(): List<NSData>
    fun releaseEncoder()
}

/** Creates native iOS Opus encoders; returns `null` when the device cannot encode Opus. */
interface RaftIosVoiceDictationNativeOpusEncoderFactory {
    fun createOpusEncoder(inputSampleRateHz: Int): RaftIosVoiceDictationNativeOpusEncoder?
}

/**
 * Binds the Swift iOS voice dictation recorder (and optional native Opus encoder factory) as
 * direct `:dictation-core` ports during app launch (`iOSApp.init`).
 */
object RaftIosVoiceDictationRecorderHost {
    private val lock = SynchronizedObject()
    private var currentAudioSource: DictationAudioSource? = null
    private var currentOpusEncoderFactory: DictationOpusEncoderFactory? = null

    fun install(recorder: RaftIosVoiceDictationNativeRecorder) {
        val source = IosVoiceDictationAudioRecorderAdapter(recorder)
        synchronized(lock) {
            currentAudioSource = source
        }
    }

    fun installOpusEncoderFactory(factory: RaftIosVoiceDictationNativeOpusEncoderFactory) {
        val adapter = IosVoiceDictationOpusEncoderFactoryAdapter(factory)
        synchronized(lock) {
            currentOpusEncoderFactory = adapter
        }
    }

    fun isInstalled(): Boolean = synchronized(lock) { currentAudioSource != null }

    fun isOpusEncoderFactoryInstalled(): Boolean = synchronized(lock) { currentOpusEncoderFactory != null }

    fun currentSampleRateHz(): Int = synchronized(lock) { currentAudioSource?.sampleRateHz ?: 0 }

    fun unregisterOpusEncoderFactory() {
        synchronized(lock) {
            currentOpusEncoderFactory = null
        }
    }

    fun unregister() {
        synchronized(lock) {
            currentAudioSource = null
            currentOpusEncoderFactory = null
        }
    }

    internal fun currentAudioSourceOrNull(): DictationAudioSource? =
        synchronized(lock) { currentAudioSource }

    internal fun currentOpusEncoderFactoryOrNull(): DictationOpusEncoderFactory? =
        synchronized(lock) { currentOpusEncoderFactory }
}

/** Wraps a [RaftIosVoiceDictationNativeRecorder] directly as a `:dictation-core` [DictationAudioSource]. */
@RaftCoreInternalApi
fun createIosVoiceDictationAudioSource(
    recorder: RaftIosVoiceDictationNativeRecorder,
): DictationAudioSource = IosVoiceDictationAudioRecorderAdapter(recorder)

/** Wraps a [RaftIosVoiceDictationNativeOpusEncoderFactory] directly as a `:dictation-core` [DictationOpusEncoderFactory]. */
@RaftCoreInternalApi
fun createIosVoiceDictationOpusEncoderFactory(
    factory: RaftIosVoiceDictationNativeOpusEncoderFactory,
): DictationOpusEncoderFactory = IosVoiceDictationOpusEncoderFactoryAdapter(factory)

actual fun defaultVoiceDictationPlatformPorts(): VoiceDictationPlatformPorts =
    VoiceDictationPlatformPorts(
        audioSourceProvider = RaftIosVoiceDictationRecorderHost::currentAudioSourceOrNull,
        opusEncoderFactoryProvider = RaftIosVoiceDictationRecorderHost::currentOpusEncoderFactoryOrNull,
    )

private class IosVoiceDictationAudioRecorderAdapter(
    private val nativeRecorder: RaftIosVoiceDictationNativeRecorder,
) : DictationAudioSource {
    private val lock = SynchronizedObject()
    private var generation: Long = 0L

    override val sampleRateHz: Int
        get() = nativeRecorder.sampleRateHz

    override fun hasPermission(): Boolean =
        runCatching { nativeRecorder.hasMicrophonePermission() }.getOrDefault(false)

    override fun micPermissionState(): DictationMicPermissionState? =
        mapIosRecordPermissionToken(runCatching { nativeRecorder.microphonePermissionToken() }.getOrNull())

    override fun activeCaptureProfile(): DictationCaptureProfile? =
        mapIosCaptureProfileToken(runCatching { nativeRecorder.activeCaptureProfileToken() }.getOrNull())

    override suspend fun start(
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
    ): DictationAudioStartResult = start(DictationCaptureProfile.Raw, onChunk) {}

    override suspend fun start(
        captureProfile: DictationCaptureProfile,
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
    ): DictationAudioStartResult = start(captureProfile, onChunk) {}

    override suspend fun start(
        captureProfile: DictationCaptureProfile,
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
        onInterrupted: (DictationStopReason) -> Unit,
    ): DictationAudioStartResult {
        val currentGeneration =
            synchronized(lock) {
                generation += 1L
                generation
            }
        val startedDeferred = CompletableDeferred<DictationAudioStartResult>()
        val listener =
            object : RaftIosVoiceDictationRecorderListener {
                override fun onStarted(status: String, detail: String?) {
                    val result =
                        when (status) {
                            RaftIosVoiceDictationStartStatus.STARTED -> DictationAudioStartResult.Started
                            RaftIosVoiceDictationStartStatus.PERMISSION_DENIED -> DictationAudioStartResult.PermissionDenied
                            RaftIosVoiceDictationStartStatus.DEVICE_UNAVAILABLE -> DictationAudioStartResult.DeviceUnavailable
                            else -> DictationAudioStartResult.Failed(detail)
                        }
                    startedDeferred.complete(result)
                }

                override fun onPcmChunk(data: NSData, audioLevel: Float) {
                    val active = synchronized(lock) { generation == currentGeneration }
                    if (!active) return
                    val bytes = data.toVoiceDictationByteArray()
                    if (bytes.isEmpty()) return
                    val normalizedLevel = if (audioLevel.isFinite()) audioLevel.coerceIn(0f, 1f) else 0f
                    onChunk(bytes, normalizedLevel)
                }

                override fun onCaptureInterrupted(reason: String) {
                    val shouldNotify =
                        synchronized(lock) {
                            if (generation == currentGeneration) {
                                generation += 1L
                                true
                            } else {
                                false
                            }
                        }
                    if (!shouldNotify) return
                    onInterrupted(mapIosCaptureInterruptionReason(reason))
                }
            }

        try {
            nativeRecorder.startCaptureWithProfile(listener, captureProfile.wire)
        } catch (error: Throwable) {
            return DictationAudioStartResult.Failed(error.message)
        }

        return try {
            startedDeferred.await()
        } catch (cancelled: CancellationException) {
            val stillCurrent =
                synchronized(lock) {
                    if (generation == currentGeneration) {
                        generation += 1L
                        true
                    } else {
                        false
                    }
                }
            if (stillCurrent) {
                runCatching { nativeRecorder.stopCapture() }
            }
            throw cancelled
        }
    }

    override suspend fun stop() {
        val stopGeneration = synchronized(lock) { generation }
        try {
            runCatching { nativeRecorder.stopCapture() }
        } finally {
            synchronized(lock) {
                if (generation == stopGeneration) {
                    generation += 1L
                }
            }
        }
    }
}

private class IosVoiceDictationOpusEncoderFactoryAdapter(
    private val nativeFactory: RaftIosVoiceDictationNativeOpusEncoderFactory,
) : DictationOpusEncoderFactory {
    override fun createOpusEncoder(inputSampleRateHz: Int): DictationOpusEncoder? {
        if (inputSampleRateHz !in DICTATION_OPUS_SAMPLE_RATES_HZ) return null
        val nativeEncoder = runCatching { nativeFactory.createOpusEncoder(inputSampleRateHz) }.getOrNull() ?: return null
        if (nativeEncoder.wireSampleRateHz !in DICTATION_OPUS_SAMPLE_RATES_HZ) {
            runCatching { nativeEncoder.releaseEncoder() }
            return null
        }
        return IosVoiceDictationOpusEncoderAdapter(
            nativeEncoder = nativeEncoder,
            inputSampleRateHz = inputSampleRateHz,
        )
    }
}

private class IosVoiceDictationOpusEncoderAdapter(
    private val nativeEncoder: RaftIosVoiceDictationNativeOpusEncoder,
    inputSampleRateHz: Int,
) : DictationOpusEncoder {
    override val codec: DictationAudioCodec = DictationAudioCodec.Opus
    override val wireSampleRateHz: Int = nativeEncoder.wireSampleRateHz

    private val accumulator = DictationPcmFrameAccumulator(dictationOpusFrameByteSize(inputSampleRateHz))
    private var flushed = false
    private var released = false

    override fun encode(pcm16LeMono: ByteArray): List<ByteArray> {
        check(!released && !flushed) { "Opus encoder already finished" }
        val packets = ArrayList<ByteArray>()
        for (frame in accumulator.push(pcm16LeMono)) {
            collectValidPackets(nativeEncoder.encodeFrame(frame.toVoiceDictationNsData()), packets)
        }
        return packets
    }

    override fun flush(): List<ByteArray> {
        if (released || flushed) return emptyList()
        flushed = true
        val packets = ArrayList<ByteArray>()
        accumulator.drainPadded()?.let { tail ->
            collectValidPackets(nativeEncoder.encodeFrame(tail.toVoiceDictationNsData()), packets)
        }
        collectValidPackets(nativeEncoder.flush(), packets)
        return packets
    }

    override fun release() {
        if (released) return
        released = true
        runCatching { nativeEncoder.releaseEncoder() }
    }

    private fun collectValidPackets(
        rawPackets: List<NSData>,
        out: MutableList<ByteArray>,
    ) {
        for (raw in rawPackets) {
            val bytes = raw.toVoiceDictationByteArray()
            if (classifyDictationOpusPacket(bytes) == DictationOpusPacketClass.Valid) {
                out += bytes
            }
        }
    }
}

private fun mapIosCaptureProfileToken(token: String?): DictationCaptureProfile? =
    when (token?.trim()?.lowercase()) {
        DictationCaptureProfile.Raw.wire -> DictationCaptureProfile.Raw
        DictationCaptureProfile.VoiceProcessing.wire -> DictationCaptureProfile.VoiceProcessing
        else -> null
    }

private fun mapIosCaptureInterruptionReason(token: String?): DictationStopReason =
    when (token?.trim()?.lowercase()) {
        RaftIosVoiceDictationInterruptionReason.ROUTE_CHANGE -> DictationStopReason.RouteChange
        RaftIosVoiceDictationInterruptionReason.INTERRUPTION -> DictationStopReason.Interruption
        else -> DictationStopReason.Interruption
    }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toVoiceDictationByteArray(): ByteArray {
    val size = length.toInt()
    if (size <= 0) return ByteArray(0)
    val source = bytes ?: return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { pinned ->
        memcpy(pinned.addressOf(0), source, length)
    }
    return out
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toVoiceDictationNsData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
    }
}
