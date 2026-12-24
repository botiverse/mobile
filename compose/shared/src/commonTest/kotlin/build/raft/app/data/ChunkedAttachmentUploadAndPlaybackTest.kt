package build.raft.app.data

import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.network.RaftWireTransferProgress
import build.raft.app.raftSha256Hex
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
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
    fun concurrentQuotaRefusalDoesNotCancelInFlightUploadAndFirstFinishes() = runBlocking<Unit> {
        val registry = ChunkedAttachmentUploadInFlightRegistry()
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val gateway = ChunkedTestGateway()
        val upload1InPartPut = CompletableDeferred<Unit>()
        val releaseUpload1 = CompletableDeferred<Unit>()
        var createCount = 0
        gateway.onCreate = { req ->
            val call = synchronized(gateway.lock) { ++createCount }
            if (call == 1) {
                gateway.defaultChunkedCreate(req)
            } else {
                DataResult.Error(
                    ScreenError(
                        code = "FILE_UPLOAD_QUOTA_EXCEEDED",
                        retryable = false,
                        serverCode = "FILE_UPLOAD_QUOTA_EXCEEDED",
                    )
                )
            }
        }
        gateway.onPutPart = { _, _, _, _, _ ->
            upload1InPartPut.complete(Unit)
            withTimeout(5_000L) { releaseUpload1.await() }
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
        }

        val firstJob =
            async {
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), name = "first.mp4"),
                    clientRequestId = "00000000-0000-4000-8000-000000000711",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    inFlightRegistry = registry,
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            }

        withTimeout(5_000L) { upload1InPartPut.await() }
        val upload1Id = gateway.createdUploadIds.single()
        assertTrue(registry.isInFlight(upload1Id), "1st upload must be registered in-flight while putting parts")

        // 2nd upload in the same channel hits FILE_UPLOAD_QUOTA_EXCEEDED while 1st is in flight.
        val secondResult =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(9, 10, 11, 12, 13, 14, 15, 16), name = "second.mp4"),
                clientRequestId = "00000000-0000-4000-8000-000000000712",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = registry,
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        val secondError = assertIs<DataResult.Error>(secondResult).error
        assertEquals("FILE_UPLOAD_QUOTA_EXCEEDED", secondError.serverCode)
        assertTrue(gateway.cancelledIds.isEmpty(), "in-flight 1st upload must NEVER be cancelled by 2nd upload's quota refusal")
        assertNotNull(store.get(upload1Id, ApiBaseUrl, "acct-1", "srv-1"), "1st upload's resume key must stay intact while in flight")

        // Release 1st upload and verify it completes cleanly and releases the in-flight claim.
        releaseUpload1.complete(Unit)
        assertIs<DataResult.Content<Attachment>>(firstJob.await())
        assertFalse(registry.isInFlight(upload1Id), "in-flight claim must be released in finally")
        assertNull(store.get(upload1Id, ApiBaseUrl, "acct-1", "srv-1"))
    }

    @Test
    fun pickingSameFileTwiceConcurrentlyDoesNotStealInFlightUploadId() = runBlocking<Unit> {
        val registry = ChunkedAttachmentUploadInFlightRegistry()
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val gateway = ChunkedTestGateway()
        val sameBytes = byteArrayOf(11, 22, 33, 44, 55, 66, 77, 88)
        val upload1InPartPut = CompletableDeferred<Unit>()
        val releaseUpload1 = CompletableDeferred<Unit>()

        gateway.onCreate = { req ->
            val created = gateway.defaultChunkedCreate(req)
            val data = (created as DataResult.Content).data
            synchronized(gateway.lock) {
                gateway.activeUploads =
                    gateway.activeUploads +
                        AttachmentUploadRecoveryView(
                            uploadId = data.uploadId,
                            filename = req.filename,
                            mimeType = req.mimeType,
                            sizeBytes = req.sizeBytes,
                            state = "pending",
                            expiresAt = data.expiresAt,
                            fileLastModifiedMs = null,
                        )
            }
            created
        }
        gateway.onPutPart = { part, _, _, _, _ ->
            val firstId = synchronized(gateway.lock) { gateway.createdUploadIds.firstOrNull() }
            if (firstId != null && part.url.contains(firstId)) {
                upload1InPartPut.complete(Unit)
                withTimeout(5_000L) { releaseUpload1.await() }
            }
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
        }

        val firstJob =
            async {
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(sameBytes, name = "clip.mp4"),
                    clientRequestId = "00000000-0000-4000-8000-000000000713",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    inFlightRegistry = registry,
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            }

        withTimeout(5_000L) { upload1InPartPut.await() }
        val upload1Id = gateway.createdUploadIds.first()
        assertTrue(registry.isInFlight(upload1Id))

        // Picking the exact same file concurrently in the same channel must NOT steal upload1Id.
        val secondResult =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(sameBytes, name = "clip.mp4"),
                clientRequestId = "00000000-0000-4000-8000-000000000714",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = registry,
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        assertIs<DataResult.Content<Attachment>>(secondResult)
        assertTrue(gateway.partsCalls.isEmpty(), "2nd upload must not call GET .../parts on 1st upload's in-flight uploadId")
        assertEquals(2, gateway.createdUploadIds.size, "2nd upload must create a fresh session")
        assertNotEquals(upload1Id, gateway.createdUploadIds[1])
        assertTrue(gateway.cancelledIds.isEmpty())

        releaseUpload1.complete(Unit)
        assertIs<DataResult.Content<Attachment>>(firstJob.await())
        assertFalse(registry.isInFlight(upload1Id))
        assertFalse(registry.isInFlight(gateway.createdUploadIds[1]))
    }

    @Test
    fun bareHttp409And429RateLimitDoNotCancelLocalSessions() = runBlocking<Unit> {
        val nonQuotaErrors =
            listOf(
                ScreenError(code = "http_409", retryable = false),
                ScreenError(code = "http_409", retryable = false, serverCode = "UPLOAD_IDEMPOTENCY_CONFLICT"),
                ScreenError(code = "http_429", retryable = true),
                ScreenError(code = "http_429", retryable = true, serverCode = "UPLOAD_RATE_LIMITED"),
            )
        for ((index, refusal) in nonQuotaErrors.withIndex()) {
            val staleUploadId = "00000000-0000-4000-8000-000000000e0${index + 1}"
            val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
            store.put(resumeEntry(staleUploadId, accountId = "acct-1", serverId = "srv-1"))
            val gateway = ChunkedTestGateway()
            gateway.onCreate = { DataResult.Error(refusal) }

            val result =
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), name = "other.mp4"),
                    clientRequestId = "00000000-0000-4000-8000-00000000072$index",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 2),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )

            assertIs<DataResult.Error>(result)
            assertEquals(1, gateway.createRequests.size, "non-quota error $refusal must not retry create")
            assertTrue(gateway.cancelledIds.isEmpty(), "non-quota error $refusal must not cancel local sessions")
            assertNotNull(
                store.get(staleUploadId, ApiBaseUrl, "acct-1", "srv-1"),
                "local resume key must remain intact on $refusal",
            )
        }
    }

    @Test
    fun mobileOmitsFileLastModifiedMsAndResumesDespiteDifferentTempCopyMtime() = runBlocking<Unit> {
        val bytes = byteArrayOf(1, 3, 5, 7, 9, 11, 13, 15, 17, 19)
        val existingUploadId = "00000000-0000-4000-8000-0000000000f1"
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        store.put(
            ChunkedUploadResumeEntry(
                uploadId = existingUploadId,
                clientRequestId = "00000000-0000-4000-8000-000000000010",
                environmentId = ApiBaseUrl,
                accountId = "acct-1",
                serverId = "srv-1",
                channelId = "channel-1",
                filename = "clip.mp4",
                sizeBytes = 10L,
                fileLastModifiedMs = null,
                headBytes = 4L,
                headSha256 = raftSha256Hex(bytes.copyOfRange(0, 4)),
                savedAtMs = 9_000L,
                expiresAtMs = 100_000L,
            )
        )
        val gateway = ChunkedTestGateway()
        // Active session recorded an earlier mtime (or null), while re-picked temp copy gets a fresh mtime.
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
                uploadedParts = listOf(AttachmentUploadUploadedPart(partNumber = 1, sizeBytes = 4L)),
            )
        val uploadedParts = mutableListOf<Int>()
        gateway.onPutPart = { part, _, _, _, _ ->
            uploadedParts += part.partNumber
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
        }

        val resumed =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(bytes, lastModifiedMs = 1_700_999_888_000L),
                clientRequestId = "00000000-0000-4000-8000-000000000731",
                capabilities = chunkedCapabilities(minBytes = 8L, partSizeBytes = 4L, maxConcurrency = 2, acceptsFileLastModifiedMs = true),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        assertIs<DataResult.Content<Attachment>>(resumed)
        assertTrue(gateway.createRequests.isEmpty(), "re-picked temp copy with different mtime must resume via headSha256")
        assertEquals(listOf(2, 3), uploadedParts.sorted())

        // Fresh create must also omit fileLastModifiedMs even when acceptsFileLastModifiedMs is true.
        val freshGateway = ChunkedTestGateway()
        assertIs<DataResult.Content<Attachment>>(
            freshGateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(bytes, lastModifiedMs = 1_700_999_888_000L),
                clientRequestId = "00000000-0000-4000-8000-000000000732",
                capabilities = chunkedCapabilities(minBytes = 8L, partSizeBytes = 4L, maxConcurrency = 2, acceptsFileLastModifiedMs = true),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                delayMillis = {},
                nowMillis = { 10_000L },
            )
        )
        assertEquals(1, freshGateway.createRequests.size)
        assertNull(freshGateway.createRequests.single().fileLastModifiedMs)
    }

    @Test
    fun part404UploadGonePendingStatusCancelsSessionAndDeletesResumeKey() = runBlocking<Unit> {
        val gateway = ChunkedTestGateway()
        gateway.onPutPart = { _, _, _, _, _ ->
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.UploadGone, 404))
        }
        gateway.statusResult = { uploadId ->
            DataResult.Content(
                AttachmentUploadSessionView(
                    uploadId = uploadId,
                    state = "pending",
                    expiresAt = "2026-12-31T00:00:00Z",
                )
            )
        }
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000741",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        val error = assertIs<DataResult.Error>(result).error
        assertEquals("UPLOAD_SESSION_NOT_FOUND", error.code)
        assertFalse(error.retryable)
        val createdId = gateway.createdUploadIds.single()
        assertEquals(listOf(createdId), gateway.statusCalls)
        assertEquals(listOf(createdId), gateway.cancelledIds, "pending status after 404 NoSuchUpload must explicitly cancel session")
        assertNull(store.get(createdId, ApiBaseUrl, "acct-1", "srv-1"), "local resume key must be deleted")
    }

    @Test
    fun part404UploadGoneTransientStatusFailureKeepsResumeKeyAndReturnsRetryableError() = runBlocking<Unit> {
        val gateway = ChunkedTestGateway()
        gateway.onPutPart = { _, _, _, _, _ ->
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.UploadGone, 404))
        }
        gateway.statusResult = {
            DataResult.Error(ScreenError(code = "server_unavailable", retryable = true))
        }
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000742",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        val error = assertIs<DataResult.Error>(result).error
        assertTrue(error.retryable, "transient status-read failure must remain retryable")
        assertNotEquals("UPLOAD_SESSION_NOT_FOUND", error.code)
        val createdId = gateway.createdUploadIds.single()
        assertEquals(listOf(createdId), gateway.statusCalls)
        assertTrue(gateway.cancelledIds.isEmpty(), "transient status-read failure must not cancel session")
        assertNotNull(
            store.get(createdId, ApiBaseUrl, "acct-1", "srv-1"),
            "transient status-read failure must preserve local resume key",
        )
    }

    @Test
    fun part404UploadGoneExpiredOr404StatusDeletesResumeKeyWithoutCancelling() = runBlocking<Unit> {
        val cases =
            listOf(
                DataResult.Content(
                    AttachmentUploadSessionView(
                        uploadId = "00000000-0000-4000-8000-000000000001",
                        state = "expired",
                        expiresAt = "2026-12-31T00:00:00Z",
                    )
                ) to "UPLOAD_SESSION_EXPIRED",
                DataResult.Error(
                    ScreenError(code = "http_404", retryable = false, serverCode = "UPLOAD_SESSION_NOT_FOUND")
                ) to "UPLOAD_SESSION_NOT_FOUND",
            )
        for ((index, pair) in cases.withIndex()) {
            val (statusResponse, expectedCode) = pair
            val gateway = ChunkedTestGateway()
            gateway.onPutPart = { _, _, _, _, _ ->
                DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.UploadGone, 404))
            }
            gateway.statusResult = { statusResponse }
            val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
            val result =
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                    clientRequestId = "00000000-0000-4000-8000-00000000074${index + 5}",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            val error = assertIs<DataResult.Error>(result).error
            assertEquals(expectedCode, error.code)
            assertFalse(error.retryable)
            assertTrue(gateway.cancelledIds.isEmpty())
            assertNull(store.get(gateway.createdUploadIds.single(), ApiBaseUrl, "acct-1", "srv-1"))
        }
    }

    @Test
    fun genericCancellationPreservesSessionAndDoesNotBlockSubsequentUploadOnQuotaRefusal() = runBlocking<Unit> {
        val registry = ChunkedAttachmentUploadInFlightRegistry()
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val gateway = ChunkedTestGateway()
        val upload1InPartPut = CompletableDeferred<Unit>()
        val upload3InPartPut = CompletableDeferred<Unit>()
        val releaseUpload3 = CompletableDeferred<Unit>()

        gateway.onPutPart = { part, _, _, _, _ ->
            when {
                part.url.contains("000000000001") -> {
                    upload1InPartPut.complete(Unit)
                    CompletableDeferred<Unit>().await()
                }
                part.url.contains("000000000002") -> {
                    upload3InPartPut.complete(Unit)
                    withTimeout(5_000L) { releaseUpload3.await() }
                }
            }
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
        }

        // 1. Start Upload 1 and cancel with a generic CancellationException (e.g. leaving a thread / scope cancel).
        val upload1Job =
            launch {
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), name = "left-behind.mp4"),
                    clientRequestId = "00000000-0000-4000-8000-000000000751",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    inFlightRegistry = registry,
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            }
        withTimeout(5_000L) { upload1InPartPut.await() }
        val preservedUploadId = gateway.createdUploadIds.single()
        upload1Job.cancel(CancellationException("scope left thread"))
        upload1Job.join()

        assertTrue(gateway.cancelledIds.isEmpty(), "generic CancellationException must NOT cancel server session")
        assertNotNull(store.get(preservedUploadId, ApiBaseUrl, "acct-1", "srv-1"), "generic CancellationException must preserve resume key")
        assertFalse(registry.isInFlight(preservedUploadId), "in-flight claim must be released on cancellation")

        // 2. Start another live in-flight upload (#2) in the same channel.
        val inFlightJob =
            async {
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(byteArrayOf(21, 22, 23, 24, 25, 26, 27, 28), name = "active.mp4"),
                    clientRequestId = "00000000-0000-4000-8000-000000000752",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    inFlightRegistry = registry,
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            }
        withTimeout(5_000L) { upload3InPartPut.await() }
        val activeInFlightUploadId = gateway.createdUploadIds[1]
        assertTrue(registry.isInFlight(activeInFlightUploadId))

        // 3. Subsequent upload (#3) in the same channel hits FILE_UPLOAD_QUOTA_EXCEEDED:
        //    must release the preserved non-in-flight session (#1), leave in-flight (#2) untouched, and retry once.
        var failNextCreateWithQuota = true
        gateway.onCreate = { req ->
            if (failNextCreateWithQuota) {
                failNextCreateWithQuota = false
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
        val nextResult =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(31, 32, 33, 34, 35, 36, 37, 38), name = "new-upload.mp4"),
                clientRequestId = "00000000-0000-4000-8000-000000000753",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = registry,
                delayMillis = {},
                nowMillis = { 10_000L },
            )

        assertIs<DataResult.Content<Attachment>>(nextResult)
        assertEquals(
            listOf(preservedUploadId),
            gateway.cancelledIds,
            "quota-refusal recovery must cancel preserved non-in-flight session and leave active in-flight session untouched",
        )
        assertNull(store.get(preservedUploadId, ApiBaseUrl, "acct-1", "srv-1"))

        // Release in-flight upload (#2) and verify it finishes cleanly.
        releaseUpload3.complete(Unit)
        assertIs<DataResult.Content<Attachment>>(inFlightJob.await())
        assertFalse(registry.isInFlight(activeInFlightUploadId))
    }

    @Test
    fun explicitUserRemovalCancelsChunkedSessionAndDeletesResumeKey() = runBlocking<Unit> {
        val registry = ChunkedAttachmentUploadInFlightRegistry()
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val gateway = ChunkedTestGateway()
        val inPartPut = CompletableDeferred<Unit>()
        gateway.onPutPart = { _, _, _, _, _ ->
            inPartPut.complete(Unit)
            CompletableDeferred<Unit>().await()
            DataResult.Content(AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Uploaded, 200))
        }

        val uploadJob =
            launch {
                gateway.uploadOneThreadFile(
                    channelId = ChannelId("channel-1"),
                    file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), name = "removed.mp4"),
                    clientRequestId = "00000000-0000-4000-8000-000000000761",
                    capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                    authority = testAuthority(),
                    resumeKeyStore = store,
                    inFlightRegistry = registry,
                    delayMillis = {},
                    nowMillis = { 10_000L },
                )
            }
        withTimeout(5_000L) { inPartPut.await() }
        val createdId = gateway.createdUploadIds.single()

        uploadJob.cancel(RaftUploadCancelled(RaftAttachmentUploadCancelReason.UserRemoved))
        uploadJob.join()

        assertEquals(listOf(createdId), gateway.cancelledIds, "explicit user removal must cancel server session immediately")
        assertNull(store.get(createdId, ApiBaseUrl, "acct-1", "srv-1"), "explicit user removal must delete local resume key")
        assertFalse(registry.isInFlight(createdId), "in-flight claim must be released")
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

    @Test
    fun chunkedCompleteRetriesFiveTimesOnNetworkDropWithBackoffAndKeepsResumeKeyWhenExhausted() = runBlocking<Unit> {
        val gateway = ChunkedTestGateway()
        val recordedDelays = mutableListOf<Long>()
        var attempts = 0
        gateway.onComplete = { _ ->
            attempts += 1
            DataResult.Error(ScreenError(code = "network_unavailable", retryable = true))
        }
        val store = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L })
        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000918",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = store,
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                delayMillis = { recordedDelays += it },
                nowMillis = { 10_000L },
            )

        val error = assertIs<DataResult.Error>(result).error
        assertEquals("network_unavailable", error.code)
        assertTrue(error.retryable)
        assertEquals(5, attempts, "complete must try 5 times on network drop (slock #19918)")
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), recordedDelays)
        val createdId = gateway.createdUploadIds.single()
        assertTrue(gateway.cancelledIds.isEmpty(), "network-dropped complete must keep session for retry")
        assertNotNull(store.get(createdId, ApiBaseUrl, "acct-1", "srv-1"), "network-dropped complete must keep resume key")
    }

    @Test
    fun chunkedCompleteAfterNetworkDropWaitsUpToFifteenInProgressRepliesBeforeCompleting() = runBlocking<Unit> {
        val gateway = ChunkedTestGateway()
        val recordedDelays = mutableListOf<Long>()
        var attempts = 0
        gateway.onComplete = { uploadId ->
            attempts += 1
            when {
                attempts == 1 ->
                    DataResult.Error(ScreenError(code = "network_connect_failed", retryable = true))
                attempts <= 6 ->
                    DataResult.Error(
                        ScreenError(
                            code = "http_409",
                            retryable = true,
                            serverCode = "UPLOAD_VERIFICATION_IN_PROGRESS",
                            retryAfterMillis = 500L,
                        )
                    )
                else -> gateway.defaultCompleteResult(uploadId)
            }
        }
        val result =
            gateway.uploadOneThreadFile(
                channelId = ChannelId("channel-1"),
                file = videoFile(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)),
                clientRequestId = "00000000-0000-4000-8000-000000000919",
                capabilities = chunkedCapabilities(minBytes = 4L, partSizeBytes = 4L, maxConcurrency = 1),
                authority = testAuthority(),
                resumeKeyStore = KeyValueChunkedUploadResumeKeyStore(InMemoryRaftKeyValueStore(), nowMillis = { 10_000L }),
                inFlightRegistry = ChunkedAttachmentUploadInFlightRegistry(),
                delayMillis = { recordedDelays += it },
                nowMillis = { 10_000L },
            )

        assertIs<DataResult.Content<Attachment>>(result)
        assertEquals(7, attempts, "1 drop + 5 UPLOAD_VERIFICATION_IN_PROGRESS + 1 success must succeed")
        assertEquals(listOf(1_000L, 500L, 500L, 500L, 500L, 500L), recordedDelays)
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

    private fun videoFile(bytes: ByteArray, lastModifiedMs: Long? = null, name: String = "clip.mp4") =
        PlatformFile(
            id = "local-vid",
            fileName = name,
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
        val lock = SynchronizedObject()
        val createRequests = mutableListOf<AttachmentUploadSessionCreateRequest>()
        val createdUploadIds = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        val statusCalls = mutableListOf<String>()
        val partsCalls = mutableListOf<String>()
        val partUrlsCalls = mutableListOf<Pair<String, List<Int>>>()
        var activeUploads: List<AttachmentUploadRecoveryView> = emptyList()
        val partsViewByUploadId = mutableMapOf<String, AttachmentUploadPartsView>()
        private val attachmentIdsByUpload = mutableMapOf<String, String>()
        var onCreate: (suspend (AttachmentUploadSessionCreateRequest) -> DataResult<AttachmentUploadSessionCreateResult>)? = null
        var onComplete: (suspend (String) -> DataResult<AttachmentUploadSessionCompleteResult>)? = null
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
            synchronized(lock) { attachmentIdsByUpload[uploadId] } ?: "00000000-0000-4000-8000-000000000101"

        fun defaultChunkedCreate(
            request: AttachmentUploadSessionCreateRequest,
        ): DataResult<AttachmentUploadSessionCreateResult> {
            val (uploadId, attId) =
                synchronized(lock) {
                    val idx = createdUploadIds.size + 1
                    val uId = "00000000-0000-4000-8000-${idx.toString().padStart(12, '0')}"
                    val aId = "00000000-0000-4000-8000-${(100 + idx).toString().padStart(12, '0')}"
                    createdUploadIds += uId
                    attachmentIdsByUpload[uId] = aId
                    uId to aId
                }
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
            synchronized(lock) { createRequests += request }
            return onCreate?.invoke(request) ?: defaultChunkedCreate(request)
        }

        override suspend fun put(
            upload: AttachmentUploadSessionPut,
            file: PlatformFile,
            onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
        ): DataResult<Unit> = DataResult.Content(Unit)

        fun defaultCompleteResult(uploadId: String): DataResult<AttachmentUploadSessionCompleteResult> =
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

        override suspend fun complete(uploadId: String): DataResult<AttachmentUploadSessionCompleteResult> =
            onComplete?.invoke(uploadId) ?: defaultCompleteResult(uploadId)

        override suspend fun cancel(uploadId: String): DataResult<AttachmentUploadSessionView> {
            synchronized(lock) { cancelledIds += uploadId }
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
            synchronized(lock) { statusCalls += uploadId }
            return statusResult(uploadId)
        }

        override suspend fun listActive(channelId: ChannelId): DataResult<List<AttachmentUploadRecoveryView>> =
            DataResult.Content(synchronized(lock) { activeUploads.toList() })

        override suspend fun parts(uploadId: String): DataResult<AttachmentUploadPartsView> {
            synchronized(lock) { partsCalls += uploadId }
            return partsViewByUploadId[uploadId]?.let { DataResult.Content(it) }
                ?: DataResult.Error(ScreenError("UPLOAD_SESSION_NOT_FOUND", retryable = false, serverCode = "UPLOAD_SESSION_NOT_FOUND"))
        }

        override suspend fun partUrls(
            uploadId: String,
            partNumbers: List<Int>,
        ): DataResult<AttachmentUploadPartUrlsResponse> {
            synchronized(lock) { partUrlsCalls += uploadId to partNumbers }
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
