@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellableContinuation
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
import platform.AVFoundation.AVAssetReaderStatusCancelled
import platform.AVFoundation.AVAssetReaderStatusCompleted
import platform.AVFoundation.AVAssetReaderStatusFailed
import platform.AVFoundation.AVAssetReaderStatusReading
import platform.AVFoundation.AVAssetReaderStatusUnknown
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetReaderVideoCompositionOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVAssetWriterStatusUnknown
import platform.AVFoundation.AVAssetWriterStatusWriting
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
import platform.AVFoundation.isDecodable
import platform.AVFoundation.naturalSize
import platform.AVFoundation.nominalFrameRate
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.timeRange
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreGraphics.CGAffineTransformConcat
import platform.CoreGraphics.CGAffineTransformMakeScale
import platform.CoreGraphics.CGAffineTransformMakeTranslation
import platform.CoreGraphics.CGRectApplyAffineTransform
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMAudioFormatDescriptionGetStreamBasicDescription
import platform.CoreMedia.CMFormatDescriptionGetMediaSubType
import platform.CoreMedia.CMFormatDescriptionGetMediaType
import platform.CoreMedia.CMFormatDescriptionGetTypeID
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.kCMMediaType_Audio
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplicationDidEnterBackgroundNotification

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

                val containerHasUnreadableAudioTrack =
                    audioTrack == null && hasIsoBmffAudioTrackAtPath(path, sizeBytes)

                VideoSourceFacts(
                    sizeBytes = sizeBytes,
                    durationSec = durationSec,
                    video = videoFacts,
                    audio = audioFacts,
                    containerHasUnreadableAudioTrack = containerHasUnreadableAudioTrack,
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
            if (plan.width <= 0 || plan.height <= 0 || plan.bitrate <= 0) {
                return@withContext PlatformVideoCompressOutput.FallbackOriginal("unsupported_video_config")
            }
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
            if (fm.fileExistsAtPath(outputPath)) {
                fm.removeItemAtPath(outputPath, error = null)
            }
            val outputUrl = NSURL.fileURLWithPath(outputPath)

            // Observe ONLY UIApplicationDidEnterBackgroundNotification (never
            // UIApplicationWillResignActiveNotification, which fires on notification center /
            // incoming call banner / app switcher without suspending VideoToolbox).
            // All AVAssetReader/AVAssetWriter mutations stay on this IO coroutine so the observer
            // never races with copyNextSampleBuffer/appendSampleBuffer/finishWriting and cannot
            // trigger an uncatchable Obj-C NSInternalInconsistencyException.
            val backgroundLock = SynchronizedObject()
            var backgrounded = false
            var finishWritingStarted = false
            var finishContinuation: CancellableContinuation<Boolean>? = null
            val backgroundObserver =
                NSNotificationCenter.defaultCenter.addObserverForName(
                    name = UIApplicationDidEnterBackgroundNotification,
                    `object` = null,
                    queue = null,
                ) { _ ->
                    val cont =
                        synchronized(backgroundLock) {
                            backgrounded = true
                            finishContinuation.also { finishContinuation = null }
                        }
                    if (cont != null && cont.isActive) {
                        cont.resume(false)
                    }
                }
            fun isBackgrounded(): Boolean = synchronized(backgroundLock) { backgrounded }
            fun hasFinishWritingStarted(): Boolean = synchronized(backgroundLock) { finishWritingStarted }

            var reader: AVAssetReader? = null
            var writer: AVAssetWriter? = null
            var retainedAudioFormatRef: CFTypeRef? = null

            fun abortAndCleanup(reason: String): PlatformVideoCompressOutput {
                safeCancelReader(reader)
                safeCancelWriter(writer, finishWritingStarted = hasFinishWritingStarted())
                deleteTempFile(outputPath)
                return PlatformVideoCompressOutput.FallbackOriginal(reason)
            }

            try {
                if (isBackgrounded()) {
                    return@withContext abortAndCleanup("encode_error")
                }
                if (plan.audio is VideoAudioPlan.None) {
                    val inputPath = scoped.url.path
                    val inputSizeBytes = inputPath?.let(::fileSizeAtPath) ?: file.sizeBytes?.takeIf { it > 0L }
                    if (inputPath != null && inputSizeBytes != null && hasIsoBmffAudioTrackAtPath(inputPath, inputSizeBytes)) {
                        return@withContext abortAndCleanup("unreadable_audio_track")
                    }
                }
                val asset = AVURLAsset.URLAssetWithURL(scoped.url, options = null)
                val durationSec = CMTimeGetSeconds(asset.duration).takeIf { it.isFinite() && it > 0.0 }
                    ?: return@withContext abortAndCleanup("unsupported_input")
                val videoTrack = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack
                    ?: return@withContext abortAndCleanup("unsupported_input")
                val audioTrack = asset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack

                val assetReader =
                    memScoped {
                        val err = alloc<ObjCObjectVar<NSError?>>()
                        AVAssetReader.assetReaderWithAsset(asset = asset, error = err.ptr)
                    } ?: return@withContext abortAndCleanup("encode_error")
                reader = assetReader
                val assetWriter =
                    memScoped {
                        val err = alloc<ObjCObjectVar<NSError?>>()
                        AVAssetWriter.assetWriterWithURL(outputURL = outputUrl, fileType = AVFileTypeMPEG4, error = err.ptr)
                    } ?: return@withContext abortAndCleanup("encode_error")
                writer = assetWriter
                assetWriter.shouldOptimizeForNetworkUse = true

                val (natW, natH) = videoTrack.naturalSize.useContents { width to height }
                if (!natW.isFinite() || !natH.isFinite() || natW <= 0.0 || natH <= 0.0) {
                    return@withContext abortAndCleanup("unsupported_input")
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
                if (
                    !originX.isFinite() ||
                    !originY.isFinite() ||
                    !dispW.isFinite() ||
                    !dispH.isFinite() ||
                    dispW <= 0.0 ||
                    dispH <= 0.0
                ) {
                    return@withContext abortAndCleanup("unsupported_input")
                }

                val scaleX = plan.width.toDouble() / dispW
                val scaleY = plan.height.toDouble() / dispH
                if (!scaleX.isFinite() || !scaleY.isFinite() || scaleX <= 0.0 || scaleY <= 0.0) {
                    return@withContext abortAndCleanup("unsupported_video_config")
                }

                val shiftToOrigin =
                    CGAffineTransformConcat(
                        videoTrack.preferredTransform,
                        CGAffineTransformMakeTranslation(-originX, -originY),
                    )
                val scaleToOutput =
                    CGAffineTransformConcat(
                        shiftToOrigin,
                        CGAffineTransformMakeScale(scaleX, scaleY),
                    )

                val layerInstruction =
                    AVMutableVideoCompositionLayerInstruction.videoCompositionLayerInstructionWithAssetTrack(videoTrack)
                layerInstruction.setTransform(scaleToOutput, atTime = kCMTimeZero.readValue())

                val instruction = AVMutableVideoCompositionInstruction()
                instruction.setTimeRange(CMTimeRangeMake(start = kCMTimeZero.readValue(), duration = asset.duration))
                instruction.setLayerInstructions(listOf(layerInstruction))

                val sourceFps = videoTrack.nominalFrameRate.roundToInt().takeIf { it in 1..240 } ?: 30
                val targetFps =
                    (plan.frameRate?.coerceIn(1, sourceFps) ?: sourceFps.coerceAtMost(VIDEO_MAX_FRAME_RATE))
                        .coerceIn(1, VIDEO_MAX_FRAME_RATE)

                val videoComposition = AVMutableVideoComposition()
                videoComposition.setRenderSize(CGSizeMake(plan.width.toDouble(), plan.height.toDouble()))
                videoComposition.setFrameDuration(CMTimeMake(value = 1L, timescale = targetFps))
                videoComposition.setInstructions(listOf(instruction))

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
                    return@withContext abortAndCleanup("unsupported_video_config")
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
                if (!assetWriter.canApplyOutputSettings(videoWriterSettings, forMediaType = AVMediaTypeVideo)) {
                    return@withContext abortAndCleanup("unsupported_video_config")
                }
                val videoWriterInput =
                    AVAssetWriterInput(
                        mediaType = AVMediaTypeVideo,
                        outputSettings = videoWriterSettings,
                    )
                videoWriterInput.expectsMediaDataInRealTime = false
                if (!assetWriter.canAddInput(videoWriterInput)) {
                    return@withContext abortAndCleanup("unsupported_video_config")
                }
                assetWriter.addInput(videoWriterInput)

                var audioReaderOutput: AVAssetReaderTrackOutput? = null
                var audioWriterInput: AVAssetWriterInput? = null
                if (plan.audio !is VideoAudioPlan.None) {
                    // Never drop audio silently when the source plan expects an audio track:
                    // missing track, missing format hint, invalid settings, or rejected reader/writer
                    // attachment must fail open to the original file instead of producing a silent video.
                    if (audioTrack == null) {
                        return@withContext abortAndCleanup("encode_error")
                    }
                    val (aReaderOut, aWriterIn) =
                        when (val audioPlan = plan.audio) {
                            VideoAudioPlan.Passthrough -> {
                                val rawFormatDesc = audioTrack.formatDescriptions.firstOrNull()
                                val retainedRef = rawFormatDesc?.let { CFBridgingRetain(it) }
                                if (retainedRef == null || CFGetTypeID(retainedRef) != CMFormatDescriptionGetTypeID()) {
                                    retainedRef?.let { CFRelease(it) }
                                    return@withContext abortAndCleanup("encode_error")
                                }
                                retainedAudioFormatRef = retainedRef
                                val formatHint: CMFormatDescriptionRef = retainedRef.reinterpret()
                                if (CMFormatDescriptionGetMediaType(formatHint) != kCMMediaType_Audio) {
                                    return@withContext abortAndCleanup("encode_error")
                                }
                                val rOut = AVAssetReaderTrackOutput(track = audioTrack, outputSettings = null)
                                val wIn =
                                    AVAssetWriterInput(
                                        mediaType = AVMediaTypeAudio,
                                        outputSettings = null,
                                        sourceFormatHint = formatHint,
                                    )
                                rOut to wIn
                            }
                            is VideoAudioPlan.Encode -> {
                                if (audioPlan.bitrate <= 0 || audioPlan.channels !in 1..2 || !audioTrack.isDecodable()) {
                                    return@withContext abortAndCleanup("encode_error")
                                }
                                val targetSampleRate = parseIosAudioSampleRate(audioTrack.formatDescriptions)
                                val pcmSettings: Map<Any?, Any?> =
                                    mapOf(
                                        AVFormatIDKey to AUDIO_FORMAT_LINEAR_PCM,
                                        AVLinearPCMBitDepthKey to 16,
                                        AVLinearPCMIsBigEndianKey to false,
                                        AVLinearPCMIsFloatKey to false,
                                        AVLinearPCMIsNonInterleaved to false,
                                        AVSampleRateKey to targetSampleRate,
                                        AVNumberOfChannelsKey to audioPlan.channels,
                                    )
                                val aacSettings: Map<Any?, Any?> =
                                    mapOf(
                                        AVFormatIDKey to AUDIO_FORMAT_MPEG4_AAC,
                                        AVEncoderBitRateKey to audioPlan.bitrate,
                                        AVNumberOfChannelsKey to audioPlan.channels,
                                        AVSampleRateKey to targetSampleRate,
                                    )
                                if (!assetWriter.canApplyOutputSettings(aacSettings, forMediaType = AVMediaTypeAudio)) {
                                    return@withContext abortAndCleanup("encode_error")
                                }
                                val rOut = AVAssetReaderTrackOutput(track = audioTrack, outputSettings = pcmSettings)
                                val wIn = AVAssetWriterInput(mediaType = AVMediaTypeAudio, outputSettings = aacSettings)
                                rOut to wIn
                            }
                            VideoAudioPlan.None -> return@withContext abortAndCleanup("encode_error")
                        }
                    aReaderOut.alwaysCopiesSampleData = false
                    aWriterIn.expectsMediaDataInRealTime = false
                    if (!assetReader.canAddOutput(aReaderOut) || !assetWriter.canAddInput(aWriterIn)) {
                        return@withContext abortAndCleanup("encode_error")
                    }
                    assetReader.addOutput(aReaderOut)
                    assetWriter.addInput(aWriterIn)
                    audioReaderOutput = aReaderOut
                    audioWriterInput = aWriterIn
                }

                if (
                    isBackgrounded() ||
                    assetWriter.status != AVAssetWriterStatusUnknown ||
                    assetReader.status != AVAssetReaderStatusUnknown
                ) {
                    return@withContext abortAndCleanup("encode_error")
                }
                if (!assetWriter.startWriting() || assetWriter.status != AVAssetWriterStatusWriting || isBackgrounded()) {
                    return@withContext abortAndCleanup("encode_error")
                }
                if (!assetReader.startReading() || assetReader.status != AVAssetReaderStatusReading || isBackgrounded()) {
                    return@withContext abortAndCleanup("encode_error")
                }
                assetWriter.startSessionAtSourceTime(kCMTimeZero.readValue())

                var videoDone = false
                var audioDone = audioReaderOutput == null || audioWriterInput == null
                var videoSamplesWritten = 0L
                var audioSamplesWritten = 0L
                var lastReportedPercent = -1

                while (!videoDone || !audioDone) {
                    currentCoroutineContext().ensureActive()
                    if (
                        isBackgrounded() ||
                        assetReader.status == AVAssetReaderStatusFailed ||
                        assetReader.status == AVAssetReaderStatusCancelled ||
                        assetWriter.status != AVAssetWriterStatusWriting
                    ) {
                        return@withContext abortAndCleanup("encode_error")
                    }
                    var didWork = false

                    if (!videoDone && videoWriterInput.isReadyForMoreMediaData()) {
                        if (isBackgrounded() || assetReader.status != AVAssetReaderStatusReading) {
                            return@withContext abortAndCleanup("encode_error")
                        }
                        val sample = videoReaderOutput.copyNextSampleBuffer()
                        if (sample != null) {
                            didWork = true
                            val ptsSec = CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(sample))
                            val canAppend = !isBackgrounded() && assetWriter.status == AVAssetWriterStatusWriting
                            val appended = if (canAppend) videoWriterInput.appendSampleBuffer(sample) else false
                            CFRelease(sample)
                            if (!appended) {
                                return@withContext abortAndCleanup("encode_error")
                            }
                            videoSamplesWritten += 1L
                            if (ptsSec.isFinite() && ptsSec >= 0.0) {
                                val pct = ((ptsSec / durationSec) * 99.0).roundToInt().coerceIn(0, 99)
                                if (pct > lastReportedPercent) {
                                    lastReportedPercent = pct
                                    onProgress(pct)
                                }
                            }
                        } else {
                            if (assetWriter.status != AVAssetWriterStatusWriting || isBackgrounded()) {
                                return@withContext abortAndCleanup("encode_error")
                            }
                            videoWriterInput.markAsFinished()
                            videoDone = true
                            didWork = true
                        }
                    }

                    val aReader = audioReaderOutput
                    val aWriter = audioWriterInput
                    if (!audioDone && aReader != null && aWriter != null && aWriter.isReadyForMoreMediaData()) {
                        if (isBackgrounded() || assetReader.status != AVAssetReaderStatusReading) {
                            return@withContext abortAndCleanup("encode_error")
                        }
                        val sample = aReader.copyNextSampleBuffer()
                        if (sample != null) {
                            didWork = true
                            val canAppend = !isBackgrounded() && assetWriter.status == AVAssetWriterStatusWriting
                            val appended = if (canAppend) aWriter.appendSampleBuffer(sample) else false
                            CFRelease(sample)
                            if (!appended) {
                                return@withContext abortAndCleanup("encode_error")
                            }
                            audioSamplesWritten += 1L
                        } else {
                            if (assetWriter.status != AVAssetWriterStatusWriting || isBackgrounded()) {
                                return@withContext abortAndCleanup("encode_error")
                            }
                            aWriter.markAsFinished()
                            audioDone = true
                            didWork = true
                        }
                    }

                    if (
                        isBackgrounded() ||
                        assetReader.status == AVAssetReaderStatusFailed ||
                        assetReader.status == AVAssetReaderStatusCancelled ||
                        assetWriter.status != AVAssetWriterStatusWriting
                    ) {
                        return@withContext abortAndCleanup("encode_error")
                    }

                    if (!didWork) {
                        delay(5L)
                    }
                }

                if (
                    isBackgrounded() ||
                    assetReader.status != AVAssetReaderStatusCompleted ||
                    assetWriter.status != AVAssetWriterStatusWriting ||
                    videoSamplesWritten <= 0L ||
                    (plan.audio !is VideoAudioPlan.None && audioSamplesWritten <= 0L)
                ) {
                    return@withContext abortAndCleanup("encode_error")
                }

                val finishedNormally =
                    suspendCancellableCoroutine<Boolean> { cont ->
                        val shouldSkip =
                            synchronized(backgroundLock) {
                                if (backgrounded || !cont.isActive) {
                                    true
                                } else {
                                    finishContinuation = cont
                                    finishWritingStarted = true
                                    false
                                }
                            }
                        if (shouldSkip) {
                            if (cont.isActive) cont.resume(false)
                            return@suspendCancellableCoroutine
                        }
                        cont.invokeOnCancellation {
                            synchronized(backgroundLock) {
                                if (finishContinuation === cont) finishContinuation = null
                            }
                        }
                        assetWriter.finishWritingWithCompletionHandler {
                            val active =
                                synchronized(backgroundLock) {
                                    val taken = finishContinuation === cont
                                    if (taken) finishContinuation = null
                                    taken
                                }
                            if (active && cont.isActive) {
                                cont.resume(true)
                            }
                        }
                    }

                if (!finishedNormally || isBackgrounded() || assetWriter.status != AVAssetWriterStatusCompleted) {
                    safeCancelReader(assetReader)
                    safeCancelWriter(writer, finishWritingStarted = hasFinishWritingStarted())
                    deleteTempFile(outputPath)
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                }
                val outSize = fileSizeAtPath(outputPath)
                if (outSize == null || outSize <= 0L) {
                    deleteTempFile(outputPath)
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                }
                if (!verifyCompressedOutputTracks(outputUrl, expectAudio = plan.audio !is VideoAudioPlan.None)) {
                    deleteTempFile(outputPath)
                    return@withContext PlatformVideoCompressOutput.FallbackOriginal("encode_error")
                }
                onProgress(99)
                PlatformVideoCompressOutput.Compressed(
                    fileRef = outputPath,
                    sizeBytes = outSize,
                )
            } catch (cancelled: CancellationException) {
                safeCancelReader(reader)
                safeCancelWriter(writer, finishWritingStarted = hasFinishWritingStarted())
                deleteTempFile(outputPath)
                throw cancelled
            } catch (_: Throwable) {
                abortAndCleanup("encode_error")
            } finally {
                NSNotificationCenter.defaultCenter.removeObserver(backgroundObserver)
                retainedAudioFormatRef?.let { CFRelease(it) }
                scoped.close()
            }
        }

    private fun safeCancelReader(reader: AVAssetReader?) {
        if (reader != null && reader.status == AVAssetReaderStatusReading) {
            runCatching { reader.cancelReading() }
        }
    }

    private fun safeCancelWriter(
        writer: AVAssetWriter?,
        finishWritingStarted: Boolean,
    ) {
        if (finishWritingStarted) return
        if (writer != null && writer.status == AVAssetWriterStatusWriting) {
            runCatching { writer.cancelWriting() }
        }
    }

    private fun verifyCompressedOutputTracks(
        outputUrl: NSURL,
        expectAudio: Boolean,
    ): Boolean {
        val outAsset = AVURLAsset.URLAssetWithURL(outputUrl, options = null)
        val outVideoTrack = outAsset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack
            ?: return false
        val videoDurationSec = trackDurationSec(outVideoTrack)
        if (!videoDurationSec.isFinite() || videoDurationSec <= 0.0) {
            return false
        }
        if (expectAudio) {
            val outAudioTrack = outAsset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack
                ?: return false
            val audioDurationSec = trackDurationSec(outAudioTrack)
            if (!audioDurationSec.isFinite() || audioDurationSec <= 0.0) {
                return false
            }
        }
        return true
    }

    private fun trackDurationSec(track: AVAssetTrack): Double =
        track.timeRange.useContents { CMTimeGetSeconds(duration.readValue()) }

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

private const val AUDIO_FORMAT_MPEG4_AAC_FOURCC: UInt = 0x61616320u
private const val AUDIO_FORMAT_MPEG_LAYER_3_FOURCC: UInt = 0x2e6d7033u
private const val AUDIO_FORMAT_OPUS_FOURCC: UInt = 0x6f707573u
private const val AUDIO_FORMAT_APPLE_LOSSLESS_FOURCC: UInt = 0x616c6163u
private const val AUDIO_FORMAT_LINEAR_PCM_FOURCC: UInt = 0x6c70636du

private fun <T> withAudioFormatDescription(
    formatDescriptions: List<*>,
    block: (CMFormatDescriptionRef) -> T,
): T? {
    for (raw in formatDescriptions) {
        if (raw == null) continue
        val retainedRef = CFBridgingRetain(raw) ?: continue
        try {
            if (CFGetTypeID(retainedRef) != CMFormatDescriptionGetTypeID()) continue
            val formatDesc: CMFormatDescriptionRef = retainedRef.reinterpret()
            if (CMFormatDescriptionGetMediaType(formatDesc) != kCMMediaType_Audio) continue
            return block(formatDesc)
        } finally {
            CFRelease(retainedRef)
        }
    }
    return null
}

private fun mapIosAudioFourCc(fourCc: UInt): String? =
    when (fourCc) {
        AUDIO_FORMAT_MPEG4_AAC_FOURCC -> "aac"
        AUDIO_FORMAT_MPEG_LAYER_3_FOURCC -> "mp3"
        AUDIO_FORMAT_OPUS_FOURCC -> "opus"
        AUDIO_FORMAT_APPLE_LOSSLESS_FOURCC -> "alac"
        AUDIO_FORMAT_LINEAR_PCM_FOURCC -> "pcm"
        else -> null
    }

private fun parseIosAudioCodec(formatDescriptions: List<*>): String =
    withAudioFormatDescription(formatDescriptions) { formatDesc ->
        val asbdFormatId = CMAudioFormatDescriptionGetStreamBasicDescription(formatDesc)?.pointed?.mFormatID
        val subType = CMFormatDescriptionGetMediaSubType(formatDesc)
        (asbdFormatId?.let(::mapIosAudioFourCc))
            ?: mapIosAudioFourCc(subType)
            ?: "other"
    } ?: "other"

private fun parseIosAudioChannels(formatDescriptions: List<*>): Int =
    withAudioFormatDescription(formatDescriptions) { formatDesc ->
        CMAudioFormatDescriptionGetStreamBasicDescription(formatDesc)
            ?.pointed
            ?.mChannelsPerFrame
            ?.toInt()
            ?.takeIf { it > 0 }
    } ?: 2

private fun parseIosAudioSampleRate(formatDescriptions: List<*>): Double {
    val rawRate =
        withAudioFormatDescription(formatDescriptions) { formatDesc ->
            CMAudioFormatDescriptionGetStreamBasicDescription(formatDesc)?.pointed?.mSampleRate
        }
    return normalizeAacTargetSampleRate(rawRate)
}

private fun hasIsoBmffAudioTrackAtPath(
    path: String,
    sizeBytes: Long,
): Boolean {
    if (sizeBytes < 8L) return false
    val handle = NSFileHandle.fileHandleForReadingAtPath(path) ?: return false
    return try {
        val source =
            object : IsoBmffRandomAccessSource {
                override val sizeBytes: Long = sizeBytes

                override fun readAt(offset: Long, length: Int): ByteArray? {
                    if (offset < 0L || length <= 0 || offset >= sizeBytes) return null
                    val clampedLength = minOf(length.toLong(), sizeBytes - offset).toInt()
                    val data =
                        memScoped {
                            val seekErr = alloc<ObjCObjectVar<NSError?>>()
                            if (!handle.seekToOffset(offset.toULong(), error = seekErr.ptr)) {
                                null
                            } else {
                                val readErr = alloc<ObjCObjectVar<NSError?>>()
                                handle.readDataUpToLength(clampedLength.toULong(), error = readErr.ptr)
                            }
                        } ?: return null
                    val actualLength = data.length.toInt().coerceAtMost(clampedLength)
                    if (actualLength <= 0) return ByteArray(0)
                    val ptr = data.bytes ?: return null
                    return ptr.reinterpret<ByteVar>().readBytes(actualLength)
                }
            }
        isoBmffHasAudioTrack(source)
    } catch (_: Throwable) {
        false
    } finally {
        runCatching { handle.closeAndReturnError(null) }
    }
}
