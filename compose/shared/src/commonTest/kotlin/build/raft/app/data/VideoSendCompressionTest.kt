package build.raft.app.data

import build.raft.app.ThreadAttachmentUploadAttemptIdentity
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.network.RaftWireTransferProgress
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import build.raft.app.thread.runThreadAttachmentUploadWithCompressionBeforePermit
import build.raft.app.transfer.RaftComposerUploadPhase
import build.raft.app.transfer.raftComposerUploadDisplay
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoSendCompressionTest {
    private val profileV1 = DEFAULT_VIDEO_COMPRESSION_CAPABILITY

    @Test
    fun featureFlagIsRegisteredDefaultOffAndWiredIntoDiagnosticsOverride() = runBlocking {
        assertEquals("video_send_compression_v0", VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY)
        assertTrue(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)

        val server1 = ServerId("srv-1")
        val server2 = ServerId("srv-2")
        val flags =
            SharedServerFeatureFlags(
                api = object : RaftFeatureFlagsApi {
                    override suspend fun evaluate(
                        serverId: ServerId,
                        keys: List<String>,
                    ): HomeNetworkResponse =
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"evaluations":[{"key":"$VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                        )
                }
            )
        assertFalse(flags.isVideoSendCompressionEnabled(null))
        assertFalse(flags.isVideoSendCompressionEnabled(server1), "unresolved defaults OFF")
        flags.prefetch(server1)
        assertTrue(flags.isVideoSendCompressionEnabled(server1))
        assertFalse(flags.isVideoSendCompressionEnabled(server2), "other server stays OFF")

        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        assertTrue(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY in registry.supportedKeys)
        registry.configureEntitlement(true)
        val scope = DiagnosticFeatureFlagScope(environmentId = "prod", accountId = "u1", serverId = "srv-1")

        // Server OFF, Diagnostics Server -> disabled
        val offConfig =
            resolveEffectiveVideoSendCompression(
                serverCapability = null,
                serverFlagEnabled = false,
                scope = scope,
                overrideRegistry = registry,
            )
        assertFalse(offConfig.enabled)
        assertNull(offConfig.capability)
        assertFalse(offConfig.declareVideoEncodingOnWire)

        // Server mode + serverFlag == true + capability == null -> MUST stay OFF
        // (never compress with a hardcoded fallback profile outside Diagnostics ForceOn).
        val flagWithoutCapability =
            resolveEffectiveVideoSendCompression(
                serverCapability = null,
                serverFlagEnabled = true,
                scope = scope,
                overrideRegistry = registry,
            )
        assertFalse(flagWithoutCapability.enabled)
        assertNull(flagWithoutCapability.capability)
        assertFalse(flagWithoutCapability.declareVideoEncodingOnWire)

        // Server ON, Diagnostics ForceOff -> disabled (zero work)
        registry.setMode(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        val forcedOff =
            resolveEffectiveVideoSendCompression(
                serverCapability = profileV1,
                serverFlagEnabled = true,
                scope = scope,
                overrideRegistry = registry,
            )
        assertFalse(forcedOff.enabled)
        assertNull(forcedOff.capability)
        assertFalse(forcedOff.declareVideoEncodingOnWire)

        // Server OFF (older server), Diagnostics ForceOn -> enabled locally with default profile,
        // but declareVideoEncodingOnWire stays false so older server does not 400.
        registry.setMode(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        val forcedOnOlderServer =
            resolveEffectiveVideoSendCompression(
                serverCapability = null,
                serverFlagEnabled = false,
                scope = scope,
                overrideRegistry = registry,
            )
        assertTrue(forcedOnOlderServer.enabled)
        assertEquals(DEFAULT_VIDEO_COMPRESSION_CAPABILITY, forcedOnOlderServer.capability)
        assertFalse(forcedOnOlderServer.declareVideoEncodingOnWire)

        // Non-entitled user with serverFlag == true + capability == null stays OFF even if ForceOn was set.
        registry.configureEntitlement(false)
        val nonEntitledFlagOnly =
            resolveEffectiveVideoSendCompression(
                serverCapability = null,
                serverFlagEnabled = true,
                scope = scope,
                overrideRegistry = registry,
            )
        assertFalse(nonEntitledFlagOnly.enabled)
        assertNull(nonEntitledFlagOnly.capability)
        assertFalse(nonEntitledFlagOnly.declareVideoEncodingOnWire)
        registry.configureEntitlement(true)

        // Server ON (capability advertised), Diagnostics Server -> enabled + declares videoEncoding on wire
        registry.setMode(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        val serverOn =
            resolveEffectiveVideoSendCompression(
                serverCapability = profileV1,
                serverFlagEnabled = false,
                scope = scope,
                overrideRegistry = registry,
            )
        assertTrue(serverOn.enabled)
        assertEquals(profileV1, serverOn.capability)
        assertTrue(serverOn.declareVideoEncodingOnWire)
        Unit
    }

    @Test
    fun capabilitiesAndCreateRequestWireContractMatchSpec() {
        val withCap =
            parseSharedAttachmentUploadCapabilities(
                """
                {
                  "maxBytes": 209715200,
                  "directUploadEnabled": true,
                  "directUploadThresholdBytes": 10485760,
                  "videoCompression": {
                    "profile": "h264_1080_v1",
                    "maxLongSidePx": 1920,
                    "videoBitrate": 4000000,
                    "audioBitrate": 128000,
                    "container": "mp4",
                    "videoCodec": "avc1",
                    "audioCodec": "mp4a.40.2"
                  }
                }
                """.trimIndent()
            )
        assertEquals(profileV1, withCap.videoCompression)

        val olderServer = parseSharedAttachmentUploadCapabilities("""{"maxBytes":52428800}""")
        assertNull(olderServer.videoCompression)

        val jsonWithoutEncoding =
            Json.parseToJsonElement(
                encodeSharedAttachmentUploadSessionCreateRequest(
                    AttachmentUploadSessionCreateRequest(
                        channelId = ChannelId("ch-1"),
                        filename = "clip.mov",
                        mimeType = "video/quicktime",
                        sizeBytes = 20_000_000L,
                        clientRequestId = "11111111-1111-4111-8111-111111111111",
                        videoEncoding = null,
                    )
                )
            ).jsonObject
        assertFalse("videoEncoding" in jsonWithoutEncoding)

        val jsonCompressed =
            Json.parseToJsonElement(
                encodeSharedAttachmentUploadSessionCreateRequest(
                    AttachmentUploadSessionCreateRequest(
                        channelId = ChannelId("ch-1"),
                        filename = "clip.mp4",
                        mimeType = "video/mp4",
                        sizeBytes = 12_000_000L,
                        clientRequestId = "11111111-1111-4111-8111-111111111111",
                        transfer = ATTACHMENT_UPLOAD_TRANSFER_CHUNKED,
                        videoEncoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
                    )
                )
            ).jsonObject
        assertEquals("client_compressed", jsonCompressed["videoEncoding"]?.jsonPrimitive?.content)

        // Invalid videoEncoding values are never emitted onto the wire.
        val jsonInvalid =
            Json.parseToJsonElement(
                encodeSharedAttachmentUploadSessionCreateRequest(
                    AttachmentUploadSessionCreateRequest(
                        channelId = ChannelId("ch-1"),
                        filename = "clip.mp4",
                        mimeType = "video/mp4",
                        sizeBytes = 12_000_000L,
                        clientRequestId = "11111111-1111-4111-8111-111111111111",
                        videoEncoding = "bogus_encoding",
                    )
                )
            ).jsonObject
        assertFalse("videoEncoding" in jsonInvalid)

        val completed =
            parseSharedAttachmentUploadSessionComplete(
                """
                {
                  "uploadId": "11111111-1111-4111-8111-111111111111",
                  "state": "completed",
                  "attachment": {
                    "id": "22222222-2222-4222-8222-222222222222",
                    "filename": "clip.mp4",
                    "mimeType": "video/mp4",
                    "sizeBytes": 12000000,
                    "videoEncoding": "client_compressed"
                  }
                }
                """.trimIndent()
            )
        assertEquals("client_compressed", completed.attachment.videoEncoding)
    }

    @Test
    fun compressionPlannerHandlesThresholdsHdrScaleAudioAndFilenames() {
        assertEquals("IMG_0042.mp4", compressedVideoFileName("IMG_0042.MOV"))
        assertEquals("clip.mp4", compressedVideoFileName("clip"))
        assertEquals("my.holiday.video.mp4", compressedVideoFileName("my.holiday.video.webm"))

        assertEquals(1920 to 1080, compressedVideoDimensions(3840, 2160, 1920))
        assertEquals(1080 to 1920, compressedVideoDimensions(2160, 3840, 1920))
        assertEquals(1280 to 720, compressedVideoDimensions(1280, 720, 1920))

        // 1. HDR skipped
        val hdrPlan =
            planVideoCompression(
                VideoSourceFacts(
                    sizeBytes = 50_000_000L,
                    durationSec = 10.0,
                    video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = true, frameRate = 60.0),
                    audio = AudioTrackFacts("aac", 128_000, 2),
                ),
                profileV1,
            )
        assertEquals(VideoCompressPlan.Original("hdr_source"), hdrPlan)

        // 2. Already small H.264 + AAC <= 1080p within 1.25x target bitrate skipped
        val smallPlan =
            planVideoCompression(
                VideoSourceFacts(
                    sizeBytes = 5_000_000L, // 4 Mbps over 10s
                    durationSec = 10.0,
                    video = VideoTrackFacts(VideoSourceCodec.AVC, 1920, 1080, hdr = false, frameRate = 30.0),
                    audio = AudioTrackFacts("aac", 128_000, 2),
                ),
                profileV1,
            )
        assertEquals(VideoCompressPlan.Original("already_small"), smallPlan)

        // 3. Expected output >= 90% of input skipped as not_smaller
        val notSmallerPlan =
            planVideoCompression(
                VideoSourceFacts(
                    sizeBytes = 5_400_000L,
                    durationSec = 10.0,
                    video = VideoTrackFacts(VideoSourceCodec.HEVC, 1920, 1080, hdr = false, frameRate = 30.0),
                    audio = AudioTrackFacts("aac", 128_000, 2),
                ),
                profileV1,
            )
        assertEquals(VideoCompressPlan.Original("not_smaller"), notSmallerPlan)

        // 4. High-bitrate 4K 120fps with 5.1 opus -> encodes to 1920x1080 @ 60fps, stereo AAC 128k
        val encodePlan =
            assertIs<VideoCompressPlan.Encode>(
                planVideoCompression(
                    VideoSourceFacts(
                        sizeBytes = 60_000_000L,
                        durationSec = 10.0,
                        video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 120.0),
                        audio = AudioTrackFacts("opus", 256_000, 6),
                    ),
                    profileV1,
                )
            )
        assertEquals(1920, encodePlan.width)
        assertEquals(1080, encodePlan.height)
        assertEquals(4_000_000, encodePlan.bitrate)
        assertEquals(60, encodePlan.frameRate)
        assertEquals(VideoAudioPlan.Encode(bitrate = 128_000, channels = 2), encodePlan.audio)

        // 5. High-bitrate 4K with compatible AAC -> audio passthrough
        val passthroughPlan =
            assertIs<VideoCompressPlan.Encode>(
                planVideoCompression(
                    VideoSourceFacts(
                        sizeBytes = 60_000_000L,
                        durationSec = 10.0,
                        video = VideoTrackFacts(VideoSourceCodec.AVC, 3840, 2160, hdr = false, frameRate = 30.0),
                        audio = AudioTrackFacts("aac", 128_000, 2),
                    ),
                    profileV1,
                )
            )
        assertNull(passthroughPlan.frameRate)
        assertEquals(VideoAudioPlan.Passthrough, passthroughPlan.audio)
    }

    @Test
    fun coordinatorFailsOpenOnLargerOutputEncoderFailureAndStallAndRespectsFlagOff() = runBlocking {
        val fake = FakePlatformVideoCompressor()
        val coordinator =
            VideoSendCompressionCoordinator(
                compressorProvider = { fake },
                stallTimeoutMs = 50L,
                stallCheckIntervalMs = 15L,
            )
        val inputFile =
            PlatformFile(
                id = "vid-1",
                fileName = "IMG_0042.MOV",
                mimeType = "video/quicktime",
                sizeBytes = 40_000_000L,
                fileRef = "file:///picked/IMG_0042.MOV",
            )
        val enabledConfig = EffectiveVideoSendCompressionConfig(enabled = true, capability = profileV1, declareVideoEncodingOnWire = true)
        val disabledConfig = EffectiveVideoSendCompressionConfig(enabled = false, capability = null, declareVideoEncodingOnWire = false)

        // 1. Flag OFF -> zero work
        val flagOffRes = coordinator.prepareForUpload(inputFile, disabledConfig, decisionKey = "d:off")
        assertEquals(inputFile, flagOffRes.uploadFile)
        assertNull(flagOffRes.videoEncodingForWire)
        assertEquals(0, fake.inspectCount)
        assertEquals(0, fake.compressCount)

        // 2. Non-video with flag ON -> zero work
        val imageFile = PlatformFile(id = "img-1", fileName = "photo.jpg", mimeType = "image/jpeg", sizeBytes = 5_000_000L, fileRef = "file:///photo.jpg")
        val imgRes = coordinator.prepareForUpload(imageFile, enabledConfig, decisionKey = "d:img")
        assertEquals(imageFile, imgRes.uploadFile)
        assertNull(imgRes.videoEncodingForWire)
        assertEquals(0, fake.inspectCount)

        // 3. Post-encode output NOT smaller -> deletes temp file and falls back to original
        fake.nextFacts =
            VideoSourceFacts(
                sizeBytes = 40_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 30.0),
                audio = AudioTrackFacts("aac", 128_000, 2),
            )
        fake.onCompress = { _, _, _ ->
            fake.addTempFile("file:///tmp/too-big.mp4", 42_000_000L)
            PlatformVideoCompressOutput.Compressed("file:///tmp/too-big.mp4", 42_000_000L)
        }
        val tooBigRes = coordinator.prepareForUpload(inputFile, enabledConfig, decisionKey = "d:toobig")
        assertEquals(inputFile, tooBigRes.uploadFile)
        assertEquals("original", tooBigRes.videoEncodingForWire)
        assertEquals("not_smaller", tooBigRes.originalReason)
        assertTrue("file:///tmp/too-big.mp4" in fake.deletedRefs, "larger output must be deleted")

        // 4. Encoder exception -> fail open to original (encode_error)
        fake.onCompress = { _, _, _ -> throw IllegalStateException("hardware codec died") }
        val errRes = coordinator.prepareForUpload(inputFile, enabledConfig, decisionKey = "d:err")
        assertEquals(inputFile, errRes.uploadFile)
        assertEquals("original", errRes.videoEncodingForWire)
        assertEquals("encode_error", errRes.originalReason)

        // 5. Encoder stall -> watchdog cancels and fails open to original (encode_stalled)
        fake.onCompress = { _, _, _ -> awaitCancellation() }
        val stallRes = coordinator.prepareForUpload(inputFile, enabledConfig, decisionKey = "d:stall")
        assertEquals(inputFile, stallRes.uploadFile)
        assertEquals("original", stallRes.videoEncodingForWire)
        assertEquals("encode_stalled", stallRes.originalReason)

        // 6. Outer coroutine cancellation propagates CancellationException
        val started = CompletableDeferred<Unit>()
        fake.onCompress = { _, _, _ ->
            started.complete(Unit)
            awaitCancellation()
        }
        val slowCoord =
            VideoSendCompressionCoordinator(
                compressorProvider = { fake },
                stallTimeoutMs = 30_000L,
            )
        val job = async { slowCoord.prepareForUpload(inputFile, enabledConfig, decisionKey = "d:cancel") }
        started.await()
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        Unit
    }

    @Test
    fun sendOriginalUploadsThePickedFileAndDeclaresIt() = runBlocking {
        val fake = FakePlatformVideoCompressor()
        val picked =
            PlatformFile(
                id = "vid-original",
                fileName = "capture.MOV",
                mimeType = "video/quicktime",
                sizeBytes = 50_000_000L,
                fileRef = "file:///picked/capture.MOV",
            )
        val prepared =
            VideoSendCompressionCoordinator(compressorProvider = { fake }).prepareForUpload(
                file = picked,
                config = EffectiveVideoSendCompressionConfig(enabled = true, capability = profileV1, declareVideoEncodingOnWire = true),
                decisionKey = "draft1:vid-original",
                sendOriginal = true,
            )
        assertEquals(picked, prepared.uploadFile)
        assertEquals("original", prepared.videoEncodingForWire)
        assertEquals(0, fake.compressCount)
    }

    @Test
    fun retryReusesLiveTempOutputAndRecoversWhenTempFileEvictedPer19299() = runBlocking {
        val fake = FakePlatformVideoCompressor()
        fake.nextFacts =
            VideoSourceFacts(
                sizeBytes = 50_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 30.0),
                audio = AudioTrackFacts("aac", 128_000, 2),
            )
        var encodeSeq = 0
        fake.onCompress = { _, _, onProgress ->
            encodeSeq += 1
            onProgress(50)
            val ref = "file:///tmp/encoded-$encodeSeq.mp4"
            fake.addTempFile(ref, 12_000_000L)
            PlatformVideoCompressOutput.Compressed(ref, 12_000_000L)
        }
        val coordinator = VideoSendCompressionCoordinator(compressorProvider = { fake })
        val config = EffectiveVideoSendCompressionConfig(enabled = true, capability = profileV1, declareVideoEncodingOnWire = true)
        val inputFile =
            PlatformFile(
                id = "vid-retry",
                fileName = "capture.MOV",
                mimeType = "video/quicktime",
                sizeBytes = 50_000_000L,
                fileRef = "file:///picked/capture.MOV",
            )
        val progressSeen = mutableListOf<VideoCompressionUiProgress?>()

        // First run: encodes to encoded-1.mp4
        val first =
            coordinator.prepareForUpload(
                file = inputFile,
                config = config,
                decisionKey = "draft1:vid-retry",
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
                onProgress = { progressSeen += it },
            )
        assertEquals("client_compressed", first.videoEncodingForWire)
        assertEquals("capture.mp4", first.uploadFile.fileName)
        assertEquals("video/mp4", first.uploadFile.mimeType)
        assertEquals(12_000_000L, first.uploadFile.sizeBytes)
        assertEquals("file:///tmp/encoded-1.mp4", first.tempFileRef)
        assertFalse(first.tempFileMissingOnRetry)
        assertEquals(1, fake.compressCount)
        assertTrue(progressSeen.any { it is VideoCompressionUiProgress.Compressing && it.percent == 50 })
        assertNull(progressSeen.last())

        // Retry 1: temp file still exists -> reuses encoded-1.mp4 without re-encoding
        val retryHit =
            coordinator.prepareForUpload(
                file = inputFile,
                config = config,
                decisionKey = "draft1:vid-retry",
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
            )
        assertEquals("file:///tmp/encoded-1.mp4", retryHit.tempFileRef)
        assertFalse(retryHit.tempFileMissingOnRetry)
        assertEquals(1, fake.compressCount, "must reuse live temp output without re-encoding")

        // Simulate OS evicting temp cache file before Retry 2 (#19299)
        fake.evictTempFile("file:///tmp/encoded-1.mp4")
        val retryRecovered =
            coordinator.prepareForUpload(
                file = inputFile,
                config = config,
                decisionKey = "draft1:vid-retry",
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
                isOriginalReadable = { true },
            )
        assertTrue(retryRecovered.tempFileMissingOnRetry, "caller must know to mint fresh clientRequestId")
        assertFalse(retryRecovered.originalUnreadableError)
        assertEquals("file:///tmp/encoded-2.mp4", retryRecovered.tempFileRef)
        assertEquals(2, fake.compressCount)

        // Verify ThreadComposerDirectUploadClientRequestIds.reset mints a new id on eviction
        val reqIds = ThreadComposerDirectUploadClientRequestIds()
        val idKey = ThreadAttachmentUploadAttemptIdentity(draftKey = "draft1", localAttachmentId = "vid-retry")
        val oldReqId = reqIds.idFor(idKey)
        val newReqId = reqIds.reset(idKey)
        assertNotEquals(oldReqId, newReqId)
        assertEquals(newReqId, reqIds.idFor(idKey))

        // Simulate BOTH temp output AND original picked file gone -> clean originalUnreadableError
        fake.evictTempFile("file:///tmp/encoded-2.mp4")
        val retryUnreadable =
            coordinator.prepareForUpload(
                file = inputFile,
                config = config,
                decisionKey = "draft1:vid-retry",
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
                isOriginalReadable = { false },
            )
        assertTrue(retryUnreadable.tempFileMissingOnRetry)
        assertTrue(retryUnreadable.originalUnreadableError)
        Unit
    }

    @Test
    fun signOutAndServerLossPurgeScopedTempCompressedFilesPer19331() = runBlocking {
        val fake = FakePlatformVideoCompressor()
        fake.nextFacts =
            VideoSourceFacts(
                sizeBytes = 50_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 30.0),
                audio = AudioTrackFacts("aac", 128_000, 2),
            )
        var seq = 0
        fake.onCompress = { _, _, _ ->
            seq += 1
            val ref = "file:///tmp/signout-$seq.mp4"
            fake.addTempFile(ref, 11_000_000L)
            PlatformVideoCompressOutput.Compressed(ref, 11_000_000L)
        }
        val coordinator = VideoSendCompressionCoordinator(compressorProvider = { fake })
        val config = EffectiveVideoSendCompressionConfig(enabled = true, capability = profileV1, declareVideoEncodingOnWire = true)
        val baseVideo = PlatformFile(id = "v", fileName = "v.mov", mimeType = "video/quicktime", sizeBytes = 50_000_000L, fileRef = "file:///v.mov")

        val acctA = coordinator.prepareForUpload(baseVideo, config, decisionKey = "d:a", environmentId = "prod", accountId = "acct-a", serverId = "srv-1")
        val acctB = coordinator.prepareForUpload(baseVideo, config, decisionKey = "d:b", environmentId = "prod", accountId = "acct-b", serverId = "srv-1")
        val unowned = coordinator.prepareForUpload(baseVideo, config, decisionKey = "d:u", environmentId = "prod", accountId = "", serverId = "srv-1")

        // Unknown-account sign-out drops ONLY unowned entries, preserving acctA and acctB
        val droppedUnowned = coordinator.purgeForAccount("prod", null)
        assertEquals(1, droppedUnowned)
        assertTrue(unowned.tempFileRef in fake.deletedRefs)
        assertFalse(acctA.tempFileRef in fake.deletedRefs)
        assertFalse(acctB.tempFileRef in fake.deletedRefs)

        // Signing out acct-a deletes acct-a's temp file, keeping acct-b's
        val droppedA = coordinator.purgeForAccount("prod", "acct-a")
        assertEquals(1, droppedA)
        assertTrue(acctA.tempFileRef in fake.deletedRefs)
        assertFalse(acctB.tempFileRef in fake.deletedRefs)

        // Losing server srv-1 for acct-b deletes acct-b's temp file
        val droppedSrv = coordinator.purgeForServer("srv-1", "acct-b")
        assertEquals(1, droppedSrv)
        assertTrue(acctB.tempFileRef in fake.deletedRefs)
        assertTrue(coordinator.trackedTempFileRefs().isEmpty())
        Unit
    }

    @Test
    fun composerChipDisplayAndTelemetryReflectCompressionStates() {
        val queued = raftComposerUploadDisplay("uploading", transfer = null, compressionProgress = VideoCompressionUiProgress.Queued)
        assertNotNull(queued)
        assertEquals(RaftComposerUploadPhase.CompressingQueued, queued.phase)
        assertNull(queued.percent)

        val mid = raftComposerUploadDisplay("uploading", transfer = null, compressionProgress = VideoCompressionUiProgress.Compressing(42))
        assertNotNull(mid)
        assertEquals(RaftComposerUploadPhase.Compressing, mid.phase)
        assertEquals(42, mid.percent)

        val attrs =
            raftAttachmentUploadFinishedAttrs(
                RaftAttachmentUploadFinished(
                    route = RaftAttachmentUploadRouteChunked,
                    attempt = 1,
                    sizeBytes = 12_000_000L,
                    durationMs = 4_200L,
                    videoEncoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
                    videoProfile = "h264_1080_v1",
                    compressMs = 1_800L,
                    videoInputBytes = 48_000_000L,
                    videoRatioPct = 25,
                )
            )
        assertEquals("client_compressed", attrs["video_encoding"]?.jsonPrimitive?.content)
        assertEquals("h264_1080_v1", attrs["video_profile"]?.jsonPrimitive?.content)
        assertEquals(1800, attrs["compress_ms"]?.jsonPrimitive?.int)
        assertEquals("10-50MB", attrs["video_input_bytes_bucket"]?.jsonPrimitive?.content)
        assertEquals(25, attrs["video_ratio_pct"]?.jsonPrimitive?.int)
        assertFalse("video_original_reason" in attrs)
    }

    @Test
    fun directCoordinatorCompressesVideoBeforeChunkedUploadAndRespectsDiagnosticsForceOff() = runBlocking {
        val fakeCompressor = FakePlatformVideoCompressor()
        fakeCompressor.nextFacts =
            VideoSourceFacts(
                sizeBytes = 40_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 30.0),
                audio = AudioTrackFacts("aac", 128_000, 2),
            )
        val compressedBytes = ByteArray(24) { (it + 7).toByte() }
        val compressedRef = "file:///tmp/coord-compressed.mp4"
        fakeCompressor.onCompress = { _, _, _ ->
            fakeCompressor.addTempFile(compressedRef, compressedBytes.size.toLong())
            PlatformVideoCompressOutput.Compressed(compressedRef, compressedBytes.size.toLong())
        }
        val videoCoordinator = VideoSendCompressionCoordinator(compressorProvider = { fakeCompressor })
        val resumeStore = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        var capturedCreate: AttachmentUploadSessionCreateRequest? = null
        val uploadedPartRanges = mutableListOf<Pair<Long, Long>>()
        val uploadUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val attachmentUuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

        val gateway =
            object : DirectAttachmentUploadSessionGateway {
                override suspend fun capabilities(): DataResult<AttachmentUploadCapabilities> =
                    DataResult.Content(
                        AttachmentUploadCapabilities(
                            maxBytes = 200_000_000L,
                            directUploadEnabled = true,
                            directUploadThresholdBytes = 10L,
                            chunkedUpload =
                                AttachmentChunkedUploadCapability(
                                    minBytes = 16L,
                                    partSizeBytes = 12L,
                                    maxConcurrency = 2,
                                    sessionExpiresInSeconds = 21_600,
                                ),
                            videoCompression = profileV1,
                        )
                    )

                override suspend fun prepare(file: PlatformFile): DataResult<PlatformFile> =
                    when (file.fileRef) {
                        "file:///picked/big.MOV" -> DataResult.Content(file.copy(sizeBytes = 40_000_000L))
                        compressedRef -> DataResult.Content(file.copy(sizeBytes = compressedBytes.size.toLong()))
                        else -> DataResult.Error(ScreenError("attachment_size_unavailable", retryable = false))
                    }

                override suspend fun create(request: AttachmentUploadSessionCreateRequest): DataResult<AttachmentUploadSessionCreateResult> {
                    capturedCreate = request
                    return DataResult.Content(
                        AttachmentUploadSessionCreateResult(
                            uploadId = uploadUuid,
                            attachmentId = AttachmentId(attachmentUuid),
                            state = "pending",
                            expiresAt = "2026-12-31T23:59:59Z",
                            chunked =
                                AttachmentUploadChunkedPlan(
                                    partSizeBytes = 12L,
                                    partCount = 2,
                                    maxConcurrency = 2,
                                    parts =
                                        listOf(
                                            AttachmentUploadPartUrl(1, "https://r2.test/p1", mapOf("Content-Length" to "12")),
                                            AttachmentUploadPartUrl(2, "https://r2.test/p2", mapOf("Content-Length" to "12")),
                                        ),
                                    partUrlsExpireAt = "2026-12-31T23:59:59Z",
                                ),
                        )
                    )
                }

                override suspend fun put(
                    upload: AttachmentUploadSessionPut,
                    file: PlatformFile,
                    onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
                ): DataResult<Unit> = error("expected chunked path")

                override suspend fun putPart(
                    part: AttachmentUploadPartUrl,
                    file: PlatformFile,
                    offsetBytes: Long,
                    lengthBytes: Long,
                    onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
                ): DataResult<AttachmentUploadPartPutOutcome> {
                    assertEquals(compressedRef, file.fileRef)
                    uploadedPartRanges += offsetBytes to lengthBytes
                    return DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
                }

                override suspend fun complete(uploadId: String): DataResult<AttachmentUploadSessionCompleteResult> =
                    DataResult.Content(
                        AttachmentUploadSessionCompleteResult(
                            uploadId = uploadId,
                            state = "completed",
                            attachment =
                                Attachment(
                                    id = AttachmentId(attachmentUuid),
                                    name = "big.mp4",
                                    mimeType = "video/mp4",
                                    sizeLabel = "24 B",
                                    sizeBytes = compressedBytes.size.toLong(),
                                    videoEncoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
                                ),
                        )
                    )

                override suspend fun cancel(uploadId: String): DataResult<AttachmentUploadSessionView> =
                    DataResult.Content(AttachmentUploadSessionView(uploadId, "canceled", "2026-12-31T23:59:59Z"))

                override suspend fun status(uploadId: String): DataResult<AttachmentUploadSessionView> =
                    DataResult.Content(AttachmentUploadSessionView(uploadId, "canceled", "2026-12-31T23:59:59Z"))

                override suspend fun computeHeadSha256(file: PlatformFile, headBytes: Long): String = "deadbeef"
            }

        var now = 10_000L
        val overrideRegistry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        val authority =
            RaftExpectedAuthBinding(
                accountId = "acct-1",
                accessToken = "tok",
                refreshToken = "ref",
                serverId = "srv-1",
                environmentId = "prod",
            )
        val coordinator =
            DirectAttachmentUploadCoordinator(
                gateway = gateway,
                authority = authority,
                resumeKeyStore = resumeStore,
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                nowMillis = { now },
                videoCompressionCoordinator = videoCoordinator,
                videoCompressionOverrideRegistry = overrideRegistry,
            )

        val pickedVideo =
            PlatformFile(
                id = "local-vid-1",
                fileName = "big.MOV",
                mimeType = "video/quicktime",
                sizeBytes = 40_000_000L,
                fileRef = "file:///picked/big.MOV",
            )
        val result = assertIs<DataResult.Content<DirectAttachmentUploadBatch>>(coordinator.upload(ChannelId("ch-1"), listOf(pickedVideo)))
        assertEquals(1, result.data.uploads.size)
        val create = assertNotNull(capturedCreate)
        assertEquals("big.mp4", create.filename)
        assertEquals("video/mp4", create.mimeType)
        assertEquals(compressedBytes.size.toLong(), create.sizeBytes)
        assertEquals(ATTACHMENT_UPLOAD_TRANSFER_CHUNKED, create.transfer)
        assertEquals(ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED, create.videoEncoding)
        assertEquals(listOf(0L to 12L, 12L to 12L), uploadedPartRanges.sortedBy { it.first })
        assertTrue(compressedRef in fakeCompressor.deletedRefs, "temp compressed file must be cleaned up after completion")

        // Verify resume key rejects mismatched videoEncoding (original vs client_compressed)
        resumeStore.put(
            ChunkedUploadResumeEntry(
                uploadId = uploadUuid,
                clientRequestId = "req-1",
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
                channelId = "ch-1",
                filename = "big.mp4",
                sizeBytes = 24L,
                headBytes = 12L,
                headSha256 = "deadbeef",
                savedAtMs = now,
                videoEncoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
            )
        )
        assertEquals(
            ChunkedUploadResumeKeyMatch.Match,
            matchChunkedUploadResumeKey(
                store = resumeStore,
                uploadId = uploadUuid,
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
                sizeBytes = 24L,
                computeHeadSha256 = { "deadbeef" },
                expectedVideoEncoding = ATTACHMENT_VIDEO_ENCODING_CLIENT_COMPRESSED,
            )
        )
        assertEquals(
            ChunkedUploadResumeKeyMatch.Mismatch,
            matchChunkedUploadResumeKey(
                store = resumeStore,
                uploadId = uploadUuid,
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
                sizeBytes = 24L,
                computeHeadSha256 = { "deadbeef" },
                expectedVideoEncoding = ATTACHMENT_VIDEO_ENCODING_ORIGINAL,
            )
        )

        // Verify Diagnostics ForceOff bypasses compression completely inside DirectAttachmentUploadCoordinator
        overrideRegistry.configureEntitlement(true)
        overrideRegistry.setMode(VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        val inspectBefore = fakeCompressor.inspectCount
        val compressBefore = fakeCompressor.compressCount
        capturedCreate = null
        val forceOffGateway =
            object : DirectAttachmentUploadSessionGateway by gateway {
                override suspend fun prepare(file: PlatformFile): DataResult<PlatformFile> =
                    DataResult.Content(file.copy(sizeBytes = 12L))

                override suspend fun create(request: AttachmentUploadSessionCreateRequest): DataResult<AttachmentUploadSessionCreateResult> {
                    capturedCreate = request
                    return DataResult.Content(
                        AttachmentUploadSessionCreateResult(
                            uploadId = uploadUuid,
                            attachmentId = AttachmentId(attachmentUuid),
                            state = "pending",
                            expiresAt = "2026-12-31T23:59:59Z",
                            upload =
                                AttachmentUploadSessionPut(
                                    method = "PUT",
                                    url = "https://r2.test/single",
                                    headers = mapOf("Content-Type" to "video/quicktime", "If-None-Match" to "*"),
                                ),
                        )
                    )
                }

                override suspend fun put(
                    upload: AttachmentUploadSessionPut,
                    file: PlatformFile,
                    onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
                ): DataResult<Unit> = DataResult.Content(Unit)
            }
        val forceOffCoordinator =
            DirectAttachmentUploadCoordinator(
                gateway = forceOffGateway,
                authority = authority,
                resumeKeyStore = resumeStore,
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                nowMillis = { now },
                videoCompressionCoordinator = videoCoordinator,
                videoCompressionOverrideRegistry = overrideRegistry,
            )
        assertIs<DataResult.Content<DirectAttachmentUploadBatch>>(
            forceOffCoordinator.upload(ChannelId("ch-1"), listOf(pickedVideo.copy(id = "local-vid-2")))
        )
        assertEquals(inspectBefore, fakeCompressor.inspectCount, "ForceOff must not inspect video")
        assertEquals(compressBefore, fakeCompressor.compressCount, "ForceOff must not compress video")
        assertEquals("big.MOV", capturedCreate?.filename)
        assertEquals("video/quicktime", capturedCreate?.mimeType)
        assertNull(capturedCreate?.videoEncoding, "ForceOff must omit videoEncoding")
        Unit
    }

    @Test
    fun videoCompressionBeforeUploadPermitDoesNotStarveConcurrentImageUpload() = runBlocking {
        val fake = FakePlatformVideoCompressor()
        fake.nextFacts =
            VideoSourceFacts(
                sizeBytes = 50_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 30.0),
                audio = AudioTrackFacts("aac", 128_000, 2),
            )
        val firstVideoCompressing = CompletableDeferred<Unit>()
        val releaseVideoCompression = CompletableDeferred<Unit>()
        var encodeIndex = 0
        fake.onCompress = { _, _, _ ->
            val seq = ++encodeIndex
            if (seq == 1) {
                firstVideoCompressing.complete(Unit)
                releaseVideoCompression.await()
            }
            val ref = "file:///tmp/non-starving-$seq.mp4"
            fake.addTempFile(ref, 12_000_000L)
            PlatformVideoCompressOutput.Compressed(ref, 12_000_000L)
        }
        val videoCoordinator = VideoSendCompressionCoordinator(compressorProvider = { fake })
        val enabledConfig =
            EffectiveVideoSendCompressionConfig(
                enabled = true,
                capability = profileV1,
                declareVideoEncodingOnWire = true,
            )
        // Strictest possible upload semaphore (single permit): if video compression held the permit,
        // the concurrent image upload could never start until compression finished.
        val uploadSemaphore = Semaphore(permits = 1)
        val completionOrder = mutableListOf<String>()
        val orderLock = SynchronizedObject()

        val videoFile =
            PlatformFile(
                id = "vid-blocked",
                fileName = "clip.MOV",
                mimeType = "video/quicktime",
                sizeBytes = 50_000_000L,
                fileRef = "file:///picked/clip.MOV",
            )
        val imageFile =
            PlatformFile(
                id = "img-fast",
                fileName = "photo.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 2_000_000L,
                fileRef = "file:///picked/photo.jpg",
            )

        val videoJob =
            async {
                runThreadAttachmentUploadWithCompressionBeforePermit(
                    semaphore = uploadSemaphore,
                    prepareBeforePermit = {
                        val prepared =
                            videoCoordinator.prepareForUpload(
                                file = videoFile,
                                config = enabledConfig,
                                decisionKey = "draft:vid-blocked",
                            )
                        DataResult.Content(prepared.uploadFile)
                    },
                    uploadWithPermit = { candidate ->
                        synchronized(orderLock) { completionOrder += "video:${candidate.fileName}" }
                        DataResult.Content(candidate.fileName)
                    },
                )
            }

        // Wait until the video is actively blocked inside compression.
        firstVideoCompressing.await()

        // Concurrent image upload must acquire the 1-permit upload semaphore and finish immediately
        // without waiting for video compression to complete.
        val imageResult =
            runThreadAttachmentUploadWithCompressionBeforePermit(
                semaphore = uploadSemaphore,
                prepareBeforePermit = { DataResult.Content(imageFile) },
                uploadWithPermit = { candidate ->
                    synchronized(orderLock) { completionOrder += "image:${candidate.fileName}" }
                    DataResult.Content(candidate.fileName)
                },
            )
        val imageContent = assertIs<DataResult.Content<String>>(imageResult)
        assertEquals("photo.jpg", imageContent.data)
        assertTrue(videoJob.isActive, "image must finish while video is still blocked in compression")

        releaseVideoCompression.complete(Unit)
        val videoContent = assertIs<DataResult.Content<String>>(videoJob.await())
        assertEquals("clip.mp4", videoContent.data)
        assertEquals(listOf("image:photo.jpg", "video:clip.mp4"), completionOrder)
        Unit
    }

    @Test
    fun isoBmffMp3InMp4FixtureSkipsCompressionAndEmitsUnreadableAudioTrackTelemetry() = runBlocking {
        // Exact clip2-mp3.mp4 layout: ftyp + moov(mvhd + vide trak + soun trak w/ mp4a/esds 0x6b MP3) + mdat
        val mp3EsdsPayload =
            byteArrayOf(
                0x00, 0x00, 0x00, 0x00, // FullBox version/flags
                0x03, 0x19, // ES_DescrTag, length
                0x00, 0x02, 0x00, // ES_ID, flags
                0x04, 0x11, // DecoderConfigDescrTag, length
                0x6B, // objectTypeIndication = 0x6b (MPEG-1 Audio / MP3)
                0x15, // streamType = audio
                0x00, 0x00, 0x00, // bufferSizeDB
                0x00, 0x01, 0xF4.toByte(), 0x00, // maxBitrate
                0x00, 0x01, 0xF4.toByte(), 0x00, // avgBitrate
                0x06, 0x01, 0x02, // SLConfigDescrTag
            )
        val mp4aEntry =
            isoBox(
                "mp4a",
                ByteArray(28) + isoBox("esds", mp3EsdsPayload),
            )
        val soundStsd = isoFullBox("stsd", ByteArray(4) { if (it == 3) 1 else 0 } + mp4aEntry)
        val videTrak = isoTrakBox(handlerType = "vide", extraMinfChild = isoBox("stbl", ByteArray(8)))
        val sounTrak = isoTrakBox(handlerType = "soun", extraMinfChild = isoBox("stbl", soundStsd))
        val mp3InMp4Bytes =
            concatBytes(
                isoFtypBox(),
                isoBox("moov", concatBytes(isoBox("mvhd", ByteArray(32)), videTrak, sounTrak)),
                isoBox("mdat", ByteArray(64) { 0x5A }),
            )

        val probeFoundAudio = isoBmffHasAudioTrack(mp3InMp4Bytes)
        assertTrue(probeFoundAudio, "MP3-in-MP4 fixture with hdlr='soun' must be detected as having audio")

        // Plan must immediately return Original("unreadable_audio_track") for BOTH large HEVC (would Encode)
        // and small AVC (would otherwise return already_small).
        val largeFacts =
            VideoSourceFacts(
                sizeBytes = 40_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 30.0),
                audio = null,
                containerHasUnreadableAudioTrack = probeFoundAudio,
            )
        val largePlan = assertIs<VideoCompressPlan.Original>(planVideoCompression(largeFacts, profileV1))
        assertEquals("unreadable_audio_track", largePlan.reason)

        val smallAvcFacts =
            VideoSourceFacts(
                sizeBytes = 2_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.AVC, 1280, 720, hdr = false, frameRate = 30.0),
                audio = null,
                containerHasUnreadableAudioTrack = probeFoundAudio,
            )
        val smallPlan = assertIs<VideoCompressPlan.Original>(planVideoCompression(smallAvcFacts, profileV1))
        assertEquals("unreadable_audio_track", smallPlan.reason)

        // Coordinator prepares original untouched file + emits video_original_reason=unreadable_audio_track
        val fakeCompressor = FakePlatformVideoCompressor()
        fakeCompressor.nextFacts = largeFacts
        val videoCoordinator = VideoSendCompressionCoordinator(compressorProvider = { fakeCompressor })
        val enabledConfig =
            EffectiveVideoSendCompressionConfig(
                enabled = true,
                capability = profileV1,
                declareVideoEncodingOnWire = true,
            )
        val pickedFile =
            PlatformFile(
                id = "local-mp3-mp4",
                fileName = "clip2-mp3.mp4",
                mimeType = "video/mp4",
                sizeBytes = 40_000_000L,
                fileRef = "file:///picked/clip2-mp3.mp4",
            )
        val prepared =
            videoCoordinator.prepareForUpload(
                file = pickedFile,
                config = enabledConfig,
                decisionKey = "draft:clip2-mp3",
                environmentId = "prod",
                accountId = "acct-1",
                serverId = "srv-1",
            )
        assertEquals(0, fakeCompressor.compressCount, "encoder must not run when container has unreadable audio track")
        assertEquals(pickedFile, prepared.uploadFile)
        assertEquals(ATTACHMENT_VIDEO_ENCODING_ORIGINAL, prepared.effectiveEncoding)
        assertEquals(ATTACHMENT_VIDEO_ENCODING_ORIGINAL, prepared.videoEncodingForWire)
        assertEquals("unreadable_audio_track", prepared.originalReason)
        assertNull(prepared.tempFileRef)

        val timingRecorder = RaftAttachmentUploadTimingRecorder(elapsedMs = { 500L })
        timingRecorder.recordVideoCompression(
            encoding = assertNotNull(prepared.effectiveEncoding),
            originalReason = prepared.originalReason,
            profile = prepared.profile,
            compressMs = prepared.compressMs,
            inputBytes = prepared.inputSizeBytes,
            outputBytes = prepared.outputSizeBytes,
        )
        val snap = timingRecorder.snapshot()
        assertEquals(ATTACHMENT_VIDEO_ENCODING_ORIGINAL, snap.videoEncoding)
        assertEquals("unreadable_audio_track", snap.videoOriginalReason)
        val attrs =
            raftAttachmentUploadFinishedAttrs(
                RaftAttachmentUploadFinished(
                    route = RaftAttachmentUploadRouteDirect,
                    attempt = 1,
                    sizeBytes = 40_000_000L,
                    durationMs = 500L,
                    videoEncoding = snap.videoEncoding,
                    videoOriginalReason = snap.videoOriginalReason,
                    videoProfile = snap.videoProfile,
                    compressMs = snap.compressMs,
                    videoInputBytes = snap.videoInputBytes,
                    videoRatioPct = snap.videoRatioPct,
                )
            )
        assertEquals("original", attrs["video_encoding"]?.jsonPrimitive?.content)
        assertEquals("unreadable_audio_track", attrs["video_original_reason"]?.jsonPrimitive?.content)
        val logLine = raftAttachmentUploadFinishedLogLine(attrs, timingRecorder.traceIds.traceId)
        assertTrue(logLine.startsWith("thread_composer_attachment_upload_finished "))
        assertTrue("video_original_reason=unreadable_audio_track" in logLine)

        // DirectAttachmentUploadCoordinator also uploads the original untouched file with videoEncoding="original".
        var capturedCreate: AttachmentUploadSessionCreateRequest? = null
        var uploadedFileRef: String? = null
        val uploadUuid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        val attachmentUuid = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
        val gateway =
            object : DirectAttachmentUploadSessionGateway {
                override suspend fun capabilities(): DataResult<AttachmentUploadCapabilities> =
                    DataResult.Content(
                        AttachmentUploadCapabilities(
                            maxBytes = 200_000_000L,
                            directUploadEnabled = true,
                            directUploadThresholdBytes = 10L,
                            videoCompression = profileV1,
                        )
                    )

                override suspend fun prepare(file: PlatformFile): DataResult<PlatformFile> =
                    DataResult.Content(file.copy(sizeBytes = 40_000_000L))

                override suspend fun create(request: AttachmentUploadSessionCreateRequest): DataResult<AttachmentUploadSessionCreateResult> {
                    capturedCreate = request
                    return DataResult.Content(
                        AttachmentUploadSessionCreateResult(
                            uploadId = uploadUuid,
                            attachmentId = AttachmentId(attachmentUuid),
                            state = "pending",
                            expiresAt = "2026-12-31T23:59:59Z",
                            upload =
                                AttachmentUploadSessionPut(
                                    method = "PUT",
                                    url = "https://r2.test/original-mp3-mp4",
                                    headers = mapOf("Content-Type" to "video/mp4", "If-None-Match" to "*"),
                                ),
                        )
                    )
                }

                override suspend fun put(
                    upload: AttachmentUploadSessionPut,
                    file: PlatformFile,
                    onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
                ): DataResult<Unit> {
                    uploadedFileRef = file.fileRef
                    return DataResult.Content(Unit)
                }

                override suspend fun complete(uploadId: String): DataResult<AttachmentUploadSessionCompleteResult> =
                    DataResult.Content(
                        AttachmentUploadSessionCompleteResult(
                            uploadId = uploadId,
                            state = "completed",
                            attachment =
                                Attachment(
                                    id = AttachmentId(attachmentUuid),
                                    name = "clip2-mp3.mp4",
                                    mimeType = "video/mp4",
                                    sizeLabel = "40 MB",
                                    sizeBytes = 40_000_000L,
                                    videoEncoding = ATTACHMENT_VIDEO_ENCODING_ORIGINAL,
                                ),
                        )
                    )

                override suspend fun cancel(uploadId: String): DataResult<AttachmentUploadSessionView> =
                    DataResult.Content(AttachmentUploadSessionView(uploadId, "canceled", "2026-12-31T23:59:59Z"))

                override suspend fun status(uploadId: String): DataResult<AttachmentUploadSessionView> =
                    DataResult.Content(AttachmentUploadSessionView(uploadId, "canceled", "2026-12-31T23:59:59Z"))
            }

        var now = 20_000L
        val overrideRegistry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        val authority =
            RaftExpectedAuthBinding(
                accountId = "acct-1",
                accessToken = "tok",
                refreshToken = "ref",
                serverId = "srv-1",
                environmentId = "prod",
            )
        val directCoordinator =
            DirectAttachmentUploadCoordinator(
                gateway = gateway,
                authority = authority,
                nowMillis = { now },
                videoCompressionCoordinator = videoCoordinator,
                videoCompressionOverrideRegistry = overrideRegistry,
            )
        val uploadResult = directCoordinator.upload(ChannelId("ch-1"), listOf(pickedFile))
        assertIs<DataResult.Content<DirectAttachmentUploadBatch>>(uploadResult)
        assertEquals(0, fakeCompressor.compressCount, "encoder must not run when container has unreadable audio track")
        assertEquals("file:///picked/clip2-mp3.mp4", uploadedFileRef, "original untouched file must be uploaded")
        val create = assertNotNull(capturedCreate)
        assertEquals("clip2-mp3.mp4", create.filename)
        assertEquals("video/mp4", create.mimeType)
        assertEquals(40_000_000L, create.sizeBytes)
        assertEquals(ATTACHMENT_VIDEO_ENCODING_ORIGINAL, create.videoEncoding)
        Unit
    }

    @Test
    fun isoBmffMoovAtEndAndLargeSizeSkipsMdatWithoutReadingPayload() {
        val ftyp = isoFtypBox()
        val mdatPayloadSize = 4096
        val mdat = isoBox("mdat", ByteArray(mdatPayloadSize) { 0x7E })
        val moov =
            isoBox(
                "moov",
                concatBytes(
                    isoBox("mvhd", ByteArray(32)),
                    isoTrakBox("vide"),
                    isoTrakBox("soun"),
                ),
            )
        val fullBytes = concatBytes(ftyp, mdat, moov)
        val mdatPayloadStart = ftyp.size.toLong() + 8L
        val mdatEnd = ftyp.size.toLong() + mdat.size.toLong()

        val readRanges = mutableListOf<LongRange>()
        val trackingSource =
            object : IsoBmffRandomAccessSource {
                override val sizeBytes: Long = fullBytes.size.toLong()

                override fun readAt(offset: Long, length: Int): ByteArray? {
                    if (offset < 0L || length <= 0 || offset >= sizeBytes) return null
                    val start = offset.toInt()
                    val end = minOf(fullBytes.size, start + length)
                    readRanges += offset until end.toLong()
                    return fullBytes.copyOfRange(start, end)
                }
            }

        assertTrue(isoBmffHasAudioTrack(trackingSource), "moov-at-end must detect soun track")
        val touchedMdatPayload =
            readRanges.any { range ->
                // Header reads at ftyp.size (up to 16 bytes) may inspect the 8-byte largesize lookahead;
                // the bulk of mdat payload must never be read.
                range.last >= mdatPayloadStart + 8L && range.first < mdatEnd
            }
        assertFalse(touchedMdatPayload, "random-access probe must seek over mdat instead of reading payload: $readRanges")

        // Virtual 5 GiB mdat using 64-bit largesize (size == 1) followed by size == 0 (to EOF) moov.
        val virtualMdatSize = 5_000_000_000L
        val virtualMdatHeader = isoLargeBoxHeader("mdat", virtualMdatSize)
        val moovPayload = concatBytes(isoBox("mvhd", ByteArray(16)), isoTrakBox("soun"))
        val moovSizeZeroBox = concatBytes(isoSizeZeroBoxHeader("moov"), moovPayload)
        val moovStart = ftyp.size.toLong() + virtualMdatSize
        val totalVirtualSize = moovStart + moovSizeZeroBox.size.toLong()
        val virtualLargeSource =
            object : IsoBmffRandomAccessSource {
                override val sizeBytes: Long = totalVirtualSize

                override fun readAt(offset: Long, length: Int): ByteArray? {
                    if (offset < 0L || length <= 0 || offset >= sizeBytes) return null
                    val ftypEnd = ftyp.size.toLong()
                    val mdatHeaderEnd = ftypEnd + virtualMdatHeader.size.toLong()
                    return when {
                        offset < ftypEnd -> {
                            val start = offset.toInt()
                            val end = minOf(ftyp.size, start + length)
                            ftyp.copyOfRange(start, end)
                        }
                        offset < mdatHeaderEnd -> {
                            val start = (offset - ftypEnd).toInt()
                            val end = minOf(virtualMdatHeader.size, start + length)
                            virtualMdatHeader.copyOfRange(start, end)
                        }
                        offset >= moovStart -> {
                            val start = (offset - moovStart).toInt()
                            val end = minOf(moovSizeZeroBox.size, start + length)
                            moovSizeZeroBox.copyOfRange(start, end)
                        }
                        else -> error("probe attempted to read inside virtual 5 GiB mdat at offset=$offset")
                    }
                }
            }
        assertTrue(isoBmffHasAudioTrack(virtualLargeSource), "64-bit largesize mdat + size=0 moov must detect soun track")
    }

    @Test
    fun isoBmffVideoOnlyMp4AllowsNormalSilentCompression() {
        val videoOnlyBytes =
            concatBytes(
                isoFtypBox(),
                isoBox("moov", concatBytes(isoBox("mvhd", ByteArray(32)), isoTrakBox("vide"))),
                isoBox("mdat", ByteArray(128)),
            )
        val hasAudio = isoBmffHasAudioTrack(videoOnlyBytes)
        assertFalse(hasAudio, "video-only MP4 must not be flagged as having an unreadable audio track")

        val silentFacts =
            VideoSourceFacts(
                sizeBytes = 40_000_000L,
                durationSec = 10.0,
                video = VideoTrackFacts(VideoSourceCodec.HEVC, 3840, 2160, hdr = false, frameRate = 30.0),
                audio = null,
                containerHasUnreadableAudioTrack = hasAudio,
            )
        val plan = assertIs<VideoCompressPlan.Encode>(planVideoCompression(silentFacts, profileV1))
        assertEquals(VideoAudioPlan.None, plan.audio)
    }

    @Test
    fun isoBmffMalformedTruncatedAndGarbageInputsFailSafelyFalse() {
        assertFalse(isoBmffHasAudioTrack(ByteArray(0)))
        assertFalse(isoBmffHasAudioTrack(byteArrayOf(0x00, 0x00, 0x00)))
        // Non-MP4 PNG / EBML / plain text garbage
        assertFalse(isoBmffHasAudioTrack(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00)))
        assertFalse(isoBmffHasAudioTrack("not a video file at all".encodeToByteArray()))

        // Truncated moov (declared size exceeds EOF)
        val truncatedMoov =
            concatBytes(
                isoFtypBox(),
                byteArrayOf(0x00, 0x00, 0x04, 0x00, 'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte()),
                ByteArray(16),
            )
        assertFalse(isoBmffHasAudioTrack(truncatedMoov))

        // Invalid box size in 2..7
        val invalidSize =
            concatBytes(
                isoFtypBox(),
                byteArrayOf(0x00, 0x00, 0x00, 0x03, 'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte()),
            )
        assertFalse(isoBmffHasAudioTrack(invalidSize))

        // Corrupt 64-bit largesize (< 16 and negative signed 64-bit)
        val tinyLargeSize = concatBytes(isoFtypBox(), isoLargeBoxHeader("moov", 8L), ByteArray(32))
        assertFalse(isoBmffHasAudioTrack(tinyLargeSize))
        val negativeLargeSize = concatBytes(isoFtypBox(), isoLargeBoxHeader("moov", -1L), ByteArray(32))
        assertFalse(isoBmffHasAudioTrack(negativeLargeSize))

        // Truncated hdlr (< 12 bytes payload)
        val shortHdlr =
            concatBytes(
                isoFtypBox(),
                isoBox("moov", isoBox("trak", isoBox("mdia", isoBox("hdlr", ByteArray(8))))),
            )
        assertFalse(isoBmffHasAudioTrack(shortHdlr))

        // Hop-limit bound: hundreds of tiny free boxes before moov must terminate cleanly
        val freeBoxes = ByteArray(300 * 8)
        for (i in 0 until 300) {
            val base = i * 8
            freeBoxes[base + 3] = 8
            freeBoxes[base + 4] = 'f'.code.toByte()
            freeBoxes[base + 5] = 'r'.code.toByte()
            freeBoxes[base + 6] = 'e'.code.toByte()
            freeBoxes[base + 7] = 'e'.code.toByte()
        }
        val boundedStress =
            concatBytes(
                isoFtypBox(),
                freeBoxes,
                isoBox("moov", isoTrakBox("soun")),
            )
        assertFalse(isoBmffHasAudioTrack(boundedStress))
    }

    @Test
    fun normalizeAacTargetSampleRateCoversStandardClampedAndFallbackRates() {
        assertEquals(48000.0, normalizeAacTargetSampleRate(48000.0))
        assertEquals(48000.0, normalizeAacTargetSampleRate(96000.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(44100.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(32000.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(24000.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(22050.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(16000.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(12000.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(11025.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(8000.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(30000.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(0.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(-1.0))
        assertEquals(44100.0, normalizeAacTargetSampleRate(Double.NaN))
        assertEquals(44100.0, normalizeAacTargetSampleRate(Double.POSITIVE_INFINITY))
        assertEquals(44100.0, normalizeAacTargetSampleRate(null))
    }

    private fun isoFtypBox(): ByteArray =
        isoBox(
            "ftyp",
            concatBytes(
                "isom".encodeToByteArray(),
                byteArrayOf(0x00, 0x00, 0x02, 0x00),
                "isomiso2avc1mp41".encodeToByteArray(),
            ),
        )

    private fun isoTrakBox(handlerType: String, extraMinfChild: ByteArray = ByteArray(0)): ByteArray {
        val hdlrPayload =
            concatBytes(
                ByteArray(4), // version + flags
                ByteArray(4), // pre_defined / component_type
                handlerType.encodeToByteArray(),
                ByteArray(12), // reserved
                byteArrayOf(0x00), // empty C-string name
            )
        val mdiaPayload =
            concatBytes(
                isoBox("mdhd", ByteArray(24)),
                isoBox("hdlr", hdlrPayload),
                if (extraMinfChild.isNotEmpty()) isoBox("minf", extraMinfChild) else ByteArray(0),
            )
        return isoBox(
            "trak",
            concatBytes(
                isoBox("tkhd", ByteArray(24)),
                isoBox("mdia", mdiaPayload),
            ),
        )
    }

    private fun isoBox(type: String, payload: ByteArray): ByteArray {
        require(type.length == 4)
        val totalSize = 8 + payload.size
        val out = ByteArray(totalSize)
        out[0] = ((totalSize ushr 24) and 0xFF).toByte()
        out[1] = ((totalSize ushr 16) and 0xFF).toByte()
        out[2] = ((totalSize ushr 8) and 0xFF).toByte()
        out[3] = (totalSize and 0xFF).toByte()
        for (i in 0 until 4) {
            out[4 + i] = type[i].code.toByte()
        }
        payload.copyInto(out, destinationOffset = 8)
        return out
    }

    private fun isoFullBox(type: String, bodyAfterVersionFlags: ByteArray): ByteArray =
        isoBox(type, ByteArray(4) + bodyAfterVersionFlags)

    private fun isoLargeBoxHeader(type: String, largeSize: Long): ByteArray {
        require(type.length == 4)
        val out = ByteArray(16)
        out[3] = 1
        for (i in 0 until 4) {
            out[4 + i] = type[i].code.toByte()
        }
        for (i in 0 until 8) {
            out[8 + i] = ((largeSize ushr (56 - i * 8)) and 0xFFL).toByte()
        }
        return out
    }

    private fun isoSizeZeroBoxHeader(type: String): ByteArray {
        require(type.length == 4)
        val out = ByteArray(8)
        for (i in 0 until 4) {
            out[4 + i] = type[i].code.toByte()
        }
        return out
    }

    private fun concatBytes(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (part in parts) {
            part.copyInto(out, destinationOffset = pos)
            pos += part.size
        }
        return out
    }
}

private class FakePlatformVideoCompressor : RaftPlatformVideoCompressor {
    private val lock = SynchronizedObject()
    override var isAvailable: Boolean = true
    var inspectCount: Int = 0
    var compressCount: Int = 0
    var nextFacts: VideoSourceFacts? = null
    var onCompress: suspend (PlatformFile, VideoCompressPlan.Encode, (Int) -> Unit) -> PlatformVideoCompressOutput = { _, _, _ ->
        PlatformVideoCompressOutput.FallbackOriginal("no_encoder")
    }
    private val liveTempFiles = LinkedHashMap<String, Long>()
    val deletedRefs = mutableListOf<String>()

    fun addTempFile(ref: String, sizeBytes: Long) {
        synchronized(lock) { liveTempFiles[ref] = sizeBytes }
    }

    fun evictTempFile(ref: String) {
        synchronized(lock) { liveTempFiles.remove(ref) }
    }

    override suspend fun inspect(file: PlatformFile): VideoSourceFacts? {
        inspectCount += 1
        return nextFacts
    }

    override suspend fun compress(
        file: PlatformFile,
        plan: VideoCompressPlan.Encode,
        onProgress: (percent: Int) -> Unit,
    ): PlatformVideoCompressOutput {
        compressCount += 1
        return onCompress(file, plan, onProgress)
    }

    override suspend fun tempFileExists(fileRef: String): Boolean =
        synchronized(lock) { (liveTempFiles[fileRef] ?: 0L) > 0L }

    override fun deleteTempFile(fileRef: String) {
        synchronized(lock) {
            liveTempFiles.remove(fileRef)
            deletedRefs += fileRef
        }
    }

    override fun sweepOrphanedTempFiles(keepFileRefs: Set<String>, maxAgeMillis: Long) = Unit
}
