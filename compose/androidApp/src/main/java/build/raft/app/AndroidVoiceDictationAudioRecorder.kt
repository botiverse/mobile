package build.raft.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.VoiceDictationPlatformPorts
import build.raft.dictation.core.DICTATION_DEFAULT_SAMPLE_RATE_HZ
import build.raft.dictation.core.DICTATION_PCM16_BYTES_PER_SAMPLE
import build.raft.dictation.core.DictationAudioLevelMeter
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationCaptureProfile
import build.raft.dictation.core.DictationMicPermissionState
import build.raft.dictation.core.dictationChunkByteSize
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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

internal fun interface AndroidVoiceDictationPermissionRequester {
    suspend fun requestRecordAudioPermission(): AndroidRecordAudioPermissionOutcome
}

internal interface AndroidVoiceDictationPcmSource {
    val captureProfile: DictationCaptureProfile
        get() = DictationCaptureProfile.Raw

    fun startRecording(): Boolean
    fun read(buffer: ByteArray, offset: Int, size: Int): Int
    fun stopRecording() = stopAndRelease()
    fun stopAndRelease()
}

internal interface AndroidVoiceDictationAudioEffectHandle {
    fun enable(): Boolean
    fun release()
}

internal fun interface AndroidVoiceDictationPcmSourceFactory {
    fun create(sampleRateHz: Int, chunkBytes: Int): AndroidVoiceDictationPcmSource?

    fun create(
        sampleRateHz: Int,
        chunkBytes: Int,
        captureProfile: DictationCaptureProfile,
    ): AndroidVoiceDictationPcmSource? = create(sampleRateHz, chunkBytes)
}

internal fun androidVoiceDictationCandidateAudioSources(
    captureProfile: DictationCaptureProfile,
): IntArray =
    when (captureProfile) {
        DictationCaptureProfile.Raw ->
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
            )
        DictationCaptureProfile.VoiceProcessing ->
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
            )
    }

internal fun <T> selectAndroidVoiceDictationPcmSource(
    captureProfile: DictationCaptureProfile,
    tryOpenRecord: (audioSource: Int) -> Pair<T, Int>?,
    createNoiseSuppressor: (audioSessionId: Int) -> AndroidVoiceDictationAudioEffectHandle?,
    wrap: (
        record: T,
        noiseSuppressor: AndroidVoiceDictationAudioEffectHandle?,
        actualProfile: DictationCaptureProfile,
    ) -> AndroidVoiceDictationPcmSource,
): AndroidVoiceDictationPcmSource? {
    val sources = androidVoiceDictationCandidateAudioSources(captureProfile)
    for (audioSource in sources) {
        val opened = tryOpenRecord(audioSource) ?: continue
        val (record, audioSessionId) = opened
        val wantNoiseSuppressor =
            captureProfile == DictationCaptureProfile.VoiceProcessing &&
                (audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION ||
                    audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION)
        var attachedSuppressor: AndroidVoiceDictationAudioEffectHandle? = null
        if (wantNoiseSuppressor) {
            val effect = runCatching { createNoiseSuppressor(audioSessionId) }.getOrNull()
            if (effect != null) {
                val enabled = runCatching { effect.enable() }.getOrDefault(false)
                if (enabled) {
                    attachedSuppressor = effect
                } else {
                    runCatching { effect.release() }
                }
            }
        }
        val actualProfile =
            when {
                captureProfile == DictationCaptureProfile.Raw -> DictationCaptureProfile.Raw
                audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION -> DictationCaptureProfile.VoiceProcessing
                audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION && attachedSuppressor != null ->
                    DictationCaptureProfile.VoiceProcessing
                else -> DictationCaptureProfile.Raw
            }
        return wrap(record, attachedSuppressor, actualProfile)
    }
    return null
}

private class PlatformNoiseSuppressorHandle(
    private val effect: NoiseSuppressor,
) : AndroidVoiceDictationAudioEffectHandle {
    override fun enable(): Boolean =
        runCatching {
            effect.setEnabled(true)
            effect.enabled
        }.getOrDefault(false)

    override fun release() {
        runCatching { effect.release() }
    }
}

private const val ANDROID_AUDIO_RECORD_READ_SLICE_BYTES = 640

private class AudioRecordPcmSource(
    private val audioRecord: AudioRecord,
    private val noiseSuppressor: AndroidVoiceDictationAudioEffectHandle? = null,
    override val captureProfile: DictationCaptureProfile = DictationCaptureProfile.Raw,
) : AndroidVoiceDictationPcmSource {
    private val stateLock = Any()
    private var stopped = false
    private var released = false

    override fun startRecording(): Boolean =
        runCatching {
            audioRecord.startRecording()
            audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING
        }.getOrElse { false }

    override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
        // Read in ~20 ms slices (640 B @ 16 kHz PCM16 mono) instead of full 100 ms chunks so
        // `stop()` exits the blocking HAL read promptly without waiting for a full 100 ms fill.
        val sliceSize = minOf(size, ANDROID_AUDIO_RECORD_READ_SLICE_BYTES).coerceAtLeast(1)
        return audioRecord.read(buffer, offset, sliceSize)
    }

    override fun stopRecording() {
        synchronized(stateLock) {
            if (released || stopped) return
            stopped = true
            runCatching {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
        }
    }

    override fun stopAndRelease() {
        synchronized(stateLock) {
            if (released) return
            if (!stopped) {
                stopped = true
                runCatching {
                    if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.stop()
                    }
                }
            }
            released = true
            runCatching { noiseSuppressor?.release() }
            runCatching { audioRecord.release() }
        }
    }
}

private object DefaultAndroidVoiceDictationPcmSourceFactory : AndroidVoiceDictationPcmSourceFactory {
    override fun create(sampleRateHz: Int, chunkBytes: Int): AndroidVoiceDictationPcmSource? =
        create(sampleRateHz, chunkBytes, DictationCaptureProfile.Raw)

    @SuppressLint("MissingPermission")
    override fun create(
        sampleRateHz: Int,
        chunkBytes: Int,
        captureProfile: DictationCaptureProfile,
    ): AndroidVoiceDictationPcmSource? {
        val minBufferBytes =
            AudioRecord.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        if (minBufferBytes <= 0) return null
        val bufferSize = maxOf(minBufferBytes * 2, chunkBytes * 4)
        return selectAndroidVoiceDictationPcmSource(
            captureProfile = captureProfile,
            tryOpenRecord = { audioSource ->
                val candidate =
                    try {
                        AudioRecord(
                            audioSource,
                            sampleRateHz,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufferSize,
                        )
                    } catch (security: SecurityException) {
                        throw security
                    } catch (_: Throwable) {
                        null
                    }
                if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                    candidate to candidate.audioSessionId
                } else {
                    runCatching { candidate?.release() }
                    null
                }
            },
            createNoiseSuppressor = { audioSessionId ->
                if (!NoiseSuppressor.isAvailable()) {
                    null
                } else {
                    NoiseSuppressor.create(audioSessionId)?.let(::PlatformNoiseSuppressorHandle)
                }
            },
            wrap = { record, suppressor, actualProfile ->
                AudioRecordPcmSource(
                    audioRecord = record,
                    noiseSuppressor = suppressor,
                    captureProfile = actualProfile,
                )
            },
        )
    }
}

/**
 * Native Android PCM16 16 kHz mono microphone recorder for thin-client v2 composer voice dictation
 * (`#wg-mobile-sync:#334`), wired directly into `:dictation-core` via [VoiceDictationPlatformPorts].
 */
class AndroidVoiceDictationAudioRecorder internal constructor(
    private val permissionRequester: AndroidVoiceDictationPermissionRequester,
    private val sourceFactory: AndroidVoiceDictationPcmSourceFactory = DefaultAndroidVoiceDictationPcmSourceFactory,
    private val captureDispatcher: CoroutineDispatcher = Dispatchers.IO,
    override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
    private val logWarning: (String) -> Unit = { message -> RaftAppLog.w(LOG_TAG, message) },
    private val stopJoinTimeoutMs: Long = DEFAULT_STOP_JOIN_TIMEOUT_MS,
    private val hasRecordAudioPermissionProvider: () -> Boolean = { false },
    private val micPermissionStateProvider: () -> DictationMicPermissionState? = { null },
) : DictationAudioSource {

    constructor(appContext: Context) : this(
        permissionRequester = AndroidVoiceDictationPermissionRequester {
            AndroidRecordAudioPermissionBridge.requestRecordAudioPermissionOutcome(appContext.applicationContext)
        },
        sourceFactory = DefaultAndroidVoiceDictationPcmSourceFactory,
        captureDispatcher = Dispatchers.IO,
        hasRecordAudioPermissionProvider = {
            ContextCompat.checkSelfPermission(
                appContext.applicationContext,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        },
        micPermissionStateProvider = {
            AndroidRecordAudioPermissionBridge.recordAudioPermissionState(appContext.applicationContext)
        },
    )

    private class ActiveCapture(
        val source: AndroidVoiceDictationPcmSource,
        val stopRequested: AtomicBoolean = AtomicBoolean(false),
        val discardTail: AtomicBoolean = AtomicBoolean(false),
        val tailFlushed: CompletableDeferred<Unit> = CompletableDeferred(),
        var readJob: Job? = null,
    )

    private val lock = Any()
    private val captureScope = CoroutineScope(SupervisorJob() + captureDispatcher)
    private var activeCapture: ActiveCapture? = null
    private var pendingReleaseJob: Job? = null
    @Volatile
    private var lastActiveCaptureProfile: DictationCaptureProfile? = null

    override fun hasPermission(): Boolean =
        runCatching { hasRecordAudioPermissionProvider() }.getOrDefault(false)

    override fun micPermissionState(): DictationMicPermissionState? =
        runCatching { micPermissionStateProvider() }.getOrNull()

    override fun activeCaptureProfile(): DictationCaptureProfile? = lastActiveCaptureProfile

    override suspend fun start(
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
    ): DictationAudioStartResult = start(DictationCaptureProfile.Raw, onChunk)

    override suspend fun start(
        captureProfile: DictationCaptureProfile,
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
    ): DictationAudioStartResult {
        lastActiveCaptureProfile = null
        stopCapture(discardTail = true)
        awaitPendingRelease()

        val permissionOutcome =
            try {
                permissionRequester.requestRecordAudioPermission()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                logWarning("dictation_permission_error error=${error.javaClass.simpleName}")
                return DictationAudioStartResult.Failed(error.message)
            }

        when (permissionOutcome) {
            AndroidRecordAudioPermissionOutcome.Granted -> Unit
            AndroidRecordAudioPermissionOutcome.Denied -> return DictationAudioStartResult.PermissionDenied
            AndroidRecordAudioPermissionOutcome.NoForegroundActivity -> return DictationAudioStartResult.DeviceUnavailable
        }

        val chunkBytes = dictationChunkByteSize(sampleRateHz = sampleRateHz)
        val source =
            try {
                openSource(chunkBytes, captureProfile)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                return DictationAudioStartResult.PermissionDenied
            } catch (error: Throwable) {
                logWarning("dictation_audio_start_failed error=${error.javaClass.simpleName}")
                return DictationAudioStartResult.Failed(error.message)
            }

        if (source == null) {
            return DictationAudioStartResult.DeviceUnavailable
        }

        lastActiveCaptureProfile = source.captureProfile

        // Nothing suspends from here until activeCapture is set, so a cancellation cannot drop the source.
        val capture = ActiveCapture(source = source)
        val job =
            captureScope.launch(start = CoroutineStart.LAZY) {
                val chunkBuffer = ByteArray(chunkBytes)
                var filled = 0
                val audioLevelMeter = DictationAudioLevelMeter()
                try {
                    while (isActive && !capture.stopRequested.get()) {
                        val read =
                            try {
                                source.read(chunkBuffer, filled, chunkBytes - filled)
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
                    // Signal tail flush BEFORE blocking AudioRecord.release() IPC so DictationEngine
                    // can transmit {"deck":"stop"} immediately while HAL teardown finishes on IO.
                    capture.tailFlushed.complete(Unit)
                } finally {
                    capture.tailFlushed.complete(Unit)
                    source.stopAndRelease()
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
     * Opens the microphone, or returns null when it is unavailable. If the caller gets no source, the
     * created one is released here: `withContext` drops its result when start is cancelled before it
     * resumes, and [stop] cannot find a source that never became [activeCapture].
     */
    private suspend fun openSource(
        chunkBytes: Int,
        captureProfile: DictationCaptureProfile,
    ): AndroidVoiceDictationPcmSource? {
        var unowned: AndroidVoiceDictationPcmSource? = null
        try {
            val opened =
                withContext(captureDispatcher) {
                    val created = sourceFactory.create(sampleRateHz, chunkBytes, captureProfile) ?: return@withContext null
                    unowned = created
                    ensureActive()
                    if (created.startRecording()) created else null
                }
            if (opened != null) unowned = null
            return opened
        } finally {
            unowned?.let { source ->
                withContext(NonCancellable + captureDispatcher) { runCatching { source.stopAndRelease() } }
            }
        }
    }

    override suspend fun stop() {
        stopCapture(discardTail = false)
    }

    private suspend fun awaitPendingRelease() {
        val pending = synchronized(lock) { pendingReleaseJob.also { pendingReleaseJob = null } } ?: return
        runCatching { withTimeoutOrNull(STOP_FALLBACK_JOIN_TIMEOUT_MS) { pending.join() } }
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
            withContext(captureDispatcher) { previous.source.stopAndRelease() }
            previous.readJob?.cancel()
            runCatching { withTimeoutOrNull(joinTimeout) { previous.readJob?.join() } }
            return
        }
        withContext(captureDispatcher) { previous.source.stopRecording() }
        val flushed =
            withTimeoutOrNull(joinTimeout) {
                previous.tailFlushed.await()
                true
            } == true
        if (flushed) {
            val releaseJob = previous.readJob
            if (releaseJob != null && releaseJob.isActive) {
                synchronized(lock) {
                    pendingReleaseJob = releaseJob
                }
            }
            return
        }
        previous.discardTail.set(true)
        withContext(captureDispatcher) { previous.source.stopAndRelease() }
        previous.readJob?.cancel()
        runCatching { withTimeoutOrNull(STOP_FALLBACK_JOIN_TIMEOUT_MS) { previous.readJob?.join() } }
    }

    companion object {
        private const val LOG_TAG = "RaftVoiceDictation"
        private const val DEFAULT_STOP_JOIN_TIMEOUT_MS = 150L
        private const val STOP_FALLBACK_JOIN_TIMEOUT_MS = 100L

        fun createPlatformPorts(application: Application): VoiceDictationPlatformPorts {
            AndroidRecordAudioPermissionBridge.install(application)
            val recorder = AndroidVoiceDictationAudioRecorder(application.applicationContext)
            // Opus upload encoder (#wg-live:#39); used only when the permit's clientPolicy allows Opus.
            val opusEncoderFactory =
                AndroidMediaCodecOpusEncoderFactory(logWarning = { message -> RaftAppLog.w(LOG_TAG, message) })
            return VoiceDictationPlatformPorts(
                audioSourceProvider = { recorder },
                opusEncoderFactoryProvider = { opusEncoderFactory },
            )
        }
    }
}
