@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DICTATION_DEFAULT_SAMPLE_RATE_HZ
import build.raft.dictation.core.DICTATION_PCM16_BYTES_PER_SAMPLE
import build.raft.dictation.core.DictationAudioLevelMeter
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationMicPermissionState
import build.raft.dictation.core.dictationChunkByteSize
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.TargetDataLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Testable PCM16 mono audio line seam for Desktop JVM capture. */
@RaftCoreInternalApi
interface DesktopVoiceDictationPcmLine {
    fun openAndStart(bufferBytes: Int)
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
    fun stopRecording() = stopAndClose()
    fun stopAndClose()
}

@RaftCoreInternalApi
fun interface DesktopVoiceDictationLineFactory {
    fun create(format: AudioFormat): DesktopVoiceDictationPcmLine
}

private class TargetDataLineAdapter(
    private val line: TargetDataLine,
    private val format: AudioFormat,
) : DesktopVoiceDictationPcmLine {
    private val stateLock = Any()
    private var stopped = false
    private var closed = false

    override fun openAndStart(bufferBytes: Int) {
        line.open(format, bufferBytes)
        line.start()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        line.read(buffer, offset, length)

    override fun stopRecording() {
        synchronized(stateLock) {
            if (closed || stopped) return
            stopped = true
            // Stop capture without flush()/close() so an in-flight read() returns buffered tail bytes.
            runCatching { line.stop() }
        }
    }

    override fun stopAndClose() {
        synchronized(stateLock) {
            if (closed) return
            if (!stopped) {
                stopped = true
                runCatching { line.stop() }
            }
            closed = true
            runCatching { line.flush() }
            runCatching { line.close() }
        }
    }
}

/**
 * Desktop JVM PCM16 16 kHz signed little-endian mono audio recorder backed by
 * `javax.sound.sampled.AudioSystem.getTargetDataLine`.
 */
@RaftCoreInternalApi
class DesktopVoiceDictationAudioRecorder(
    private val lineFactory: DesktopVoiceDictationLineFactory =
        DesktopVoiceDictationLineFactory { format ->
            val line = AudioSystem.getTargetDataLine(format)
            TargetDataLineAdapter(line, format)
        },
    private val captureDispatcher: CoroutineDispatcher = Dispatchers.IO,
    override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
    private val stopJoinTimeoutMs: Long = DEFAULT_STOP_JOIN_TIMEOUT_MS,
) : DictationAudioSource {
    /** Desktop has no runtime mic permission model for dictation telemetry. */
    override fun micPermissionState(): DictationMicPermissionState = DictationMicPermissionState.Unsupported

    private class ActiveCapture(
        val line: DesktopVoiceDictationPcmLine,
        val stopRequested: AtomicBoolean = AtomicBoolean(false),
        val discardTail: AtomicBoolean = AtomicBoolean(false),
        var readJob: Job? = null,
    )

    private val lock = Any()
    private val captureScope = CoroutineScope(SupervisorJob() + captureDispatcher)
    private var activeCapture: ActiveCapture? = null

    override suspend fun start(
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
    ): DictationAudioStartResult {
        stopCapture(discardTail = true)

        val format =
            AudioFormat(
                sampleRateHz.toFloat(),
                16,
                1,
                true,
                false,
            )
        val chunkBytes = dictationChunkByteSize(sampleRateHz = sampleRateHz)
        val bufferBytes = chunkBytes * 4

        val line =
            try {
                openLine(format, bufferBytes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                return DictationAudioStartResult.PermissionDenied
            } catch (_: LineUnavailableException) {
                return DictationAudioStartResult.DeviceUnavailable
            } catch (_: IllegalArgumentException) {
                return DictationAudioStartResult.DeviceUnavailable
            } catch (error: Throwable) {
                return DictationAudioStartResult.Failed(error.message)
            }

        // Nothing suspends from here until activeCapture is set, so a cancellation cannot drop the line.
        val capture = ActiveCapture(line = line)
        val job =
            captureScope.launch(start = CoroutineStart.LAZY) {
                val chunkBuffer = ByteArray(chunkBytes)
                var filled = 0
                val audioLevelMeter = DictationAudioLevelMeter()
                try {
                    while (isActive && !capture.stopRequested.get()) {
                        val read =
                            try {
                                line.read(chunkBuffer, filled, chunkBytes - filled)
                            } catch (_: Throwable) {
                                -1
                            }
                        if (read <= 0) break
                        filled += read
                        if (filled >= chunkBytes) {
                            val emit = chunkBuffer.copyOf(chunkBytes)
                            filled = 0
                            if (capture.discardTail.get()) break
                            val visualLevel = audioLevelMeter.processPcm16Le(emit)
                            onChunk(emit, visualLevel)
                        }
                    }
                    val remainingEven = filled - (filled % DICTATION_PCM16_BYTES_PER_SAMPLE)
                    if (remainingEven > 0 && !capture.discardTail.get()) {
                        val tail = chunkBuffer.copyOf(remainingEven)
                        val visualLevel = audioLevelMeter.processPcm16Le(tail)
                        onChunk(tail, visualLevel)
                    }
                } finally {
                    line.stopAndClose()
                    synchronized(lock) {
                        if (activeCapture === capture) {
                            activeCapture = null
                        }
                    }
                }
            }

        synchronized(lock) {
            capture.readJob = job
            activeCapture = capture
        }
        job.start()

        return DictationAudioStartResult.Started
    }

    /**
     * Opens the microphone line. If the caller gets no line, the created one is closed here:
     * `withContext` drops its result when start is cancelled before it resumes, and [stop] cannot
     * find a line that never became [activeCapture].
     */
    private suspend fun openLine(format: AudioFormat, bufferBytes: Int): DesktopVoiceDictationPcmLine {
        var unowned: DesktopVoiceDictationPcmLine? = null
        try {
            val opened =
                withContext(captureDispatcher) {
                    val created = lineFactory.create(format)
                    unowned = created
                    ensureActive()
                    created.openAndStart(bufferBytes)
                    created
                }
            unowned = null
            return opened
        } finally {
            unowned?.let { line ->
                withContext(NonCancellable + captureDispatcher) { runCatching { line.stopAndClose() } }
            }
        }
    }

    override suspend fun stop() {
        stopCapture(discardTail = false)
    }

    private suspend fun stopCapture(discardTail: Boolean) {
        val previous =
            synchronized(lock) {
                activeCapture.also { activeCapture = null }
            } ?: return
        if (discardTail) {
            previous.discardTail.set(true)
        }
        previous.stopRequested.set(true)
        val joinTimeout = stopJoinTimeoutMs.coerceAtLeast(1L)
        if (discardTail) {
            previous.line.stopAndClose()
            previous.readJob?.cancel()
            runCatching { withTimeoutOrNull(joinTimeout) { previous.readJob?.join() } }
            return
        }
        previous.line.stopRecording()
        val joined =
            withTimeoutOrNull(joinTimeout) {
                previous.readJob?.join()
                true
            } == true
        if (!joined) {
            previous.discardTail.set(true)
            previous.line.stopAndClose()
            previous.readJob?.cancel()
            runCatching { withTimeoutOrNull(STOP_FALLBACK_JOIN_TIMEOUT_MS) { previous.readJob?.join() } }
        }
    }

    companion object {
        private const val DEFAULT_STOP_JOIN_TIMEOUT_MS = 500L
        private const val STOP_FALLBACK_JOIN_TIMEOUT_MS = 250L
    }
}

/** Public platform ports factory for `:desktopApp` (avoids requiring `@RaftCoreInternalApi` in desktop `Main`). */
object RaftDesktopVoiceDictationRecorderHost {
    fun createPlatformPorts(): VoiceDictationPlatformPorts {
        val recorder = DesktopVoiceDictationAudioRecorder()
        return VoiceDictationPlatformPorts(
            audioSourceProvider = { recorder },
            opusEncoderFactoryProvider = { null },
        )
    }
}
