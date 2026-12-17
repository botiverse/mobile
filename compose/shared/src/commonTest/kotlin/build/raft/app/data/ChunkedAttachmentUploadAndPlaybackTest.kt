package build.raft.app.data

import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.network.RaftWireTransferProgress
import build.raft.app.raftSha256Hex
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChunkedAttachmentUploadAndPlaybackTest {
    @Test
    fun streamingSha256MatchesOneShotAcrossChunkBoundaries() {
        val samples =
            listOf(
                ByteArray(0),
                "hello raft chunked upload".encodeToByteArray(),
                ByteArray(64) { it.toByte() },
                ByteArray(130_005) { idx -> ((idx * 31 + 7) and 0xff).toByte() },
            )
        samples.forEach { bytes ->
            val streaming = RaftStreamingSha256()
            var offset = 0
            while (offset < bytes.size) {
                val step = minOf(137, bytes.size - offset)
                streaming.update(bytes, offset, step)
                offset += step
            }
            assertEquals(raftSha256Hex(bytes), streaming.finishHex())
        }
    }

    @Test
    fun transferChunkedPartsRespectsMaxConcurrencyAndReportsMonotonicAggregateProgress() = runBlocking {
        val lock = SynchronizedObject()
        var active = 0
        var peakActive = 0
        val progressBytes = mutableListOf<Long>()
        val stats = ChunkedUploadTransferStats()
        val payload = ByteArray(20) { (it + 1).toByte() }
        val file =
            PlatformFile(
                id = "local-1",
                fileName = "big.mp4",
                mimeType = "video/mp4",
                sizeBytes = 20L,
                bytes = payload,
            )
        val initialUrls =
            (1..5).associateWith { partNum ->
                AttachmentUploadPartUrl(
                    partNumber = partNum,
                    url = "https://r2.test/p/$partNum",
                    headers = mapOf("Content-Length" to "4"),
                )
            }
        val outcome =
            transferChunkedParts(
                file = file,
                sizeBytes = 20L,
                partSizeBytes = 4L,
                partCount = 5,
                maxConcurrency = 2,
                partNumbers = listOf(1, 2, 3, 4, 5),
                initialUrls = initialUrls,
                initialUrlsExpireAtIso = "2026-12-31T00:00:00Z",
                refreshUrls = { error("no refresh expected") },
                putPart = { _, _, _, length, onProgress ->
                    synchronized(lock) {
                        active += 1
                        if (active > peakActive) peakActive = active
                    }
                    onProgress?.invoke(RaftWireTransferProgress(bytesTransferred = length / 2, bytesTotal = length))
                    delay(10L)
                    onProgress?.invoke(RaftWireTransferProgress(bytesTransferred = length, bytesTotal = length))
                    synchronized(lock) { active -= 1 }
                    DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
                },
                onUploadProgress = { progress ->
                    synchronized(lock) { progressBytes += progress.bytesTransferred }
                },
                stats = stats,
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        assertIs<ChunkedTransferOutcome.Uploaded>(outcome)
        assertTrue(peakActive in 1..2, "peak in-flight $peakActive exceeded maxConcurrency=2")
        assertEquals(2, stats.concurrency)
        assertEquals(5, stats.parts)
        assertEquals(0, stats.partRetries)
        assertTrue(progressBytes.isNotEmpty())
        assertEquals(20L, progressBytes.last())
        progressBytes.zipWithNext().forEach { (prev, next) ->
            assertTrue(next >= prev, "progress must be monotonically non-decreasing: $prev -> $next")
        }
    }

    @Test
    fun part403RefreshesOnceAndSecond403FailsAndCancelsSession() = runBlocking {
        val gateway = ChunkedTestGateway()
        var putAttempts = 0
        gateway.onPutPart = { _, _, _, _, _ ->
            putAttempts += 1
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Refused, 403))
        }
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000701",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        val error = assertIs<DataResult.Error>(result).error
        assertEquals("UPLOAD_OBJECT_PUT_FAILED", error.code)
        assertFalse(error.retryable)
        assertEquals(2, putAttempts, "403 must refresh URL once and fail on second 403")
        assertEquals(1, gateway.partUrlsCalls.size)
        assertEquals(listOf(gateway.createdUploadIds.single()), gateway.cancelledIds)
        assertNull(store.get(gateway.createdUploadIds.single(), ApiBaseUrl, "acct-1", "srv-1"))
    }

    @Test
    fun part5xxRetriesWithExponentialBackoffAndKeepsSessionForResume() = runBlocking<Unit> {
        val delays = mutableListOf<Long>()
        val gateway = ChunkedTestGateway()
        gateway.onPutPart = { _, _, _, _, _ ->
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Transient, 503))
        }
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000702",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                delayMillis = { ms -> delays += ms },
                nowMillis = { 10_000L },
            )

        val error = assertIs<DataResult.Error>(result).error
        assertEquals("UPLOAD_OBJECT_PUT_UNCERTAIN", error.code)
        assertTrue(error.retryable)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), delays)
        assertTrue(gateway.cancelledIds.isEmpty(), "transient exhaustion must keep session for retry resume")
        assertNotNull(store.get(gateway.createdUploadIds.single(), ApiBaseUrl, "acct-1", "srv-1"))
        Unit
    }

    @Test
    fun part404UploadGoneReadsSessionStatusAndReturnsCompletedAttachment() = runBlocking {
        val gateway = ChunkedTestGateway()
        gateway.onPutPart = { _, _, _, _, _ ->
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.UploadGone, 404))
        }
        gateway.statusResult = { uploadId ->
            DataResult.Content(
                AttachmentUploadSessionView(
                    uploadId = uploadId,
                    state = "completed",
                    expiresAt = "2026-12-31T00:00:00Z",
                    attachment =
                        Attachment(
                            id = AttachmentId(gateway.attachmentIdFor(uploadId)),
                            name = "clip.mp4",
                            mimeType = "video/mp4",
                            sizeLabel = "",
                            sizeBytes = 8L,
                        ),
                )
            )
        }
        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000703",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L }),
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        val attachment = assertIs<DataResult.Content<Attachment>>(result).data
        assertEquals(1, gateway.statusCalls.size)
        assertEquals("clip.mp4", attachment.name)
    }

    @Test
    fun sameBytesActiveSessionResumesSkippingUploadedPartsAndEmitsTelemetry() = runBlocking {
        val bytes = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)
        val file = videoFile(bytes, lastModifiedMs = 1_700_000_000_000L)
        val existingUploadId = "00000000-0000-4000-8000-0000000000aa"
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val headHash = raftSha256Hex(bytes.copyOfRange(0, 4))
        store.put(
            ChunkedUploadResumeEntry(
                uploadId = existingUploadId,
                clientRequestId = "00000000-0000-4000-8000-000000000001",
                environmentId = ApiBaseUrl,
                accountId = "acct-1",
                serverId = "srv-1",
                channelId = "channel-1",
                filename = "clip.mp4",
                sizeBytes = 10L,
                fileLastModifiedMs = 1_700_000_000_000L,
                headBytes = 4L,
                headSha256 = headHash,
                savedAtMs = 9_000L,
                expiresAtMs = 100_000L,
            )
        )
        val gateway = ChunkedTestGateway()
        gateway.activeUploads =
            listOf(
                AttachmentUploadRecoveryView(
                    uploadId = existingUploadId,
                    filename = "clip.mp4",
                    mimeType = "video/mp4",
                    sizeBytes = 10L,
                    state = "pending",
                    expiresAt = "2026-12-31T00:00:00Z",
                    fileLastModifiedMs = 1_700_000_000_000L,
                )
            )
        gateway.partsViewByUploadId[existingUploadId] =
            AttachmentUploadPartsView(
                uploadId = existingUploadId,
                state = "pending",
                expiresAt = "2026-12-31T00:00:00Z",
                partSizeBytes = 4L,
                partCount = 3,
                maxConcurrency = 2,
                // Part 1 is valid (4 bytes), part 2 has wrong length (2 instead of 4) so must be re-uploaded!
                uploadedParts =
                    listOf(
                        AttachmentUploadUploadedPart(partNumber = 1, sizeBytes = 4L),
                        AttachmentUploadUploadedPart(partNumber = 2, sizeBytes = 2L),
                    ),
            )
        val uploadedParts = mutableListOf<Int>()
        gateway.onPutPart = { part, _, _, _, _ ->
            uploadedParts += part.partNumber
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
        }

        val recorder = RaftAttachmentUploadTimingRecorder(elapsedMs = { 500L })
        val result =
            withContext(recorder) {
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = file,
                    clientRequestId = "00000000-0000-4000-8000-000000000704",
                    capabilities = chunkedCapabilities(minBytes = 8L, partSizeBytes = 4L, maxConcurrency = 2),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            }

        assertIs<DataResult.Content<Attachment>>(result)
        assertTrue(gateway.createRequests.isEmpty(), "resumed upload must not call create")
        assertEquals(listOf(2, 3), uploadedParts.sorted(), "valid part 1 must be skipped; invalid part 2 and missing part 3 uploaded")
        assertNull(store.get(existingUploadId, ApiBaseUrl, "acct-1", "srv-1"), "resume key deleted on completion")

        val snap = recorder.snapshot()
        val attrs =
            raftAttachmentUploadFinishedAttrs(
                RaftAttachmentUploadFinished(
                    route = snap.route,
                    durationMs = 500L,
                    chunkedParts = snap.chunkedParts,
                    chunkedPartRetries = snap.chunkedPartRetries,
                    chunkedResumed = snap.chunkedResumed,
                    chunkedConcurrency = snap.chunkedConcurrency,
                    chunkedStaleRelease = snap.chunkedStaleRelease,
                )
            )
        assertEquals(RaftAttachmentUploadRouteChunked, attrs["route"]?.jsonPrimitive?.content)
        assertEquals(3, attrs["parts"]?.jsonPrimitive?.int)
        assertEquals(0, attrs["part_retries"]?.jsonPrimitive?.int)
        assertEquals(true, attrs["resumed"]?.jsonPrimitive?.boolean)
        assertEquals(2, attrs["concurrency"]?.jsonPrimitive?.int)
        assertNull(attrs["stale_release"])
    }

    @Test
    fun mismatchedBytesCancelsLocalStaleSessionAndLeavesOtherDeviceSessionUntouched() = runBlocking {
        val originalBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val reEncodedBytes = byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2)
        val staleUploadId = "00000000-0000-4000-8000-0000000000bb"
        val otherDeviceUploadId = "00000000-0000-4000-8000-0000000000cc"
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        store.put(
            ChunkedUploadResumeEntry(
                uploadId = staleUploadId,
                clientRequestId = "00000000-0000-4000-8000-000000000002",
                environmentId = ApiBaseUrl,
                accountId = "acct-1",
                serverId = "srv-1",
                channelId = "channel-1",
                filename = "clip.mp4",
                sizeBytes = 8L,
                fileLastModifiedMs = 1_700_000_000_000L,
                headBytes = 4L,
                headSha256 = raftSha256Hex(originalBytes.copyOfRange(0, 4)),
                savedAtMs = 9_000L,
                expiresAtMs = 100_000L,
            )
        )

        val gateway = ChunkedTestGateway()
        gateway.activeUploads =
            listOf(
                AttachmentUploadRecoveryView(
                    uploadId = staleUploadId,
                    filename = "clip.mp4",
                    mimeType = "video/mp4",
                    sizeBytes = 8L,
                    state = "pending",
                    expiresAt = "2026-12-31T00:00:00Z",
                    fileLastModifiedMs = 1_700_000_000_000L,
                ),
                AttachmentUploadRecoveryView(
                    uploadId = otherDeviceUploadId,
                    filename = "clip.mp4",
                    mimeType = "video/mp4",
                    sizeBytes = 8L,
                    state = "pending",
                    expiresAt = "2026-12-31T00:00:00Z",
                    fileLastModifiedMs = 1_700_000_000_000L,
                ),
            )

        val recorder = RaftAttachmentUploadTimingRecorder(elapsedMs = { 300L })
        val result =
            withContext(recorder) {
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(reEncodedBytes, lastModifiedMs = 1_700_000_000_000L),
                    clientRequestId = "00000000-0000-4000-8000-000000000705",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 2),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            }

        assertIs<DataResult.Content<Attachment>>(result)
        assertEquals(listOf(staleUploadId), gateway.cancelledIds, "only this device's mismatched session may be cancelled")
        assertFalse(otherDeviceUploadId in gateway.cancelledIds, "other device's session without local key must stay untouched")
        assertEquals(1, gateway.createRequests.size)
        assertEquals("cancelled", recorder.snapshot().chunkedStaleRelease)
    }

    @Test
    fun quotaRefusalCancelsStaleDeviceSessionAndRetriesCreateOnce() = runBlocking {
        val staleUploadId = "00000000-0000-4000-8000-0000000000dd"
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        store.put(
            ChunkedUploadResumeEntry(
                uploadId = staleUploadId,
                clientRequestId = "00000000-0000-4000-8000-000000000003",
                environmentId = ApiBaseUrl,
                accountId = "acct-1",
                serverId = "srv-1",
                channelId = "channel-1",
                filename = "earlier.mp4",
                sizeBytes = 100L,
                headBytes = 4L,
                headSha256 = "abcd",
                savedAtMs = 9_000L,
                expiresAtMs = 100_000L,
            )
        )
        val gateway = ChunkedTestGateway()
        var failFirstCreateWithQuota = true
        gateway.onCreate = { req ->
            if (failFirstCreateWithQuota) {
                failFirstCreateWithQuota = false
                DataResult.Error(
                    ScreenError(
                        code = "FILE_UPLOAD_QUOTA_EXCEEDED",
                        retryable = false,
                        serverCode = "FILE_UPLOAD_QUOTA_EXCEEDED",
                    )
                )
            } else {
                gateway.defaultChunkedCreate(req)
            }
        }

        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000706",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 2),
                authority = testAuthority(),
                resumeKeyStore = store,
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        assertIs<DataResult.Content<Attachment>>(result)
        assertEquals(2, gateway.createRequests.size, "create must retry once after stale session cancel")
        assertEquals(listOf(staleUploadId), gateway.cancelledIds)
    }

    @Test
    fun signOutPurgesOnlySignedOutAccountResumeKeysAndNeverPersistsPresignedUrls() {
        val kv = InMemoryRaftKeyValueStore()
        val store = KeyValueChunkedUploadResumeKeyStore(kv, nowMillis = { 10_000L })
        val idA = "00000000-0000-4000-8000-00000000000a"
        val idB = "00000000-0000-4000-8000-00000000000b"
        val idLegacy = "00000000-0000-4000-8000-00000000000c"

        store.put(resumeEntry(idA, accountId = "acct-a", serverId = "srv-1"))
        store.put(resumeEntry(idB, accountId = "acct-b", serverId = "srv-1"))
        store.put(resumeEntry(idLegacy, accountId = "", serverId = "srv-1"))

        val storedRaw = kv.getString("raft.chunkedUploadResumeKeys.v1").orEmpty()
        assertFalse(storedRaw.contains("https://r2"), "presigned URLs must never be persisted")

        // Unknown-account sign-out drops only legacy unowned entries; signed-in accounts' keys stay.
        assertEquals(1, store.purgeForAccount(environmentId = null, accountId = null))
        assertNotNull(store.get(idA, ApiBaseUrl, "acct-a", "srv-1"))
        assertNotNull(store.get(idB, ApiBaseUrl, "acct-b", "srv-1"))

        // Signing out acct-a drops acct-a's keys and preserves acct-b's keys.
        assertEquals(1, store.purgeForAccount(environmentId = ApiBaseUrl, accountId = "acct-a"))
        assertNull(store.get(idA, ApiBaseUrl, "acct-a", "srv-1"))
        assertNotNull(store.get(idB, ApiBaseUrl, "acct-b", "srv-1"))

        // Server access lost drops remaining srv-1 keys.
        assertEquals(1, store.purgeForServer("srv-1", "acct-b"))
        assertNull(store.get(idB, ApiBaseUrl, "acct-b", "srv-1"))
    }

    @Test
    fun attachmentUrlAndBatchUrlsSendVariantPlaybackAndFallbackGracefully() = runBlocking {
        val recordedCalls = mutableListOf<Triple<String, List<Pair<String, String>>, String?>>()
        var singleResponseCode = 200
        var singleResponseBody =
            """{"url":"https://media.test/video-720p.mp4","expiresAt":"2026-12-31T00:00:00Z","variant":"playback"}"""
        var batchResponseBody =
            """{"urls":[{"id":"att-1","url":"https://media.test/video-720p.mp4","expiresAt":"2026-12-31T00:00:00Z","variant":"playback"},{"id":"att-2","url":"https://media.test/orig.mov","expiresAt":"2026-12-31T00:00:00Z"}]}"""

        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    recordedCalls += Triple("$method $path", query, bodyText)
                    return when {
                        path.endsWith("/url") -> {
                            val hasVariant = query.any { it.first == "variant" }
                            if (hasVariant && singleResponseCode == 400) {
                                HomeNetworkResponse(code = 400, bodyText = """{"error":"bad_query"}""")
                            } else {
                                HomeNetworkResponse(code = 200, bodyText = singleResponseBody)
                            }
                        }
                        path == "attachments/urls" -> HomeNetworkResponse(code = 200, bodyText = batchResponseBody)
                        else -> HomeNetworkResponse(code = 404, bodyText = null)
                    }
                }
            }
        val api = RaftThreadApiClient(NetworkRaftThreadApi(client))

        // 1. Single video playback request sends disposition=inline & variant=playback and reads variant="playback".
        val playbackResult =
            assertIs<ThreadApiResult.Success<ThreadAttachmentOpenTarget>>(
                api.attachmentUrl(DataRequestPriority.Visible, "att-1", disposition = "inline", variant = ATTACHMENT_URL_VARIANT_PLAYBACK)
            ).data
        assertEquals("https://media.test/video-720p.mp4", playbackResult.url)
        assertEquals(ATTACHMENT_URL_VARIANT_PLAYBACK, playbackResult.variant)
        assertTrue(playbackResult.isPlaybackVariant)
        assertEquals(
            listOf("disposition" to "inline", "variant" to "playback"),
            recordedCalls.last().second,
        )

        // 2. Older server omitting variant field reads as null / !isPlaybackVariant (zero regression).
        singleResponseBody = """{"url":"https://media.test/original.mov","expiresAt":"2026-12-31T00:00:00Z"}"""
        val olderServerResult =
            assertIs<ThreadApiResult.Success<ThreadAttachmentOpenTarget>>(
                api.attachmentUrl(DataRequestPriority.Visible, "att-2", disposition = "inline", variant = ATTACHMENT_URL_VARIANT_PLAYBACK)
            ).data
        assertEquals("https://media.test/original.mov", olderServerResult.url)
        assertNull(olderServerResult.variant)
        assertFalse(olderServerResult.isPlaybackVariant)

        // 3. Strict server returning 400 on variant query param falls back automatically to original without variant.
        singleResponseCode = 400
        val fallbackResult =
            assertIs<ThreadApiResult.Success<ThreadAttachmentOpenTarget>>(
                api.attachmentUrl(DataRequestPriority.Visible, "att-3", disposition = "inline", variant = ATTACHMENT_URL_VARIANT_PLAYBACK)
            ).data
        assertEquals("https://media.test/original.mov", fallbackResult.url)
        assertEquals(listOf("disposition" to "inline"), recordedCalls.last().second)

        // 4. Batch /urls sends variant only when requested and parses per-entry variant.
        val batchWithVariant =
            assertIs<ThreadApiResult.Success<Map<String, ThreadAttachmentOpenTarget>>>(
                api.attachmentUrls(DataRequestPriority.Visible, listOf("att-1", "att-2"), variant = ATTACHMENT_URL_VARIANT_PLAYBACK)
            ).data
        assertTrue(recordedCalls.last().third.orEmpty().contains("\"variant\":\"playback\""))
        assertTrue(batchWithVariant.getValue("att-1").isPlaybackVariant)
        assertFalse(batchWithVariant.getValue("att-2").isPlaybackVariant)

        // Without variant, body must omit `"variant"` completely.
        api.attachmentUrls(DataRequestPriority.Visible, listOf("att-1"))
        assertFalse(recordedCalls.last().third.orEmpty().contains("variant"))
    }

    private fun testAuthority() =
        RaftExpectedAuthBinding(
            accountId = "acct-1",
            accessToken = "tok-1",
            refreshToken = "ref-1",
            serverId = "srv-1",
            environmentId = ApiBaseUrl,
        )

    private fun chunkedCapabilities(
        minBytes: Long,
        partSizeBytes: Long,
        maxConcurrency: Int,
        acceptsFileLastModifiedMs: Boolean = true,
    ) =
        AttachmentUploadCapabilities(
            maxBytes = 200L * 1024L * 1024L,
            directUploadEnabled = true,
            directUploadThresholdBytes = minBytes,
            sessionExpiresInSeconds = 600,
            chunkedUpload =
                AttachmentChunkedUploadCapability(
                    minBytes = minBytes,
                    partSizeBytes = partSizeBytes,
                    maxConcurrency = maxConcurrency,
                    sessionExpiresInSeconds = 21600,
                    acceptsFileLastModifiedMs = acceptsFileLastModifiedMs,
                ),
        )

    private fun videoFile(bytes: ByteArray, lastModifiedMs: Long? = null) =
        PlatformFile(
            id = "local-vid",
            fileName = "clip.mp4",
            mimeType = "video/mp4",
            sizeBytes = bytes.size.toLong(),
            bytes = bytes,
            lastModifiedMillis = lastModifiedMs,
        )

    private fun resumeEntry(uploadId: String, accountId: String, serverId: String) =
        ChunkedUploadResumeEntry(
            uploadId = uploadId,
            clientRequestId = "00000000-0000-4000-8000-000000000099",
            environmentId = ApiBaseUrl,
            accountId = accountId,
            serverId = serverId,
            channelId = "channel-1",
            filename = "clip.mp4",
            sizeBytes = 100L,
            headBytes = 4L,
            headSha256 = "0123456789abcdef",
            savedAtMs = 9_000L,
            expiresAtMs = 100_000L,
        )

    private class ChunkedTestGateway : DirectAttachmentUploadSessionGateway {
        val createRequests = mutableListOf<AttachmentUploadSessionCreateRequest>()
        val createdUploadIds = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        val statusCalls = mutableListOf<String>()
        val partUrlsCalls = mutableListOf<Pair<String, List<Int>>>()
        var activeUploads: List<AttachmentUploadRecoveryView> = emptyList()
        val partsViewByUploadId = mutableMapOf<String, AttachmentUploadPartsView>()
        private val attachmentIdsByUpload = mutableMapOf<String, String>()
        var onCreate: (suspend (AttachmentUploadSessionCreateRequest) -> DataResult<AttachmentUploadSessionCreateResult>)? = null
        var onPutPart: suspend (
            part: AttachmentUploadPartUrl,
            file: PlatformFile,
            offsetBytes: Long,
            lengthBytes: Long,
            onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
        ) -> DataResult<AttachmentUploadPartPutOutcome> = { _, _, _, _, _ ->
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
        }
        var statusResult: (String) -> DataResult<AttachmentUploadSessionView> = { uploadId ->
            DataResult.Content(
                AttachmentUploadSessionView(
                    uploadId = uploadId,
                    state = "canceled",
                    expiresAt = "2026-12-31T00:00:00Z",
                    reservationState = "canceled",
                )
            )
        }

        fun attachmentIdFor(uploadId: String): String =
            attachmentIdsByUpload[uploadId] ?: "00000000-0000-4000-8000-000000000101"

        fun defaultChunkedCreate(
            request: AttachmentUploadSessionCreateRequest,
        ): DataResult<AttachmentUploadSessionCreateResult> {
            val idx = createdUploadIds.size + 1
            val uploadId = "00000000-0000-4000-8000-${idx.toString().padStart(12, '0')}"
            val attId = "00000000-0000-4000-8000-${(100 + idx).toString().padStart(12, '0')}"
            createdUploadIds += uploadId
            attachmentIdsByUpload[uploadId] = attId
            val partSize = 4L
            val partCount = expectedChunkedPartCount(partSize, request.sizeBytes)
            val parts =
                (1..partCount).map { num ->
                    val range = chunkedPartRange(partSize, request.sizeBytes, num)
                    AttachmentUploadPartUrl(
                        partNumber = num,
                        url = "https://r2.test/$uploadId/part/$num",
                        headers = mapOf("Content-Length" to range.lengthBytes.toString()),
                    )
                }
            return DataResult.Content(
                AttachmentUploadSessionCreateResult(
                    uploadId = uploadId,
                    attachmentId = AttachmentId(attId),
                    state = "pending",
                    expiresAt = "2026-12-31T00:00:00Z",
                    upload = null,
                    chunked =
                        AttachmentUploadChunkedPlan(
                            partSizeBytes = partSize,
                            partCount = partCount,
                            maxConcurrency = 2,
                            parts = parts,
                            partUrlsExpireAt = "2026-12-31T00:00:00Z",
                        ),
                )
            )
        }

        override suspend fun capabilities(): DataResult<AttachmentUploadCapabilities> =
            error("capabilities not called directly")

        override suspend fun create(
            request: AttachmentUploadSessionCreateRequest,
        ): DataResult<AttachmentUploadSessionCreateResult> {
            createRequests += request
            return onCreate?.invoke(request) ?: defaultChunkedCreate(request)
        }

        override suspend fun put(
            upload: AttachmentUploadSessionPut,
            file: PlatformFile,
            onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
        ): DataResult<Unit> = DataResult.Content(Unit)

        override suspend fun complete(uploadId: String): DataResult<AttachmentUploadSessionCompleteResult> =
            DataResult.Content(
                AttachmentUploadSessionCompleteResult(
                    uploadId = uploadId,
                    state = "completed",
                    attachment =
                        Attachment(
                            id = AttachmentId(attachmentIdFor(uploadId)),
                            name = "clip.mp4",
                            mimeType = "video/mp4",
                            sizeLabel = "",
                            sizeBytes = 8L,
                        ),
                )
            )

        override suspend fun cancel(uploadId: String): DataResult<AttachmentUploadSessionView> {
            cancelledIds += uploadId
            return DataResult.Content(
                AttachmentUploadSessionView(
                    uploadId = uploadId,
                    state = "canceled",
                    expiresAt = "2026-12-31T00:00:00Z",
                    reservationState = "canceled",
                )
            )
        }

        override suspend fun status(uploadId: String): DataResult<AttachmentUploadSessionView> {
            statusCalls += uploadId
            return statusResult(uploadId)
        }

        override suspend fun listActive(channelId: ChannelId): DataResult<List<AttachmentUploadRecoveryView>> =
            DataResult.Content(activeUploads)

        override suspend fun parts(uploadId: String): DataResult<AttachmentUploadPartsView> =
            partsViewByUploadId[uploadId]?.let { DataResult.Content(it) }
                ?: DataResult.Error(ScreenError("UPLOAD_SESSION_NOT_FOUND", retryable = false, serverCode = "UPLOAD_SESSION_NOT_FOUND"))

        override suspend fun partUrls(
            uploadId: String,
            partNumbers: List<Int>,
        ): DataResult<AttachmentUploadPartUrlsResponse> {
            partUrlsCalls += uploadId to partNumbers
            val parts =
                partNumbers.map { num ->
                    AttachmentUploadPartUrl(
                        partNumber = num,
                        url = "https://r2.test/$uploadId/refreshed/$num",
                        headers = mapOf("Content-Length" to "4"),
                    )
                }
            return DataResult.Content(
                AttachmentUploadPartUrlsResponse(
                    parts = parts,
                    partUrlsExpireAt = "2026-12-31T01:00:00Z",
                )
            )
        }

        override suspend fun putPart(
            part: AttachmentUploadPartUrl,
            file: PlatformFile,
            offsetBytes: Long,
            lengthBytes: Long,
            onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
        ): DataResult<AttachmentUploadPartPutOutcome> =
            onPutPart(part, file, offsetBytes, lengthBytes, onUploadProgress)
    }

    private companion object {
        const val ApiBaseUrl = "https://api.raft.test/api"
    }
}
