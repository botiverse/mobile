@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import platform.Foundation.NSData
import platform.posix.memcpy

/** Status tokens reported by the Swift iOS voice dictation audio recorder. */
object RaftIosVoiceDictationStartStatus {
    const val STARTED: String = "started"
    const val PERMISSION_DENIED: String = "permission_denied"
    const val DEVICE_UNAVAILABLE: String = "device_unavailable"
    const val FAILED: String = "failed"
}

/** Callback listener passed from Kotlin to the Swift `AVAudioEngine` dictation recorder. */
interface RaftIosVoiceDictationRecorderListener {
    fun onStarted(status: String, detail: String?)
    fun onPcmChunk(data: NSData, audioLevel: Float)
}

/**
 * Non-suspend ObjC-friendly native recorder seam implemented in Swift
 * (`RaftIosVoiceDictationAudioRecorder`) using `AVAudioSession` + `AVAudioEngine` + `AVAudioConverter`.
 */
interface RaftIosVoiceDictationNativeRecorder {
    val sampleRateHz: Int
    fun hasMicrophonePermission(): Boolean = false
    fun startCapture(listener: RaftIosVoiceDictationRecorderListener)
    fun stopCapture()
}

/**
 * Binds the Swift iOS voice dictation recorder as a direct `:dictation-core` [DictationAudioSource]
 * during app launch (`iOSApp.init`).
 */
object RaftIosVoiceDictationRecorderHost {
    private val lock = SynchronizedObject()
    private var currentAudioSource: DictationAudioSource? = null

    fun install(recorder: RaftIosVoiceDictationNativeRecorder) {
        val source = IosVoiceDictationAudioRecorderAdapter(recorder)
        synchronized(lock) {
            currentAudioSource = source
        }
    }

    fun isInstalled(): Boolean = synchronized(lock) { currentAudioSource != null }

    fun currentSampleRateHz(): Int = synchronized(lock) { currentAudioSource?.sampleRateHz ?: 0 }

    fun unregister() {
        synchronized(lock) {
            currentAudioSource = null
        }
    }

    internal fun currentAudioSourceOrNull(): DictationAudioSource? =
        synchronized(lock) { currentAudioSource }
}

/** Wraps a [RaftIosVoiceDictationNativeRecorder] directly as a `:dictation-core` [DictationAudioSource]. */
@RaftCoreInternalApi
fun createIosVoiceDictationAudioSource(
    recorder: RaftIosVoiceDictationNativeRecorder,
): DictationAudioSource = IosVoiceDictationAudioRecorderAdapter(recorder)

actual fun defaultVoiceDictationPlatformPorts(): VoiceDictationPlatformPorts =
    VoiceDictationPlatformPorts(
        audioSourceProvider = RaftIosVoiceDictationRecorderHost::currentAudioSourceOrNull,
        opusEncoderFactoryProvider = { null },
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

    override suspend fun start(
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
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
            }

        try {
            nativeRecorder.startCapture(listener)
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
