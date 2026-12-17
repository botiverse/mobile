@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVEncoderBitRateKey
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVLinearPCMIsNonInterleaved
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderStatusFailed
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetReaderVideoCompositionOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVFileTypeMPEG4
import platform.AVFoundation.AVMediaCharacteristicContainsHDRVideo
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMutableVideoComposition
import platform.AVFoundation.AVMutableVideoCompositionInstruction
import platform.AVFoundation.AVMutableVideoCompositionLayerInstruction
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoAverageBitRateKey
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeH264
import platform.AVFoundation.AVVideoCompressionPropertiesKey
import platform.AVFoundation.AVVideoHeightKey
import platform.AVFoundation.AVVideoMaxKeyFrameIntervalDurationKey
import platform.AVFoundation.AVVideoProfileLevelH264HighAutoLevel
import platform.AVFoundation.AVVideoProfileLevelKey
import platform.AVFoundation.AVVideoScalingModeKey
import platform.AVFoundation.AVVideoScalingModeResizeAspect
import platform.AVFoundation.AVVideoWidthKey
import platform.AVFoundation.estimatedDataRate
import platform.AVFoundation.formatDescriptions
import platform.AVFoundation.hasMediaCharacteristic
import platform.AVFoundation.naturalSize
import platform.AVFoundation.nominalFrameRate
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreGraphics.CGAffineTransformConcat
import platform.CoreGraphics.CGAffineTransformMakeScale
import platform.CoreGraphics.CGAffineTransformMakeTranslation
import platform.CoreGraphics.CGRectApplyAffineTransform
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.timeIntervalSince1970

@RaftCoreInternalApi actual fun createDefaultPlatformVideoCompressor(): RaftPlatformVideoCompressor =
    RaftIosPlatformVideoCompressor()

/**
 * iOS client-side H.264/AAC MP4 video compressor (`#wg-mobile-sync:#545`,
 * `#raft-architecture:#85`) using `AVAssetReader` + `AVAssetWriter` with `AVMutableVideoComposition`
 * so target dimensions, rotation, H.264 bitrate, 2 s keyframe interval, AAC passthrough/encode,
 * and fast-start MP4 (`shouldOptimizeForNetworkUse = true`) match the server contract.
 */
private class RaftIosPlatformVideoCompressor : RaftPlatformVideoCompressor {
    override val isAvailable: Boolean = true

    private fun tempDirectoryPath(): String {
        val base = NSTemporaryDirectory().trimEnd('/')
        return "$base/$VIDEO_SEND_TEMP_DIR_NAME"
    }

    override suspend fun inspect(file: PlatformFile): VideoSourceFacts? =
        withContext(Dispatchers.IO) {
            val fileRef = file.fileRef?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
            val scoped = openScopedFileUrl(fileRef) ?: return@withContext null
            try {
                val path = scoped.url.path ?: return@withContext null
                val sizeBytes = fileSizeAtPath(path) ?: file.sizeBytes?.takeIf { it > 0L } ?: return@withContext null
                val asset = AVURLAsset.URLAssetWithURL(scoped.url, options = null)
                val durationSec = CMTimeGetSeconds(asset.duration).takeIf { it.isFinite() && it > 0.0 } ?: return@withContext null
                val videoTrack = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack
                val audioTrack = asset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack

                val videoFacts =
                    videoTrack?.let { track ->
                        val (natW, natH) = track.naturalSize.useContents { width to height }
                        val transformedRect =
                            CGRectApplyAffineTransform(
                                CGRectMake(0.0, 0.0, natW, natH),
                                track.preferredTransform,
                            )
                        val (dispW, dispH) =
                            transformedRect.useContents {
                                size.width.roundToInt().coerceAtLeast(0) to size.height.roundToInt().coerceAtLeast(0)
                            }
                        val fps = track.nominalFrameRate.toDouble().takeIf { it.isFinite() && it > 0.0 }
                        val hdr = track.hasMediaCharacteristic(AVMediaCharacteristicContainsHDRVideo)
                        val codec = parseIosVideoCodec(track.formatDescriptions)
                        VideoTrackFacts(
                            codec = codec,
                            width = dispW,
                            height = dispH,
                            hdr = hdr,
                            frameRate = fps,
                        )
                    }

                val audioFacts =
                    audioTrack?.let { track ->
                        val codec = parseIosAudioCodec(track.formatDescriptions)
                        val bitrate = track.estimatedDataRate.roundToInt().takeIf { it > 0 }
                        val channels = parseIosAudioChannels(track.formatDescriptions)
                        AudioTrackFacts(
                            codec = codec,
                            bitrate = bitrate,
                            channels = channels,
                        )
                    }

                VideoSourceFacts(
                    sizeBytes = sizeBytes,
                    durationSec = durationSec,
                    video = videoFacts,
                    audio = audioFacts,
                )
            } catch (_: Throwable) {
                null
            } finally {
                scoped.close()
            }
        }

    override suspend fun compress(
        file: PlatformFile,
        plan: VideoCompressPlan.Encode,
        onProgress: (percent: Int) -> Unit,
    ): PlatformVideoCompressOutput =
        withContext(Dispatchers.IO) {
            val fileRef = file.fileRef?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")
            val scoped = openScopedFileUrl(fileRef)
                ?: return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")
            val dirPath = tempDirectoryPath()
            val fm = NSFileManager.defaultManager
            if (!fm.fileExistsAtPath(dirPath)) {
                fm.createDirectoryAtPath(
                    dirPath,
                    withIntermediateDirectories = true,
                    attributes = null,
                    error = null,
                )
            }
            val outputPath = "$dirPath/vc-${NSUUID().UUIDString}.mp4"
            val outputUrl = NSURL.fileURLWithPath(outputPath)

            var reader: AVAssetReader? = null
            var writer: AVAssetWriter? = null
            try {
                val asset = AVURLAsset.URLAssetWithURL(scoped.url, options = null)
                val durationSec = CMTimeGetSeconds(asset.duration).takeIf { it.isFinite() && it > 0.0 }
                    ?: return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")
                val videoTrack = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack
                    ?: return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")
                val audioTrack = asset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack

                val assetReader =
                    memScoped {
                        val err = alloc<ObjCObjectVar<NSError?>>()
                        AVAssetReader(asset = asset, error = err.ptr)
                    }
                reader = assetReader
                val assetWriter =
                    memScoped {
                        val err = alloc<ObjCObjectVar<NSError?>>()
                        AVAssetWriter(URL = outputUrl, fileType = AVFileTypeMPEG4, error = err.ptr)
                    }
                writer = assetWriter
                assetWriter.shouldOptimizeForNetworkUse = true

                val (natW, natH) = videoTrack.naturalSize.useContents { width to height }
                if (natW <= 0.0 || natH <= 0.0) {
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")
                }
                val transformedRect =
                    CGRectApplyAffineTransform(
                        CGRectMake(0.0, 0.0, natW, natH),
                        videoTrack.preferredTransform,
                    )
                val (originX, originY, dispW, dispH) =
                    transformedRect.useContents {
                        TransformedBox(origin.x, origin.y, size.width, size.height)
                    }
                if (dispW <= 0.0 || dispH <= 0.0) {
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_input")
                }

                val shiftToOrigin =
                    CGAffineTransformConcat(
                        videoTrack.preferredTransform,
                        CGAffineTransformMakeTranslation(-originX, -originY),
                    )
                val scaleToOutput =
                    CGAffineTransformConcat(
                        shiftToOrigin,
                        CGAffineTransformMakeScale(plan.width.toDouble() / dispW, plan.height.toDouble() / dispH),
                    )

                val layerInstruction =
                    AVMutableVideoCompositionLayerInstruction.videoCompositionLayerInstructionWithAssetTrack(videoTrack)
                layerInstruction.setTransform(scaleToOutput, atTime = kCMTimeZero.readValue())

                val instruction = AVMutableVideoCompositionInstruction.videoCompositionInstruction()
                instruction.timeRange = CMTimeRangeMake(start = kCMTimeZero.readValue(), duration = asset.duration)
                instruction.layerInstructions = listOf(layerInstruction)

                val sourceFps = videoTrack.nominalFrameRate.roundToInt().takeIf { it in 1..240 } ?: 30
                val targetFps = plan.frameRate?.coerceIn(1, sourceFps) ?: sourceFps.coerceAtMost(VIDEO_MAX_FRAME_RATE)

                val videoComposition = AVMutableVideoComposition.videoComposition()
                videoComposition.renderSize = CGSizeMake(plan.width.toDouble(), plan.height.toDouble())
                videoComposition.frameDuration = CMTimeMake(value = 1L, timescale = targetFps)
                videoComposition.instructions = listOf(instruction)

                val videoReaderSettings: Map<Any?, Any?> =
                    mapOf(CV_PIXEL_BUFFER_PIXEL_FORMAT_TYPE_KEY to CV_PIXEL_FORMAT_420V)
                val videoReaderOutput =
                    AVAssetReaderVideoCompositionOutput(
                        videoTracks = listOf(videoTrack),
                        videoSettings = videoReaderSettings,
                    )
                videoReaderOutput.videoComposition = videoComposition
                videoReaderOutput.alwaysCopiesSampleData = false
                if (!assetReader.canAddOutput(videoReaderOutput)) {
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_video_config")
                }
                assetReader.addOutput(videoReaderOutput)

                val compressionProps: Map<Any?, Any?> =
                    mapOf(
                        AVVideoAverageBitRateKey to plan.bitrate,
                        AVVideoProfileLevelKey to AVVideoProfileLevelH264HighAutoLevel,
                        AVVideoMaxKeyFrameIntervalDurationKey to VIDEO_KEY_FRAME_INTERVAL_SEC.toDouble(),
                    )
                val videoWriterSettings: Map<Any?, Any?> =
                    mapOf(
                        AVVideoCodecKey to AVVideoCodecTypeH264,
                        AVVideoWidthKey to plan.width,
                        AVVideoHeightKey to plan.height,
                        AVVideoScalingModeKey to AVVideoScalingModeResizeAspect,
                        AVVideoCompressionPropertiesKey to compressionProps,
                    )
                val videoWriterInput =
                    AVAssetWriterInput(
                        mediaType = AVMediaTypeVideo,
                        outputSettings = videoWriterSettings,
                    )
                videoWriterInput.expectsMediaDataInRealTime = false
                if (!assetWriter.canAddInput(videoWriterInput)) {
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_video_config")
                }
                assetWriter.addInput(videoWriterInput)

                var audioReaderOutput: AVAssetReaderTrackOutput? = null
                var audioWriterInput: AVAssetWriterInput? = null
                if (audioTrack != null && plan.audio !is VideoAudioPlan.None) {
                    val (aReaderOut, aWriterIn) =
                        when (val audioPlan = plan.audio) {
                            VideoAudioPlan.Passthrough -> {
                                val rOut = AVAssetReaderTrackOutput(track = audioTrack, outputSettings = null)
                                val wIn = AVAssetWriterInput(mediaType = AVMediaTypeAudio, outputSettings = null)
                                rOut to wIn
                            }
                            is VideoAudioPlan.Encode -> {
                                val pcmSettings: Map<Any?, Any?> =
                                    mapOf(
                                        AVFormatIDKey to AUDIO_FORMAT_LINEAR_PCM,
                                        AVLinearPCMBitDepthKey to 16,
                                        AVLinearPCMIsBigEndianKey to false,
                                        AVLinearPCMIsFloatKey to false,
                                        AVLinearPCMIsNonInterleaved to false,
                                    )
                                val aacSettings: Map<Any?, Any?> =
                                    mapOf(
                                        AVFormatIDKey to AUDIO_FORMAT_MPEG4_AAC,
                                        AVEncoderBitRateKey to audioPlan.bitrate,
                                        AVNumberOfChannelsKey to audioPlan.channels,
                                        AVSampleRateKey to 44100.0,
                                    )
                                val rOut = AVAssetReaderTrackOutput(track = audioTrack, outputSettings = pcmSettings)
                                val wIn = AVAssetWriterInput(mediaType = AVMediaTypeAudio, outputSettings = aacSettings)
                                rOut to wIn
                            }
                            VideoAudioPlan.None -> null to null
                        }
                    if (aReaderOut != null && aWriterIn != null) {
                        aReaderOut.alwaysCopiesSampleData = false
                        aWriterIn.expectsMediaDataInRealTime = false
                        if (assetReader.canAddOutput(aReaderOut) && assetWriter.canAddInput(aWriterIn)) {
                            assetReader.addOutput(aReaderOut)
                            assetWriter.addInput(aWriterIn)
                            audioReaderOutput = aReaderOut
                            audioWriterInput = aWriterIn
                        }
                    }
                }

                if (!assetWriter.startWriting() || !assetReader.startReading()) {
                    assetReader.cancelReading()
                    assetWriter.cancelWriting()
                    deleteTempFile(outputPath)
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                }
                assetWriter.startSessionAtSourceTime(kCMTimeZero.readValue())

                var videoDone = false
                var audioDone = audioReaderOutput == null || audioWriterInput == null
                var lastReportedPercent = -1

                while (!videoDone || !audioDone) {
                    currentCoroutineContext().ensureActive()
                    var didWork = false

                    if (!videoDone && videoWriterInput.isReadyForMoreMediaData()) {
                        val sample = videoReaderOutput.copyNextSampleBuffer()
                        if (sample != null) {
                            didWork = true
                            val ptsSec = CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(sample))
                            val appended = videoWriterInput.appendSampleBuffer(sample)
                            CFRelease(sample)
                            if (!appended) {
                                assetReader.cancelReading()
                                assetWriter.cancelWriting()
                                deleteTempFile(outputPath)
                                return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                            }
                            if (ptsSec.isFinite() && ptsSec >= 0.0) {
                                val pct = ((ptsSec / durationSec) * 99.0).roundToInt().coerceIn(0, 99)
                                if (pct > lastReportedPercent) {
                                    lastReportedPercent = pct
                                    onProgress(pct)
                                }
                            }
                        } else {
                            videoWriterInput.markAsFinished()
                            videoDone = true
                            didWork = true
                        }
                    }

                    val aReader = audioReaderOutput
                    val aWriter = audioWriterInput
                    if (!audioDone && aReader != null && aWriter != null && aWriter.isReadyForMoreMediaData()) {
                        val sample = aReader.copyNextSampleBuffer()
                        if (sample != null) {
                            didWork = true
                            val appended = aWriter.appendSampleBuffer(sample)
                            CFRelease(sample)
                            if (!appended) {
                                assetReader.cancelReading()
                                assetWriter.cancelWriting()
                                deleteTempFile(outputPath)
                                return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                            }
                        } else {
                            aWriter.markAsFinished()
                            audioDone = true
                            didWork = true
                        }
                    }

                    if (assetReader.status == AVAssetReaderStatusFailed) {
                        assetWriter.cancelWriting()
                        deleteTempFile(outputPath)
                        return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                    }

                    if (!didWork) {
                        delay(5L)
                    }
                }

                suspendCancellableCoroutine<Unit> { cont ->
                    assetWriter.finishWritingWithCompletionHandler {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }

                if (assetWriter.status != AVAssetWriterStatusCompleted) {
                    deleteTempFile(outputPath)
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                }
                val outSize = fileSizeAtPath(outputPath)
                if (outSize == null || outSize <= 0L) {
                    deleteTempFile(outputPath)
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                }
                onProgress(99)
                PlatformVideoCompressOutput.Compressed(
                    fileRef = outputPath,
                    sizeBytes = outSize,
                )
            } catch (cancelled: CancellationException) {
                runCatching { reader?.cancelReading() }
                runCatching { writer?.cancelWriting() }
                deleteTempFile(outputPath)
                throw cancelled
            } catch (_: Throwable) {
                runCatching { reader?.cancelReading() }
                runCatching { writer?.cancelWriting() }
                deleteTempFile(outputPath)
                PlatformVideoCompressOutput.FallbackOriginal("encode_error")
            } finally {
                scoped.close()
            }
        }

    override suspend fun tempFileExists(fileRef: String): Boolean =
        withContext(Dispatchers.IO) {
            val path = normalizeLocalPath(fileRef) ?: return@withContext false
            val size = fileSizeAtPath(path) ?: return@withContext false
            size > 0L
        }

    override fun deleteTempFile(fileRef: String) {
        runCatching {
            val path = normalizeLocalPath(fileRef) ?: return
            val fm = NSFileManager.defaultManager
            if (fm.fileExistsAtPath(path)) {
                fm.removeItemAtPath(path, error = null)
            }
        }
    }

    override fun sweepOrphanedTempFiles(keepFileRefs: Set<String>, maxAgeMillis: Long) {
        runCatching {
            val dirPath = tempDirectoryPath()
            val fm = NSFileManager.defaultManager
            val names = fm.contentsOfDirectoryAtPath(dirPath, error = null) ?: return
            val keepPaths = keepFileRefs.mapNotNull(::normalizeLocalPath).toSet()
            val nowSec = NSDate().timeIntervalSince1970
            val maxAgeSec = maxAgeMillis.toDouble() / 1000.0
            for (raw in names) {
                val name = raw as? String ?: continue
                val fullPath = "$dirPath/$name"
                if (fullPath in keepPaths) continue
                val attrs = fm.attributesOfItemAtPath(fullPath, error = null) ?: continue
                val modDate = attrs[NSFileModificationDate] as? NSDate ?: continue
                if (nowSec - modDate.timeIntervalSince1970 >= maxAgeSec) {
                    fm.removeItemAtPath(fullPath, error = null)
                }
            }
        }
    }

    private fun normalizeLocalPath(fileRef: String): String? {
        val trimmed = fileRef.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("/")) return trimmed
        return NSURL.URLWithString(trimmed)?.path
    }

    private fun fileSizeAtPath(path: String): Long? =
        (NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)?.get(NSFileSize) as? NSNumber)
            ?.longLongValue
            ?.takeIf { it > 0L }

    private companion object {
        const val VIDEO_SEND_TEMP_DIR_NAME = "video-send"
        /** Value of `kCVPixelBufferPixelFormatTypeKey` (`CFSTR("PixelFormatType")`). */
        const val CV_PIXEL_BUFFER_PIXEL_FORMAT_TYPE_KEY = "PixelFormatType"
        /** `kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange` (`'420v'`). */
        const val CV_PIXEL_FORMAT_420V = 0x34323076
        /** `kAudioFormatLinearPCM` (`'lpcm'`). */
        const val AUDIO_FORMAT_LINEAR_PCM = 0x6c70636d
        /** `kAudioFormatMPEG4AAC` (`'aac '`). */
        const val AUDIO_FORMAT_MPEG4_AAC = 0x61616320
    }
}

private data class TransformedBox(
    val originX: Double,
    val originY: Double,
    val width: Double,
    val height: Double,
)

private data class ScopedIosVideoUrl(
    val url: NSURL,
    val securityScoped: Boolean,
) {
    fun close() {
        if (securityScoped) url.stopAccessingSecurityScopedResource()
    }
}

private fun openScopedFileUrl(fileRef: String): ScopedIosVideoUrl? {
    val trimmed = fileRef.trim()
    if (trimmed.isEmpty()) return null
    val url =
        if (trimmed.startsWith("/")) {
            NSURL.fileURLWithPath(trimmed)
        } else {
            NSURL.URLWithString(trimmed)
        } ?: return null
    return ScopedIosVideoUrl(
        url = url,
        securityScoped = url.startAccessingSecurityScopedResource(),
    )
}

@RaftCoreInternalApi private fun parseIosVideoCodec(formatDescriptions: List<*>): VideoSourceCodec {
    val text = formatDescriptions.firstOrNull()?.toString()?.lowercase().orEmpty()
    return when {
        "'avc1'" in text || "'avc3'" in text -> VideoSourceCodec.AVC
        "'hvc1'" in text || "'hev1'" in text -> VideoSourceCodec.HEVC
        "'vp08'" in text -> VideoSourceCodec.VP8
        "'vp09'" in text -> VideoSourceCodec.VP9
        "'av01'" in text -> VideoSourceCodec.AV1
        else -> VideoSourceCodec.OTHER
    }
}

private fun parseIosAudioCodec(formatDescriptions: List<*>): String {
    val text = formatDescriptions.firstOrNull()?.toString()?.lowercase().orEmpty()
    return when {
        "'aac '" in text || "'mp4a'" in text -> "aac"
        "'opus'" in text -> "opus"
        "'mp3 '" in text || "'.mp3'" in text -> "mp3"
        "'alac'" in text -> "alac"
        "'lpcm'" in text -> "pcm"
        else -> "other"
    }
}

private val IOS_CHANNELS_REGEX = Regex("""mChannelsPerFrame:\s*(\d+)""")

private fun parseIosAudioChannels(formatDescriptions: List<*>): Int {
    val text = formatDescriptions.firstOrNull()?.toString().orEmpty()
    val parsed = IOS_CHANNELS_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
    return parsed?.takeIf { it > 0 } ?: 2
}
