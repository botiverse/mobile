package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Default v0 profile (`h264_1080_v1`) used only when Diagnostics ForceOn overrides a server without the capability. */
@RaftCoreInternalApi val DEFAULT_VIDEO_COMPRESSION_CAPABILITY: AttachmentVideoCompressionCapability =
    AttachmentVideoCompressionCapability(
        profile = "h264_1080_v1",
        maxLongSidePx = 1920,
        videoBitrate = 4_000_000,
        audioBitrate = 128_000,
        container = "mp4",
        videoCodec = "avc1",
        audioCodec = "mp4a.40.2",
    )

@RaftCoreInternalApi val VIDEO_COMPRESSION_KNOWN_PROFILES: Set<String> = setOf("h264_1080_v1")

/** Video containers eligible for client-side demux/compression (normalized MIME, no parameters). */
@RaftCoreInternalApi val VIDEO_COMPRESSIBLE_MIME_TYPES: Set<String> =
    setOf(
        "video/mp4",
        "video/x-m4v",
        "video/quicktime",
        "video/webm",
        "video/x-matroska",
        "video/3gpp",
    )

/** Overall bitrate allowance over target (VBR margin), matching web `VIDEO_BITRATE_MARGIN`. */
@RaftCoreInternalApi const val VIDEO_BITRATE_MARGIN: Double = 1.25

/** Skip encoding when estimated output is not under this fraction of the picked file size. */
@RaftCoreInternalApi const val VIDEO_MIN_SAVING_RATIO: Double = 0.9

/** Maximum output frame rate (faster sources are capped to 60 fps). */
@RaftCoreInternalApi const val VIDEO_MAX_FRAME_RATE: Int = 60

/** Key-frame interval in seconds (matching contract `h264_1080_v1`). */
@RaftCoreInternalApi const val VIDEO_KEY_FRAME_INTERVAL_SEC: Int = 2

/** No-progress watchdog timeout before failing open to original (`encode_stalled`). */
@RaftCoreInternalApi const val VIDEO_COMPRESS_STALL_TIMEOUT_MS: Long = 30_000L

/** Max age for orphaned temp compressed videos before opportunistic sweep removes them. */
@RaftCoreInternalApi const val VIDEO_SEND_TEMP_MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L

/** Effective runtime configuration of `video_send_compression_v0` after Diagnostics overrides. */
@RaftCoreInternalApi data class EffectiveVideoSendCompressionConfig(
    val enabled: Boolean,
    val capability: AttachmentVideoCompressionCapability?,
    /**
     * Only true when the server itself advertised `videoCompression` in `/upload-capabilities`.
     * Older servers strictly reject unknown `videoEncoding` fields with 400 `UPLOAD_INVALID_REQUEST`.
     */
    val declareVideoEncodingOnWire: Boolean,
)

/**
 * Resolves the effective `video_send_compression_v0` gate for both upload execution and UI.
 *
 * - Non-`ForceOn` (`Server` or non-entitled): [serverCapability] != null is the **sole**
 *   server-side enabler. Even if [serverFlagEnabled] is true, compressing without a server-
 *   advertised `videoCompression` capability would fall back to a hardcoded default profile and
 *   omit `videoEncoding` on the wire, so compression stays OFF until `/upload-capabilities`
 *   explicitly advertises `videoCompression`.
 * - Diagnostics `ForceOff` (entitled): disables compression even if the server advertises
 *   `videoCompression`.
 * - Diagnostics `ForceOn` (entitled): enables local compression with [serverCapability] or
 *   [DEFAULT_VIDEO_COMPRESSION_CAPABILITY], while keeping [declareVideoEncodingOnWire] strictly
 *   tied to `serverCapability != null` so older servers never reject the create body with 400.
 */
@RaftCoreInternalApi fun resolveEffectiveVideoSendCompression(
    serverCapability: AttachmentVideoCompressionCapability?,
    @Suppress("UNUSED_PARAMETER")
    serverFlagEnabled: Boolean = serverCapability != null,
    scope: DiagnosticFeatureFlagScope? = null,
    overrideRegistry: DiagnosticFeatureFlagOverrideRegistry = ProcessDiagnosticFeatureFlagOverrides.registry,
    recordDecision: Boolean = true,
): EffectiveVideoSendCompressionConfig {
    // Non-ForceOn compression requires the server-advertised `videoCompression` capability
    // (never fall back to DEFAULT_VIDEO_COMPRESSION_CAPABILITY outside Diagnostics ForceOn).
    val serverEffective = serverCapability != null
    val finalEffective =
        if (recordDecision && scope != null && scope.isValidFor(DiagnosticFeatureFlagScopeKind.ServerExact)) {
            overrideRegistry.decide(
                key = VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY,
                serverEffective = serverEffective,
                scope = scope,
            ).finalEffective
        } else {
            val snapshot = overrideRegistry.snapshot(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY)
            when {
                snapshot.entitled && snapshot.mode == DiagnosticFeatureFlagOverrideMode.ForceOff -> false
                snapshot.entitled && snapshot.mode == DiagnosticFeatureFlagOverrideMode.ForceOn -> true
                else -> serverEffective
            }
        }
    if (!finalEffective) {
        return EffectiveVideoSendCompressionConfig(
            enabled = false,
            capability = null,
            declareVideoEncodingOnWire = false,
        )
    }
    return EffectiveVideoSendCompressionConfig(
        enabled = true,
        capability = serverCapability ?: DEFAULT_VIDEO_COMPRESSION_CAPABILITY,
        declareVideoEncodingOnWire = serverCapability != null,
    )
}

@RaftCoreInternalApi enum class VideoSourceCodec {
    AVC,
    HEVC,
    VP8,
    VP9,
    AV1,
    OTHER,
}

@RaftCoreInternalApi data class VideoTrackFacts(
    val codec: VideoSourceCodec,
    /** Displayed dimensions after applying rotation / pixel aspect. */
    val width: Int,
    val height: Int,
    /** True for HLG/PQ transfer or BT.2020 color primaries. */
    val hdr: Boolean = false,
    /** Average frames per second, or null when unavailable. */
    val frameRate: Double? = null,
)

@RaftCoreInternalApi data class AudioTrackFacts(
    /** Normalized codec name (`"aac"` for AAC-LC, otherwise codec/MIME name). */
    val codec: String,
    /** Average bits/s, or null when unavailable. */
    val bitrate: Int? = null,
    val channels: Int = 2,
)

/** Metadata probed from a video file without decoding any frames. */
@RaftCoreInternalApi data class VideoSourceFacts(
    val sizeBytes: Long,
    val durationSec: Double,
    val video: VideoTrackFacts?,
    val audio: AudioTrackFacts?,
    /**
     * True when the platform demuxer reported zero audio tracks yet the container itself declares
     * an audio track (e.g. `mp3`-in-`mp4` with `hdlr='soun'` on iOS where AVFoundation returns 0
     * `AVMediaTypeAudio` tracks). Forces fail-open upload of the original file instead of a muted
     * re-encode.
     */
    val containerHasUnreadableAudioTrack: Boolean = false,
)

@RaftCoreInternalApi sealed interface VideoAudioPlan {
    data object None : VideoAudioPlan
    /** AAC within the profile: copy packets without re-encoding. */
    data object Passthrough : VideoAudioPlan
    data class Encode(val bitrate: Int, val channels: Int) : VideoAudioPlan
}

@RaftCoreInternalApi sealed interface VideoCompressPlan {
    data class Original(val reason: String) : VideoCompressPlan
    data class Encode(
        val width: Int,
        val height: Int,
        val bitrate: Int,
        val frameRate: Int? = null,
        val audio: VideoAudioPlan,
        val estimatedBytes: Long,
    ) : VideoCompressPlan
}

/** Composer chip progress while a video is waiting for or running client-side compression. */
sealed interface VideoCompressionUiProgress {
    data object Queued : VideoCompressionUiProgress
    data class Compressing(val percent: Int) : VideoCompressionUiProgress
}

@RaftCoreInternalApi fun normalizedVideoUploadMime(mimeType: String?): String =
    mimeType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        ?: "application/octet-stream"

@RaftCoreInternalApi fun isVideoUploadMime(mimeType: String?): Boolean =
    normalizedVideoUploadMime(mimeType).startsWith("video/")

@RaftCoreInternalApi fun isCompressibleVideoMime(mimeType: String?): Boolean =
    normalizedVideoUploadMime(mimeType) in VIDEO_COMPRESSIBLE_MIME_TYPES

@RaftCoreInternalApi fun isKnownVideoCompressionProfile(
    capability: AttachmentVideoCompressionCapability,
): Boolean =
    capability.profile in VIDEO_COMPRESSION_KNOWN_PROFILES &&
        capability.container == "mp4" &&
        capability.videoCodec.startsWith("avc1") &&
        capability.audioCodec == "mp4a.40.2" &&
        capability.maxLongSidePx > 0 &&
        capability.videoBitrate > 0 &&
        capability.audioBitrate > 0

/** Replaces the last extension with `.mp4` (`IMG_0042.MOV` -> `IMG_0042.mp4`, `clip` -> `clip.mp4`). */
@RaftCoreInternalApi fun compressedVideoFileName(originalFileName: String): String {
    val trimmed = originalFileName.trim().ifEmpty { "video" }
    val dot = trimmed.lastIndexOf('.')
    val base = if (dot > 0) trimmed.substring(0, dot) else trimmed
    return "$base.mp4"
}

private fun roundToEvenDimension(value: Double): Int =
    max(2, 2 * (value / 2.0).roundToInt())

/** Caps the long side at [maxLongSidePx], preserves aspect ratio, never upscales, both sides even. */
@RaftCoreInternalApi fun compressedVideoDimensions(
    width: Int,
    height: Int,
    maxLongSidePx: Int,
): Pair<Int, Int> {
    val longSide = max(width, height).toDouble()
    val scale = min(1.0, maxLongSidePx.toDouble() / longSide)
    return roundToEvenDimension(width * scale) to roundToEvenDimension(height * scale)
}

private fun planAudio(
    audio: AudioTrackFacts?,
    capability: AttachmentVideoCompressionCapability,
): VideoAudioPlan {
    if (audio == null) return VideoAudioPlan.None
    val normalizedCodec = audio.codec.trim().lowercase()
    val bitrateOk = audio.bitrate == null || audio.bitrate <= capability.audioBitrate * VIDEO_BITRATE_MARGIN
    if (normalizedCodec == "aac" && bitrateOk) {
        return VideoAudioPlan.Passthrough
    }
    return VideoAudioPlan.Encode(
        bitrate = capability.audioBitrate,
        channels = audio.channels.coerceIn(1, 2),
    )
}

/**
 * Normalizes a source audio track's sample rate to a universally supported AAC-LC target rate
 * (`48000.0` or `44100.0`):
 * - Non-positive, non-finite, or missing rates fall back to `44100.0`.
 * - Rates `>= 48000.0 Hz` clamp to `48000.0`.
 * - All lower rates (`< 48000.0 Hz`, including 8 kHz, 16 kHz, 22.05 kHz, 24 kHz, and 32 kHz)
 *   normalize to `44100.0`.
 *
 * Apple's CoreAudio AAC-LC encoder at 128 kbps rejects low sample rates such as 8 kHz and 16 kHz
 * (`AVAssetWriter` error `-11861` / `OSStatus -12651`), while 44.1 kHz and 48 kHz are universally
 * supported on iOS and Android across mono and stereo 128 kbps AAC-LC (verified in the
 * `#wg-mobile-sync:#545` Swift harness on 8 kHz and 16 kHz PCM).
 */
@RaftCoreInternalApi fun normalizeAacTargetSampleRate(sourceSampleRate: Double?): Double {
    if (sourceSampleRate == null || !sourceSampleRate.isFinite() || sourceSampleRate <= 0.0) {
        return 44100.0
    }
    if (sourceSampleRate >= 48000.0) {
        return 48000.0
    }
    return 44100.0
}

/**
 * Pure compression decision matching web `packages/web/src/utils/videoCompressPlan.ts`:
 * runs before decoding any frames and decides either [VideoCompressPlan.Original] (with reason)
 * or [VideoCompressPlan.Encode] with target dimensions, bitrates, and audio plan.
 */
@RaftCoreInternalApi fun planVideoCompression(
    facts: VideoSourceFacts,
    capability: AttachmentVideoCompressionCapability,
    allowHdr: Boolean = false,
): VideoCompressPlan {
    if (facts.containerHasUnreadableAudioTrack) {
        return VideoCompressPlan.Original("unreadable_audio_track")
    }
    val video = facts.video
    if (
        video == null ||
        video.codec == VideoSourceCodec.OTHER ||
        facts.sizeBytes <= 0L ||
        !(facts.durationSec > 0.0) ||
        video.width <= 0 ||
        video.height <= 0
    ) {
        return VideoCompressPlan.Original("unsupported_input")
    }
    if (video.hdr && !allowHdr) {
        return VideoCompressPlan.Original("hdr_source")
    }
    val longSide = max(video.width, video.height)
    val overallBitrate = (facts.sizeBytes.toDouble() * 8.0) / facts.durationSec
    val audioIsAacOrNone = facts.audio == null || facts.audio.codec.trim().equals("aac", ignoreCase = true)
    if (
        video.codec == VideoSourceCodec.AVC &&
        audioIsAacOrNone &&
        longSide <= capability.maxLongSidePx &&
        overallBitrate <= capability.videoBitrate.toDouble() * VIDEO_BITRATE_MARGIN
    ) {
        return VideoCompressPlan.Original("already_small")
    }
    val audioPlan = planAudio(facts.audio, capability)
    val audioBitrate =
        when (audioPlan) {
            VideoAudioPlan.None -> 0
            VideoAudioPlan.Passthrough -> facts.audio?.bitrate ?: capability.audioBitrate
            is VideoAudioPlan.Encode -> audioPlan.bitrate
        }
    val estimatedBytes = ceil(((capability.videoBitrate.toDouble() + audioBitrate.toDouble()) * facts.durationSec) / 8.0).toLong()
    if (estimatedBytes >= facts.sizeBytes.toDouble() * VIDEO_MIN_SAVING_RATIO) {
        return VideoCompressPlan.Original("not_smaller")
    }
    val (targetWidth, targetHeight) = compressedVideoDimensions(video.width, video.height, capability.maxLongSidePx)
    val cappedFrameRate =
        video.frameRate
            ?.takeIf { it > VIDEO_MAX_FRAME_RATE.toDouble() }
            ?.let { VIDEO_MAX_FRAME_RATE }
    return VideoCompressPlan.Encode(
        width = targetWidth,
        height = targetHeight,
        bitrate = capability.videoBitrate,
        frameRate = cappedFrameRate,
        audio = audioPlan,
        estimatedBytes = estimatedBytes,
    )
}

@RaftCoreInternalApi sealed interface PlatformVideoCompressOutput {
    data class Compressed(
        val fileRef: String,
        val sizeBytes: Long,
    ) : PlatformVideoCompressOutput

    data class FallbackOriginal(
        val reason: String,
    ) : PlatformVideoCompressOutput
}

/** Platform-specific video metadata probe, H.264/AAC MP4 encoder, and temp-file storage. */
@RaftCoreInternalApi interface RaftPlatformVideoCompressor {
    val isAvailable: Boolean

    suspend fun inspect(file: PlatformFile): VideoSourceFacts?

    suspend fun compress(
        file: PlatformFile,
        plan: VideoCompressPlan.Encode,
        onProgress: (percent: Int) -> Unit,
    ): PlatformVideoCompressOutput

    suspend fun tempFileExists(fileRef: String): Boolean

    fun deleteTempFile(fileRef: String)

    fun sweepOrphanedTempFiles(keepFileRefs: Set<String>, maxAgeMillis: Long)
}

/** No-op fallback compressor for unsupported platforms or tests without an encoder. */
@RaftCoreInternalApi open class NoOpPlatformVideoCompressor : RaftPlatformVideoCompressor {
    override val isAvailable: Boolean = false
    override suspend fun inspect(file: PlatformFile): VideoSourceFacts? = null
    override suspend fun compress(
        file: PlatformFile,
        plan: VideoCompressPlan.Encode,
        onProgress: (percent: Int) -> Unit,
    ): PlatformVideoCompressOutput = PlatformVideoCompressOutput.FallbackOriginal("no_encoder")

    override suspend fun tempFileExists(fileRef: String): Boolean = false
    override fun deleteTempFile(fileRef: String) = Unit
    override fun sweepOrphanedTempFiles(keepFileRefs: Set<String>, maxAgeMillis: Long) = Unit
}

@RaftCoreInternalApi object RaftSharedPlatformVideoCompressorProvider {
    private val lock = SynchronizedObject()
    private var appScopeFactory: (() -> RaftPlatformVideoCompressor)? = null
    private var cachedDefault: RaftPlatformVideoCompressor? = null

    fun installAppScopeCompressor(factory: () -> RaftPlatformVideoCompressor) {
        synchronized(lock) {
            appScopeFactory = factory
            cachedDefault = null
        }
    }

    fun current(): RaftPlatformVideoCompressor =
        synchronized(lock) {
            cachedDefault ?: (appScopeFactory?.invoke() ?: createDefaultPlatformVideoCompressor()).also {
                cachedDefault = it
            }
        }
}

@RaftCoreInternalApi expect fun createDefaultPlatformVideoCompressor(): RaftPlatformVideoCompressor

@RaftCoreInternalApi data class VideoSendPreparedResult(
    val uploadFile: PlatformFile,
    /** Value to send in `videoEncoding` wire field (`"client_compressed"` | `"original"`), or null if not declared. */
    val videoEncodingForWire: String? = null,
    /** Effective local decision (`"client_compressed"` | `"original"`), or null when flag OFF / non-video. */
    val effectiveEncoding: String? = null,
    val originalReason: String? = null,
    val profile: String? = null,
    val inputSizeBytes: Long? = null,
    val outputSizeBytes: Long? = null,
    val compressMs: Long? = null,
    /** Managed temp output ref when [uploadFile] is a compressed output; null otherwise. */
    val tempFileRef: String? = null,
    /**
     * True when a Retry discovered the previously compressed temp file had been evicted (`slock#19299`)
     * and had to re-compress or fall back: callers must mint a fresh `clientRequestId` and drop any
     * stale chunked resume key so two encodes are never stitched together.
     */
    val tempFileMissingOnRetry: Boolean = false,
    /** True when BOTH the evicted temp compressed file AND the original picked file are unreadable. */
    val originalUnreadableError: Boolean = false,
)

private data class TrackedVideoTempOutput(
    val decisionKey: String,
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val outputFileRef: String,
    val outputSizeBytes: Long,
    val outputFileName: String,
    val profile: String,
    val inputSizeBytes: Long,
    val createdAtMs: Long,
)

private data class CachedVideoDecision(
    val decisionKey: String,
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val profile: String,
    val encoding: String,
    val originalReason: String?,
    val outputFile: PlatformFile,
    val inputSizeBytes: Long,
    val outputSizeBytes: Long,
    val tempFileRef: String?,
)

private class VideoCompressStallCancellation : CancellationException("video compression stalled")

/**
 * Coordinates client-side H.264 video compression before upload:
 * - Strictly gated by [EffectiveVideoSendCompressionConfig.enabled] (zero work when OFF).
 * - Serializes encodes one at a time (emitting [VideoCompressionUiProgress.Queued] while waiting).
 * - Applies pre-encode threshold planning and post-encode size-reduction guard (`output < input`).
 * - Fails open to the original file on encoder failure, unsupported input, HDR, or 30 s stall.
 * - Caches per-attachment decisions so retries reuse the same compressed bytes for chunked resume.
 * - Recovers cleanly when a temp compressed file is evicted before Retry (`slock#19299`), flagging
 *   [VideoSendPreparedResult.tempFileMissingOnRetry] so the caller mints a fresh `clientRequestId`.
 * - Tracks temp files per `(environmentId, accountId, serverId)` and deletes them on completion,
 *   cancellation/removal, sign-out (`slock#19331`), or server-access loss.
 */
@RaftCoreInternalApi class VideoSendCompressionCoordinator(
    private val compressorProvider: () -> RaftPlatformVideoCompressor = RaftSharedPlatformVideoCompressorProvider::current,
    private val nowMillis: () -> Long = ::defaultNowMillis,
    private val stallTimeoutMs: Long = VIDEO_COMPRESS_STALL_TIMEOUT_MS,
    private val stallCheckIntervalMs: Long = 5_000L,
    private val delayMillis: suspend (Long) -> Unit = ::delay,
) {
    private val encodeMutex = Mutex()
    private val stateLock = SynchronizedObject()
    private val decisionsByKey = LinkedHashMap<String, CachedVideoDecision>()
    private val tempOutputsByRef = LinkedHashMap<String, TrackedVideoTempOutput>()

    suspend fun prepareForUpload(
        file: PlatformFile,
        config: EffectiveVideoSendCompressionConfig,
        decisionKey: String? = null,
        environmentId: String = "",
        accountId: String = "",
        serverId: String = "",
        sendOriginal: Boolean = false,
        onProgress: (VideoCompressionUiProgress?) -> Unit = {},
        isOriginalReadable: (suspend (PlatformFile) -> Boolean)? = null,
    ): VideoSendPreparedResult {
        if (!config.enabled || config.capability == null || !isVideoUploadMime(file.mimeType)) {
            return VideoSendPreparedResult(uploadFile = file)
        }
        val capability = config.capability
        val wireEncodingFor: (String) -> String? = { encoding ->
            if (config.declareVideoEncodingOnWire) encoding else null
        }
        val cleanKey = decisionKey?.trim()?.takeIf { it.isNotEmpty() }
        val cleanEnv = environmentId.normalizedEnvironmentId()
        val cleanAccount = accountId.trim()
        val cleanServer = serverId.trim()
        val compressor = compressorProvider()

        var retryingAfterEviction = false

        // 1. Check cached decision for retries of the same picked attachment.
        val cached = cleanKey?.let { synchronized(stateLock) { decisionsByKey[it] } }
        if (cached != null && !sendOriginal) {
            val cachedTempRef = cached.tempFileRef
            if (cached.encoding == ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED && cachedTempRef != null) {
                val stillExists = runCatchingPreservingCancellation { compressor.tempFileExists(cachedTempRef) }.getOrDefault(false)
                if (stillExists) {
                    return VideoSendPreparedResult(
                        uploadFile = cached.outputFile,
                        videoEncodingForWire = wireEncodingFor(ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED),
                        effectiveEncoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
                        originalReason = null,
                        profile = cached.profile,
                        inputSizeBytes = cached.inputSizeBytes,
                        outputSizeBytes = cached.outputSizeBytes,
                        compressMs = null,
                        tempFileRef = cachedTempRef,
                        tempFileMissingOnRetry = false,
                    )
                }
                // #19299: Temp compressed output was evicted before Retry. Drop stale state and
                // re-compress (or fall back to original) under a fresh clientRequestId.
                synchronized(stateLock) {
                    decisionsByKey.remove(cleanKey)
                    tempOutputsByRef.remove(cachedTempRef)
                }
                runCatching { compressor.deleteTempFile(cachedTempRef) }
                retryingAfterEviction = true
                if (isOriginalReadable != null) {
                    val sourceReadable = runCatchingPreservingCancellation { isOriginalReadable(file) }.getOrDefault(false)
                    if (!sourceReadable) {
                        return VideoSendPreparedResult(
                            uploadFile = file,
                            videoEncodingForWire = null,
                            effectiveEncoding = null,
                            profile = capability.profile,
                            inputSizeBytes = file.sizeBytes,
                            tempFileMissingOnRetry = true,
                            originalUnreadableError = true,
                        )
                    }
                }
            } else if (cached.encoding == ATTACHMENT_VIDEO_ENCODING_ORIGINAL && cached.profile == capability.profile) {
                return VideoSendPreparedResult(
                    uploadFile = file,
                    videoEncodingForWire = wireEncodingFor(ATTACHMENT_VIDEO_ENCODING_ORIGINAL),
                    effectiveEncoding = ATTACHMENT_VIDEO_ENCODING_ORIGINAL,
                    originalReason = cached.originalReason,
                    profile = cached.profile,
                    inputSizeBytes = cached.inputSizeBytes,
                    outputSizeBytes = cached.outputSizeBytes,
                    compressMs = null,
                    tempFileRef = null,
                    tempFileMissingOnRetry = false,
                )
            }
        }

        fun originalResult(
            reason: String,
            inputBytes: Long? = file.sizeBytes,
            compressMs: Long? = null,
            cacheDecision: Boolean = true,
        ): VideoSendPreparedResult {
            if (cacheDecision && cleanKey != null && !sendOriginal) {
                synchronized(stateLock) {
                    decisionsByKey[cleanKey] =
                        CachedVideoDecision(
                            decisionKey = cleanKey,
                            environmentId = cleanEnv,
                            accountId = cleanAccount,
                            serverId = cleanServer,
                            profile = capability.profile,
                            encoding = ATTACHMENT_VIDEO_ENCODING_ORIGINAL,
                            originalReason = reason,
                            outputFile = file,
                            inputSizeBytes = inputBytes ?: 0L,
                            outputSizeBytes = inputBytes ?: 0L,
                            tempFileRef = null,
                        )
                }
            }
            return VideoSendPreparedResult(
                uploadFile = file,
                videoEncodingForWire = wireEncodingFor(ATTACHMENT_VIDEO_ENCODING_ORIGINAL),
                effectiveEncoding = ATTACHMENT_VIDEO_ENCODING_ORIGINAL,
                originalReason = reason,
                profile = capability.profile,
                inputSizeBytes = inputBytes,
                outputSizeBytes = inputBytes,
                compressMs = compressMs,
                tempFileRef = null,
                tempFileMissingOnRetry = retryingAfterEviction,
            )
        }

        if (!isKnownVideoCompressionProfile(capability)) {
            return originalResult("unknown_profile", cacheDecision = false)
        }
        if (sendOriginal) {
            return originalResult("user_choice", cacheDecision = false)
        }
        if (!isCompressibleVideoMime(file.mimeType)) {
            return originalResult("unsupported_input")
        }
        if (!compressor.isAvailable) {
            return originalResult("no_encoder", cacheDecision = false)
        }

        currentCoroutineContext().ensureActive()
        if (encodeMutex.isLocked) {
            onProgress(VideoCompressionUiProgress.Queued)
        }
        encodeMutex.lock()
        val startedAt = nowMillis()
        try {
            currentCoroutineContext().ensureActive()
            onProgress(VideoCompressionUiProgress.Compressing(0))
            val facts =
                try {
                    compressor.inspect(file)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
            if (facts == null) {
                return originalResult(
                    reason = "demux_failed",
                    compressMs = (nowMillis() - startedAt).coerceAtLeast(0L),
                )
            }
            val plan = planVideoCompression(facts, capability)
            if (plan is VideoCompressPlan.Original) {
                return originalResult(
                    reason = plan.reason,
                    inputBytes = facts.sizeBytes,
                    compressMs = (nowMillis() - startedAt).coerceAtLeast(0L),
                )
            }
            val encodePlan = plan as VideoCompressPlan.Encode
            val output =
                runWithStallWatchdog(
                    compressor = compressor,
                    file = file,
                    plan = encodePlan,
                    onProgress = { pct -> onProgress(VideoCompressionUiProgress.Compressing(pct.coerceIn(0, 99))) },
                )
            val elapsedMs = (nowMillis() - startedAt).coerceAtLeast(0L)
            return when (output) {
                is PlatformVideoCompressOutput.FallbackOriginal ->
                    // Caching `encode_error` / `encode_stalled` fallback per draft item is
                    // intentional: retries keep byte-identical original payload identity for
                    // chunked upload resume keys and fail fast instead of hanging or re-failing
                    // the user's retry again.
                    originalResult(
                        reason = output.reason,
                        inputBytes = facts.sizeBytes,
                        compressMs = elapsedMs,
                    )
                is PlatformVideoCompressOutput.Compressed -> {
                    // Post-encode size guard: never upload a compressed video that is not smaller.
                    if (output.sizeBytes <= 0L || output.sizeBytes >= facts.sizeBytes) {
                        runCatching { compressor.deleteTempFile(output.fileRef) }
                        originalResult(
                            reason = "not_smaller",
                            inputBytes = facts.sizeBytes,
                            compressMs = elapsedMs,
                        )
                    } else {
                        val compressedName = compressedVideoFileName(file.fileName)
                        val compressedFile =
                            file.copy(
                                fileName = compressedName,
                                mimeType = "video/mp4",
                                sizeBytes = output.sizeBytes,
                                bytes = ByteArray(0),
                                fileRef = output.fileRef,
                            )
                        val keepRefs =
                            synchronized(stateLock) {
                                val effectiveKey = cleanKey ?: output.fileRef
                                tempOutputsByRef[output.fileRef] =
                                    TrackedVideoTempOutput(
                                        decisionKey = effectiveKey,
                                        environmentId = cleanEnv,
                                        accountId = cleanAccount,
                                        serverId = cleanServer,
                                        outputFileRef = output.fileRef,
                                        outputSizeBytes = output.sizeBytes,
                                        outputFileName = compressedName,
                                        profile = capability.profile,
                                        inputSizeBytes = facts.sizeBytes,
                                        createdAtMs = nowMillis(),
                                    )
                                if (cleanKey != null) {
                                    decisionsByKey[cleanKey] =
                                        CachedVideoDecision(
                                            decisionKey = cleanKey,
                                            environmentId = cleanEnv,
                                            accountId = cleanAccount,
                                            serverId = cleanServer,
                                            profile = capability.profile,
                                            encoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
                                            originalReason = null,
                                            outputFile = compressedFile,
                                            inputSizeBytes = facts.sizeBytes,
                                            outputSizeBytes = output.sizeBytes,
                                            tempFileRef = output.fileRef,
                                        )
                                }
                                tempOutputsByRef.keys.toSet()
                            }
                        runCatching { compressor.sweepOrphanedTempFiles(keepRefs, VIDEO_SEND_TEMP_MAX_AGE_MS) }
                        VideoSendPreparedResult(
                            uploadFile = compressedFile,
                            videoEncodingForWire = wireEncodingFor(ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED),
                            effectiveEncoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
                            originalReason = null,
                            profile = capability.profile,
                            inputSizeBytes = facts.sizeBytes,
                            outputSizeBytes = output.sizeBytes,
                            compressMs = elapsedMs,
                            tempFileRef = output.fileRef,
                            tempFileMissingOnRetry = retryingAfterEviction,
                        )
                    }
                }
            }
        } finally {
            onProgress(null)
            encodeMutex.unlock()
        }
    }

    private suspend fun runWithStallWatchdog(
        compressor: RaftPlatformVideoCompressor,
        file: PlatformFile,
        plan: VideoCompressPlan.Encode,
        onProgress: (Int) -> Unit,
    ): PlatformVideoCompressOutput {
        if (stallTimeoutMs <= 0L) {
            return try {
                compressor.compress(file, plan, onProgress)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                PlatformVideoCompressOutput.FallbackOriginal("encode_error")
            }
        }
        val progressLock = SynchronizedObject()
        var lastProgressAt = nowMillis()
        var stalled = false
        return try {
            coroutineScope {
                var result: PlatformVideoCompressOutput = PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                val encodeJob =
                    launch {
                        result =
                            try {
                                compressor.compress(file, plan) { pct ->
                                    synchronized(progressLock) { lastProgressAt = nowMillis() }
                                    onProgress(pct)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                            }
                    }
                val watchdog =
                    launch {
                        val step = min(stallCheckIntervalMs.coerceAtLeast(10L), stallTimeoutMs)
                        while (encodeJob.isActive) {
                            delayMillis(step)
                            val idle = synchronized(progressLock) { nowMillis() - lastProgressAt }
                            if (idle >= stallTimeoutMs && encodeJob.isActive) {
                                stalled = true
                                encodeJob.cancel(VideoCompressStallCancellation())
                                break
                            }
                        }
                    }
                try {
                    encodeJob.join()
                } finally {
                    watchdog.cancel()
                }
                if (stalled) {
                    PlatformVideoCompressOutput.FallbackOriginal("encode_stalled")
                } else {
                    result
                }
            }
        } catch (cancelled: CancellationException) {
            if (stalled) {
                PlatformVideoCompressOutput.FallbackOriginal("encode_stalled")
            } else {
                throw cancelled
            }
        }
    }

    /**
     * Releases any tracked compressed temp file and cached decision once an upload completes, is
     * explicitly cancelled/removed by the user, or is discarded. Never throws.
     */
    fun release(decisionKey: String? = null, tempFileRef: String? = null) {
        val cleanKey = decisionKey?.trim()?.takeIf { it.isNotEmpty() }
        val cleanRef = tempFileRef?.trim()?.takeIf { it.isNotEmpty() }
        val refsToDelete = LinkedHashSet<String>()
        synchronized(stateLock) {
            if (cleanKey != null) {
                decisionsByKey.remove(cleanKey)?.tempFileRef?.let { refsToDelete += it }
                val matchingRefs = tempOutputsByRef.values.filter { it.decisionKey == cleanKey }.map { it.outputFileRef }
                matchingRefs.forEach { ref ->
                    tempOutputsByRef.remove(ref)
                    refsToDelete += ref
                }
            }
            if (cleanRef != null) {
                tempOutputsByRef.remove(cleanRef)
                refsToDelete += cleanRef
            }
        }
        val compressor = runCatching { compressorProvider() }.getOrNull() ?: return
        refsToDelete.forEach { ref -> runCatching { compressor.deleteTempFile(ref) } }
    }

    /**
     * Sign-out / account-switch cleanup (`slock#19331`):
     * - When [accountId] is non-blank: removes temp files & decisions owned by that account (within
     *   [environmentId] if non-blank) plus any unowned entries (`accountId.isBlank()`); other
     *   accounts' entries stay untouched.
     * - When [accountId] is null/blank: removes only unowned entries so another signed-in account's
     *   files are never dropped.
     */
    fun purgeForAccount(environmentId: String?, accountId: String?): Int {
        val cleanEnv = environmentId?.normalizedEnvironmentId()?.takeIf { it.isNotEmpty() }
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() }
        fun shouldDrop(entryEnv: String, entryAccount: String): Boolean =
            when {
                entryAccount.isBlank() -> true
                cleanAccount == null -> false
                else ->
                    entryAccount == cleanAccount &&
                        (cleanEnv == null || entryEnv.isBlank() || entryEnv == cleanEnv)
            }
        val refsToDelete = LinkedHashSet<String>()
        synchronized(stateLock) {
            val dropDecisionKeys =
                decisionsByKey.values
                    .filter { shouldDrop(it.environmentId, it.accountId) }
                    .map { it.decisionKey }
            dropDecisionKeys.forEach { key ->
                decisionsByKey.remove(key)?.tempFileRef?.let { refsToDelete += it }
            }
            val dropRefs =
                tempOutputsByRef.values
                    .filter { shouldDrop(it.environmentId, it.accountId) }
                    .map { it.outputFileRef }
            dropRefs.forEach { ref ->
                tempOutputsByRef.remove(ref)
                refsToDelete += ref
            }
        }
        val compressor = runCatching { compressorProvider() }.getOrNull()
        if (compressor != null) {
            refsToDelete.forEach { ref -> runCatching { compressor.deleteTempFile(ref) } }
        }
        return refsToDelete.size
    }

    /** Server access lost cleanup: drops temp files & decisions for [serverId] (and [accountId] if given). */
    fun purgeForServer(serverId: String, accountId: String?): Int {
        val cleanServer = serverId.trim()
        if (cleanServer.isEmpty()) return 0
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() }
        fun shouldDrop(entryServer: String, entryAccount: String): Boolean =
            entryServer == cleanServer &&
                (cleanAccount == null || entryAccount.isBlank() || entryAccount == cleanAccount)
        val refsToDelete = LinkedHashSet<String>()
        synchronized(stateLock) {
            val dropDecisionKeys =
                decisionsByKey.values
                    .filter { shouldDrop(it.serverId, it.accountId) }
                    .map { it.decisionKey }
            dropDecisionKeys.forEach { key ->
                decisionsByKey.remove(key)?.tempFileRef?.let { refsToDelete += it }
            }
            val dropRefs =
                tempOutputsByRef.values
                    .filter { shouldDrop(it.serverId, it.accountId) }
                    .map { it.outputFileRef }
            dropRefs.forEach { ref ->
                tempOutputsByRef.remove(ref)
                refsToDelete += ref
            }
        }
        val compressor = runCatching { compressorProvider() }.getOrNull()
        if (compressor != null) {
            refsToDelete.forEach { ref -> runCatching { compressor.deleteTempFile(ref) } }
        }
        return refsToDelete.size
    }

    /** Returns the currently tracked temp output refs (for diagnostics & tests). */
    fun trackedTempFileRefs(): Set<String> = synchronized(stateLock) { tempOutputsByRef.keys.toSet() }
}

/** Process-level video send compression coordinator, cleared per account on sign-out (`slock#19331`). */
@RaftCoreInternalApi object RaftProcessVideoSendCompression {
    val coordinator: VideoSendCompressionCoordinator = VideoSendCompressionCoordinator()
}
