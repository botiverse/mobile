package build.raft.app.core.data

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.AudioTrackFacts
import build.raft.app.data.PlatformFile
import build.raft.app.data.PlatformVideoCompressOutput
import build.raft.app.data.RaftPlatformVideoCompressor
import build.raft.app.data.RaftSharedPlatformVideoCompressorProvider
import build.raft.app.data.VIDEO_KEY_FRAME_INTERVAL_SEC
import build.raft.app.data.VideoAudioPlan
import build.raft.app.data.VideoCompressPlan
import build.raft.app.data.VideoSourceCodec
import build.raft.app.data.VideoSourceFacts
import build.raft.app.data.VideoTrackFacts
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.sqrt

/**
 * Android client-side H.264/AAC MP4 video compressor (`#wg-mobile-sync:#545`,
 * `#raft-architecture:#85`).
 *
 * - Metadata probing uses [MediaExtractor] + [MediaMetadataRetriever] without decoding frames.
 * - Transcoding uses AndroidX Media3 [Transformer] on a dedicated [HandlerThread] (GPU Surface
 *   scaling + hardware H.264 encoder + AAC audio passthrough/encode + fast-start MP4 muxer).
 * - Outputs live in `<cacheDir>/video-send/` and are deleted on error, cancellation, completion,
 *   or sign-out.
 */
@kotlin.OptIn(RaftCoreInternalApi::class)
internal class AndroidPlatformVideoCompressor(
    context: Context,
) : RaftPlatformVideoCompressor {
    private val appContext = context.applicationContext

    override val isAvailable: Boolean = true

    private fun tempDir(): File = File(appContext.cacheDir, VIDEO_SEND_TEMP_DIR_NAME)

    override suspend fun inspect(file: PlatformFile): VideoSourceFacts? =
        withContext(Dispatchers.IO) {
            val fileRef = file.fileRef?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
            val uri = parseFileRefUri(fileRef) ?: return@withContext null
            val sizeBytes = resolveFileSize(uri, file.sizeBytes) ?: return@withContext null

            val extractor = MediaExtractor()
            val retriever = MediaMetadataRetriever()
            try {
                setExtractorDataSource(extractor, uri)
                runCatching { setRetrieverDataSource(retriever, uri) }

                var videoTrack: VideoTrackFacts? = null
                var audioTrack: AudioTrackFacts? = null
                var maxDurationUs = 0L

                val trackCount = extractor.trackCount
                for (index in 0 until trackCount) {
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        maxDurationUs = maxOf(maxDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                    }
                    when {
                        mime.startsWith("video/") && videoTrack == null -> {
                            val rawWidth = format.getIntOrNull(MediaFormat.KEY_WIDTH) ?: 0
                            val rawHeight = format.getIntOrNull(MediaFormat.KEY_HEIGHT) ?: 0
                            val rotation =
                                format.getIntOrNull(MediaFormat.KEY_ROTATION)
                                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                                    ?: 0
                            val normalizedRotation = ((rotation % 360) + 360) % 360
                            val (displayWidth, displayHeight) =
                                if (normalizedRotation == 90 || normalizedRotation == 270) {
                                    rawHeight to rawWidth
                                } else {
                                    rawWidth to rawHeight
                                }
                            val frameRate = format.getFrameRateOrNull()
                            val hdr = format.isHdrFormat()
                            videoTrack =
                                VideoTrackFacts(
                                    codec = mapAndroidVideoCodec(mime),
                                    width = displayWidth,
                                    height = displayHeight,
                                    hdr = hdr,
                                    frameRate = frameRate,
                                )
                        }
                        mime.startsWith("audio/") && audioTrack == null -> {
                            val normalizedAudioCodec =
                                if (mime == MimeTypes.AUDIO_AAC || mime == "audio/mp4a-latm") "aac" else mime
                            val bitrate = format.getIntOrNull(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 }
                            val channels = format.getIntOrNull(MediaFormat.KEY_CHANNEL_COUNT)?.takeIf { it > 0 } ?: 2
                            audioTrack =
                                AudioTrackFacts(
                                    codec = normalizedAudioCodec,
                                    bitrate = bitrate,
                                    channels = channels,
                                )
                        }
                    }
                }

                val durationSec =
                    if (maxDurationUs > 0L) {
                        maxDurationUs.toDouble() / 1_000_000.0
                    } else {
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull()
                            ?.takeIf { it > 0L }
                            ?.let { it.toDouble() / 1_000.0 }
                            ?: 0.0
                    }
                VideoSourceFacts(
                    sizeBytes = sizeBytes,
                    durationSec = durationSec,
                    video = videoTrack,
                    audio = audioTrack,
                )
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { extractor.release() }
                runCatching { retriever.release() }
            }
        }

    @OptIn(UnstableApi::class)
    override suspend fun compress(
        file: PlatformFile,
        plan: VideoCompressPlan.Encode,
        onProgress: (percent: Int) -> Unit,
    ): PlatformVideoCompressOutput {
        val fileRef = file.fileRef?.trim()?.takeIf { it.isNotEmpty() }
            ?: return PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")
        val uri = parseFileRefUri(fileRef)
            ?: return PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")

        val outputDir = tempDir()
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            return PlatformVideoCompressOutput.FallbackOriginal("encode_error")
        }
        val outputFile = File(outputDir, "vc-${UUID.randomUUID()}.mp4")
        val handlerThread = HandlerThread("raft-video-compress")
        handlerThread.start()
        val handler = Handler(handlerThread.looper)

        return try {
            suspendCancellableCoroutine { continuation ->
                val settled = AtomicBoolean(false)
                var transformerRef: Transformer? = null
                val progressHolder = ProgressHolder()
                var progressPollRunnable: Runnable? = null

                fun cleanupAndResume(output: PlatformVideoCompressOutput) {
                    if (!settled.compareAndSet(false, true)) return
                    progressPollRunnable?.let { handler.removeCallbacks(it) }
                    if (output !is PlatformVideoCompressOutput.Compressed) {
                        runCatching { if (outputFile.exists()) outputFile.delete() }
                    }
                    if (continuation.isActive) {
                        continuation.resume(output)
                    }
                }

                continuation.invokeOnCancellation {
                    if (settled.compareAndSet(false, true)) {
                        handler.post {
                            progressPollRunnable?.let { handler.removeCallbacks(it) }
                            runCatching { transformerRef?.cancel() }
                            runCatching { if (outputFile.exists()) outputFile.delete() }
                        }
                    }
                }

                handler.post {
                    if (settled.get()) return@post
                    try {
                        val videoEffects =
                            buildList<Effect> {
                                add(
                                    Presentation.createForWidthAndHeight(
                                        plan.width,
                                        plan.height,
                                        Presentation.LAYOUT_SCALE_TO_FIT,
                                    )
                                )
                                plan.frameRate?.let { targetFps ->
                                    add(FrameDropEffect.createDefaultFrameDropEffect(targetFps.toFloat()))
                                }
                            }
                        val audioProcessors: List<AudioProcessor> =
                            when (val audioPlan = plan.audio) {
                                is VideoAudioPlan.Encode -> listOf(buildChannelDownmixProcessor(audioPlan.channels))
                                VideoAudioPlan.Passthrough,
                                VideoAudioPlan.None -> emptyList()
                            }
                        val editedItemBuilder =
                            EditedMediaItem.Builder(MediaItem.fromUri(uri))
                                .setEffects(Effects(audioProcessors, videoEffects))
                        if (plan.audio is VideoAudioPlan.None) {
                            editedItemBuilder.setRemoveAudio(true)
                        }
                        val editedMediaItem = editedItemBuilder.build()

                        val encoderFactoryBuilder =
                            DefaultEncoderFactory.Builder(appContext)
                                .setRequestedVideoEncoderSettings(
                                    VideoEncoderSettings.Builder()
                                        .setBitrate(plan.bitrate)
                                        .setiFrameIntervalSeconds(VIDEO_KEY_FRAME_INTERVAL_SEC.toFloat())
                                        .build()
                                )
                        val audioPlan = plan.audio
                        if (audioPlan is VideoAudioPlan.Encode && audioPlan.bitrate > 0) {
                            encoderFactoryBuilder.setRequestedAudioEncoderSettings(
                                AudioEncoderSettings.Builder()
                                    .setBitrate(audioPlan.bitrate)
                                    .build()
                            )
                        }
                        val encoderFactory = encoderFactoryBuilder.build()

                        val builder =
                            Transformer.Builder(appContext)
                                .setLooper(handlerThread.looper)
                                .setVideoMimeType(MimeTypes.VIDEO_H264)
                                .setEncoderFactory(encoderFactory)
                                .addListener(
                                    object : Transformer.Listener {
                                        override fun onCompleted(
                                            composition: Composition,
                                            exportResult: ExportResult,
                                        ) {
                                            val outBytes = outputFile.takeIf { it.isFile }?.length() ?: 0L
                                            if (outBytes > 0L) {
                                                runCatching { onProgress(99) }
                                                cleanupAndResume(
                                                    PlatformVideoCompressOutput.Compressed(
                                                        fileRef = Uri.fromFile(outputFile).toString(),
                                                        sizeBytes = outBytes,
                                                    )
                                                )
                                            } else {
                                                cleanupAndResume(
                                                    PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                                                )
                                            }
                                        }

                                        override fun onError(
                                            composition: Composition,
                                            exportResult: ExportResult,
                                            exportException: ExportException,
                                        ) {
                                            cleanupAndResume(
                                                PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                                            )
                                        }
                                    }
                                )
                        if (plan.audio !is VideoAudioPlan.None) {
                            builder.setAudioMimeType(MimeTypes.AUDIO_AAC)
                        }
                        val transformer = builder.build()
                        transformerRef = transformer

                        val pollRunnable =
                            object : Runnable {
                                override fun run() {
                                    if (settled.get()) return
                                    val state = runCatching { transformer.getProgress(progressHolder) }.getOrNull()
                                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                                        runCatching { onProgress(progressHolder.progress.coerceIn(0, 99)) }
                                    }
                                    handler.postDelayed(this, PROGRESS_POLL_INTERVAL_MS)
                                }
                            }
                        progressPollRunnable = pollRunnable
                        transformer.start(editedMediaItem, outputFile.absolutePath)
                        handler.postDelayed(pollRunnable, PROGRESS_POLL_INTERVAL_MS)
                    } catch (_: Throwable) {
                        cleanupAndResume(PlatformVideoCompressOutput.FallbackOriginal("encode_error"))
                    }
                }
            }
        } finally {
            handler.post { runCatching { handlerThread.quitSafely() } }
        }
    }

    override suspend fun tempFileExists(fileRef: String): Boolean =
        withContext(Dispatchers.IO) {
            val file = resolveLocalTempFile(fileRef) ?: return@withContext false
            file.isFile && file.canRead() && file.length() > 0L
        }

    override fun deleteTempFile(fileRef: String) {
        runCatching {
            val file = resolveLocalTempFile(fileRef) ?: return
            if (file.exists()) file.delete()
        }
    }

    override fun sweepOrphanedTempFiles(keepFileRefs: Set<String>, maxAgeMillis: Long) {
        runCatching {
            val dir = tempDir()
            if (!dir.isDirectory) return
            val keepPaths = keepFileRefs.mapNotNull { resolveLocalTempFile(it)?.canonicalPath }.toSet()
            val cutoff = System.currentTimeMillis() - maxAgeMillis
            dir.listFiles()?.forEach { candidate ->
                if (!candidate.isFile) return@forEach
                val canonical = runCatching { candidate.canonicalPath }.getOrNull()
                if (canonical != null && canonical in keepPaths) return@forEach
                if (candidate.lastModified() < cutoff) {
                    runCatching { candidate.delete() }
                }
            }
        }
    }

    private fun parseFileRefUri(fileRef: String): Uri? {
        val trimmed = fileRef.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("/")) {
            Uri.fromFile(File(trimmed))
        } else {
            runCatching { Uri.parse(trimmed) }.getOrNull()
        }
    }

    private fun resolveLocalTempFile(fileRef: String): File? {
        val trimmed = fileRef.trim()
        if (trimmed.isEmpty()) return null
        val path =
            when {
                trimmed.startsWith("/") -> trimmed
                trimmed.startsWith("file://", ignoreCase = true) -> Uri.parse(trimmed).path
                else -> null
            } ?: return null
        return File(path)
    }

    private fun setExtractorDataSource(extractor: MediaExtractor, uri: Uri) {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: throw IllegalArgumentException("Missing file path")
            extractor.setDataSource(path)
        } else {
            extractor.setDataSource(appContext, uri, null)
        }
    }

    private fun setRetrieverDataSource(retriever: MediaMetadataRetriever, uri: Uri) {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: return
            retriever.setDataSource(path)
        } else {
            retriever.setDataSource(appContext, uri)
        }
    }

    private fun resolveFileSize(uri: Uri, hintBytes: Long?): Long? {
        val resolved =
            if (uri.scheme.equals("file", ignoreCase = true)) {
                uri.path?.let(::File)?.takeIf { it.isFile }?.length()?.takeIf { it > 0L }
            } else {
                appContext.contentResolver.openAssetFileDescriptor(uri, "r")
                    ?.use { it.length.takeIf { len -> len > 0L } }
                    ?: appContext.contentResolver
                        .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                                cursor.getLong(0).takeIf { it > 0L }
                            } else {
                                null
                            }
                        }
            }
        return resolved ?: hintBytes?.takeIf { it > 0L }
    }

    private companion object {
        const val VIDEO_SEND_TEMP_DIR_NAME = "video-send"
        const val PROGRESS_POLL_INTERVAL_MS = 200L
    }
}

@OptIn(UnstableApi::class)
private fun buildChannelDownmixProcessor(targetChannels: Int): ChannelMixingAudioProcessor {
    val outChannels = targetChannels.coerceIn(1, 2)
    return ChannelMixingAudioProcessor().apply {
        for (inputChannels in 1..6) {
            putChannelMixingMatrix(ChannelMixingMatrix.createForConstantPower(inputChannels, outChannels))
        }
        putChannelMixingMatrix(createHighChannelDownmixMatrix(7, outChannels))
        putChannelMixingMatrix(createHighChannelDownmixMatrix(8, outChannels))
    }
}

@OptIn(UnstableApi::class)
private fun createHighChannelDownmixMatrix(
    inputChannels: Int,
    outputChannels: Int,
): ChannelMixingMatrix {
    val coefficients =
        if (outputChannels == 1) {
            val weight = 1f / sqrt(inputChannels.toFloat())
            FloatArray(inputChannels) { weight }
        } else if (inputChannels == 7) {
            // 6.1 surround (FL, FR, C, LFE, BC, SL, SR) -> stereo
            floatArrayOf(
                1f, 0f,
                0f, 1f,
                0.7071f, 0.7071f,
                0.5f, 0.5f,
                0.7071f, 0.7071f,
                0.7071f, 0f,
                0f, 0.7071f,
            )
        } else {
            // 7.1 surround (FL, FR, C, LFE, BL, BR, SL, SR) -> stereo
            floatArrayOf(
                1f, 0f,
                0f, 1f,
                0.7071f, 0.7071f,
                0.5f, 0.5f,
                0.7071f, 0f,
                0f, 0.7071f,
                0.7071f, 0f,
                0f, 0.7071f,
            )
        }
    return ChannelMixingMatrix(inputChannels, outputChannels, coefficients)
}

@kotlin.OptIn(RaftCoreInternalApi::class)
private fun mapAndroidVideoCodec(mime: String): VideoSourceCodec =
    when (mime.lowercase()) {
        MimeTypes.VIDEO_H264, "video/avc" -> VideoSourceCodec.AVC
        MimeTypes.VIDEO_H265, "video/hevc" -> VideoSourceCodec.HEVC
        MimeTypes.VIDEO_VP8 -> VideoSourceCodec.VP8
        MimeTypes.VIDEO_VP9 -> VideoSourceCodec.VP9
        MimeTypes.VIDEO_AV1 -> VideoSourceCodec.AV1
        else -> VideoSourceCodec.OTHER
    }

private fun MediaFormat.getIntOrNull(key: String): Int? =
    if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

private fun MediaFormat.getFrameRateOrNull(): Double? {
    if (!containsKey(MediaFormat.KEY_FRAME_RATE)) return null
    return runCatching { getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrNull()
        ?: runCatching { getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrNull()
}

private fun MediaFormat.isHdrFormat(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
    val transfer = getIntOrNull(MediaFormat.KEY_COLOR_TRANSFER)
    val standard = getIntOrNull(MediaFormat.KEY_COLOR_STANDARD)
    return transfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
        transfer == MediaFormat.COLOR_TRANSFER_HLG ||
        standard == MediaFormat.COLOR_STANDARD_BT2020
}

@kotlin.OptIn(RaftCoreInternalApi::class)
fun installAndroidAppScopeVideoCompressor(context: Context) {
    val appContext = context.applicationContext
    RaftSharedPlatformVideoCompressorProvider.installAppScopeCompressor {
        AndroidPlatformVideoCompressor(appContext)
    }
}
