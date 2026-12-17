package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.network.RaftWireTransferProgress
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@RaftCoreInternalApi const val CHUNKED_PART_URL_EXPIRY_MARGIN_MS: Long = 30_000L
@RaftCoreInternalApi const val CHUNKED_PART_URL_MIN_AGE_FOR_EXPIRY_MS: Long = 60_000L
@RaftCoreInternalApi const val CHUNKED_PART_MAX_TRIES: Int = 5
@RaftCoreInternalApi const val CHUNKED_PART_FIRST_BACKOFF_MS: Long = 1_000L
private const val CHUNKED_CONTROL_MAX_TRIES: Int = 3
private const val CHUNKED_COMPLETE_MAX_ROUNDS: Int = 3

private val CHUNKED_CONTROL_RETRY_CODES =
    setOf(
        "upload_rate_limited",
        "upload_storage_unavailable",
    )

private val CHUNKED_COMPLETE_RETRY_CODES =
    setOf(
        "upload_verification_in_progress",
        "upload_storage_unavailable",
        "upload_object_not_found",
    )

private val CHUNKED_START_OVER_CODES =
    setOf(
        "upload_session_not_found",
        "upload_session_expired",
        "upload_session_canceled",
        "upload_object_mismatch",
        "upload_invalid_request",
    )

@RaftCoreInternalApi data class ChunkedByteRange(
    val offsetBytes: Long,
    val lengthBytes: Long,
)

/** Bytes `[(partNumber - 1) * partSizeBytes, min(partNumber * partSizeBytes, sizeBytes))`. */
@RaftCoreInternalApi fun chunkedPartRange(
    partSizeBytes: Long,
    sizeBytes: Long,
    partNumber: Int,
): ChunkedByteRange {
    require(partSizeBytes > 0L && sizeBytes > 0L && partNumber >= 1) {
        "Invalid chunked part parameters"
    }
    val offset = (partNumber - 1L) * partSizeBytes
    val end = minOf(offset + partSizeBytes, sizeBytes)
    require(offset < sizeBytes && end > offset) {
        "Chunked part $partNumber is outside file length $sizeBytes"
    }
    return ChunkedByteRange(offsetBytes = offset, lengthBytes = end - offset)
}

@RaftCoreInternalApi fun expectedChunkedPartCount(partSizeBytes: Long, sizeBytes: Long): Int =
    ((sizeBytes + partSizeBytes - 1L) / partSizeBytes).toInt()

@RaftCoreInternalApi fun expectedChunkedPartBytes(
    partSizeBytes: Long,
    partCount: Int,
    sizeBytes: Long,
    partNumber: Int,
): Long =
    if (partNumber < partCount) {
        partSizeBytes
    } else {
        sizeBytes - (partCount - 1L) * partSizeBytes
    }

@RaftCoreInternalApi data class ChunkedUploadTransferStats(
    var parts: Int = 0,
    var partRetries: Int = 0,
    var resumed: Boolean = false,
    var concurrency: Int = 0,
    var staleRelease: String? = null,
)

@RaftCoreInternalApi enum class ChunkedTransferFailureReason {
    Refused,
    Rejected,
    RetriesExhausted,
    Stalled,
    ControlError,
}

@RaftCoreInternalApi sealed interface ChunkedTransferOutcome {
    data object Uploaded : ChunkedTransferOutcome
    data object UploadGone : ChunkedTransferOutcome
    data object AuthorityChanged : ChunkedTransferOutcome
    data class Failed(
        val partNumber: Int,
        val reason: ChunkedTransferFailureReason,
        val httpStatus: Int? = null,
        val controlError: DataResult<Nothing>? = null,
    ) : ChunkedTransferOutcome
}

@RaftCoreInternalApi data class ChunkedSessionCompleteOutcome(
    val uploadId: String,
    val attachment: Attachment,
    val stats: ChunkedUploadTransferStats,
)

/**
 * Transfers [partNumbers] of a chunked attachment upload with at most [maxConcurrency] parts in
 * flight, coalesced `part-urls` refresh on expiry / HTTP 403, exponential backoff (1, 2, 4, 8 s;
 * 5 tries) on transient/stalled failures, and monotonic aggregate progress across finished +
 * in-flight parts.
 */
@RaftCoreInternalApi suspend fun transferChunkedParts(
    file: PlatformFile,
    sizeBytes: Long,
    partSizeBytes: Long,
    partCount: Int,
    maxConcurrency: Int,
    partNumbers: List<Int>,
    initialUrls: Map<Int, AttachmentUploadPartUrl>,
    initialUrlsExpireAtIso: String?,
    refreshUrls: suspend (List<Int>) -> DataResult<AttachmentUploadPartUrlsResponse>,
    putPart: suspend (
        part: AttachmentUploadPartUrl,
        file: PlatformFile,
        offsetBytes: Long,
        lengthBytes: Long,
        onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
    ) -> DataResult<AttachmentUploadPartPutOutcome>,
    alreadySentBytes: Long = 0L,
    onUploadProgress: ((RaftWireTransferProgress) -> Unit)? = null,
    stats: ChunkedUploadTransferStats = ChunkedUploadTransferStats(),
    delayMillis: suspend (Long) -> Unit = ::delay,
    nowMillis: () -> Long = ::defaultNowMillis,
): ChunkedTransferOutcome {
    if (partNumbers.isEmpty()) return ChunkedTransferOutcome.Uploaded

    val stateLock = SynchronizedObject()
    val urls = LinkedHashMap<Int, AttachmentUploadPartUrl>(initialUrls)
    val expiresAtMs = LinkedHashMap<Int, Long>()
    val signedAtMs = LinkedHashMap<Int, Long>()
    val initialExpiryMs = parseIsoEpochMillisOrInfinity(initialUrlsExpireAtIso)
    initialUrls.keys.forEach { partNum ->
        expiresAtMs[partNum] = initialExpiryMs
        signedAtMs[partNum] = Long.MIN_VALUE
    }

    val refreshMutex = Mutex()
    suspend fun signParts(requestedParts: List<Int>): DataResult<Unit> {
        val unique = requestedParts.distinct()
        var index = 0
        while (index < unique.size) {
            val batch = unique.subList(index, minOf(index + ATTACHMENT_CHUNKED_UPLOAD_MAX_PART_URLS_PER_REQUEST, unique.size))
            when (val response = refreshUrls(batch)) {
                is DataResult.Content -> {
                    val expiry = parseIsoEpochMillisOrInfinity(response.data.partUrlsExpireAt)
                    val signedAt = nowMillis()
                    synchronized(stateLock) {
                        response.data.parts.forEach { part ->
                            urls[part.partNumber] = part
                            expiresAtMs[part.partNumber] = expiry
                            signedAtMs[part.partNumber] = signedAt
                        }
                    }
                }
                is DataResult.Error -> return response
                is DataResult.NoPermission -> return response
                is DataResult.Empty ->
                    return DataResult.Error(ScreenError("UPLOAD_PART_URLS_FAILED", retryable = true))
            }
            index += ATTACHMENT_CHUNKED_UPLOAD_MAX_PART_URLS_PER_REQUEST
        }
        return DataResult.Content(Unit)
    }

    val unsigned = partNumbers.filter { partNum -> synchronized(stateLock) { partNum !in urls } }
    if (unsigned.isNotEmpty()) {
        val signed = signParts(unsigned)
        if (signed !is DataResult.Content) {
            return ChunkedTransferOutcome.Failed(
                partNumber = unsigned.first(),
                reason = ChunkedTransferFailureReason.ControlError,
                controlError = signed.asNothingError("UPLOAD_PART_URLS_FAILED"),
            )
        }
    }

    val queue = ArrayDeque<Int>(partNumbers)
    val started = LinkedHashSet<Int>()
    var finishedBytes = alreadySentBytes.coerceAtLeast(0L)
    var maxReportedBytes = finishedBytes
    val inFlightBytes = LinkedHashMap<Int, Long>()

    fun reportProgressLocked() {
        var totalSent = finishedBytes
        inFlightBytes.values.forEach { totalSent += it }
        val clamped = totalSent.coerceIn(0L, sizeBytes)
        if (clamped > maxReportedBytes) {
            maxReportedBytes = clamped
            onUploadProgress?.invoke(RaftWireTransferProgress(bytesTransferred = clamped, bytesTotal = sizeBytes))
        }
    }

    if (finishedBytes > 0L) {
        onUploadProgress?.invoke(RaftWireTransferProgress(bytesTransferred = finishedBytes.coerceAtMost(sizeBytes), bytesTotal = sizeBytes))
    }

    suspend fun renewUrl(partNumber: Int, stale: AttachmentUploadPartUrl?): DataResult<AttachmentUploadPartUrl> {
        return refreshMutex.withLock {
            val current = synchronized(stateLock) { urls[partNumber] }
            if (current != null && current !== stale) {
                return@withLock DataResult.Content(current)
            }
            val toSign =
                synchronized(stateLock) {
                    buildList {
                        add(partNumber)
                        addAll(started)
                        addAll(queue)
                    }.distinct().take(ATTACHMENT_CHUNKED_UPLOAD_MAX_PART_URLS_PER_REQUEST)
                }
            when (val signed = signParts(toSign)) {
                is DataResult.Content -> {
                    val refreshed = synchronized(stateLock) { urls[partNumber] }
                    if (refreshed != null && refreshed !== stale) {
                        DataResult.Content(refreshed)
                    } else {
                        DataResult.Error(ScreenError("UPLOAD_PART_URLS_FAILED", retryable = true))
                    }
                }
                is DataResult.Error -> signed
                is DataResult.NoPermission -> signed
                is DataResult.Empty -> DataResult.Error(ScreenError("UPLOAD_PART_URLS_FAILED", retryable = true))
            }
        }
    }

    var terminalOutcome: ChunkedTransferOutcome? = null
    val lanes = maxConcurrency.coerceIn(1, partNumbers.size)
    stats.concurrency = maxOf(stats.concurrency, lanes)
    stats.parts = partCount

    coroutineScope {
        val transferScope = this
        fun stopWith(outcome: ChunkedTransferOutcome) {
            val shouldCancel =
                synchronized(stateLock) {
                    if (terminalOutcome == null) {
                        terminalOutcome = outcome
                        true
                    } else {
                        false
                    }
                }
            if (shouldCancel) {
                transferScope.coroutineContext.cancelChildren()
            }
        }

        suspend fun sendPart(partNumber: Int): ChunkedTransferOutcome? {
            val range = chunkedPartRange(partSizeBytes, sizeBytes, partNumber)
            var refreshedOn403 = false
            var tries = 1
            while (true) {
                currentCoroutineContext().ensureActive()
                val known = synchronized(stateLock) { urls[partNumber] }
                val now = nowMillis()
                val expiring =
                    synchronized(stateLock) {
                        val exp = expiresAtMs[partNumber] ?: 0L
                        val signedAt = signedAtMs[partNumber] ?: Long.MIN_VALUE
                        now >= exp - CHUNKED_PART_URL_EXPIRY_MARGIN_MS &&
                            (signedAt == Long.MIN_VALUE || now - signedAt >= CHUNKED_PART_URL_MIN_AGE_FOR_EXPIRY_MS)
                    }
                val partUrl =
                    if (known == null || expiring) {
                        when (val renewed = renewUrl(partNumber, known)) {
                            is DataResult.Content -> renewed.data
                            else ->
                                return ChunkedTransferOutcome.Failed(
                                    partNumber = partNumber,
                                    reason = ChunkedTransferFailureReason.ControlError,
                                    controlError = renewed.asNothingError("UPLOAD_PART_URLS_FAILED"),
                                )
                        }
                    } else {
                        known
                    }
                if (tries > 1 || refreshedOn403) {
                    synchronized(stateLock) { stats.partRetries += 1 }
                }
                synchronized(stateLock) { inFlightBytes[partNumber] = 0L }
                val putResult =
                    putPart(partUrl, file, range.offsetBytes, range.lengthBytes) { progress ->
                        synchronized(stateLock) {
                            inFlightBytes[partNumber] = progress.bytesTransferred.coerceIn(0L, range.lengthBytes)
                            reportProgressLocked()
                        }
                    }
                synchronized(stateLock) { inFlightBytes.remove(partNumber) }
                val outcome =
                    when (putResult) {
                        is DataResult.Content -> putResult.data
                        is DataResult.Error ->
                            if (putResult.error.code == "auth_authority_changed") {
                                AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.AuthorityChanged, 409)
                            } else if (putResult.error.retryable) {
                                AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Transient, null)
                            } else {
                                AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Rejected, null)
                            }
                        is DataResult.NoPermission ->
                            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Rejected, 403)
                        is DataResult.Empty ->
                            AttachmentUploadPartPutOutcome(AttachmentUploadPartPutOutcomeKind.Transient, null)
                    }
                when (outcome.kind) {
                    AttachmentUploadPartPutOutcomeKind.Uploaded -> {
                        synchronized(stateLock) {
                            finishedBytes += range.lengthBytes
                            reportProgressLocked()
                        }
                        return null
                    }
                    AttachmentUploadPartPutOutcomeKind.UploadGone ->
                        return ChunkedTransferOutcome.UploadGone
                    AttachmentUploadPartPutOutcomeKind.AuthorityChanged ->
                        return ChunkedTransferOutcome.AuthorityChanged
                    AttachmentUploadPartPutOutcomeKind.Refused -> {
                        if (!refreshedOn403) {
                            // 403 refreshes that part's URL once and does not count as a transient try.
                            refreshedOn403 = true
                            when (val renewed = renewUrl(partNumber, partUrl)) {
                                is DataResult.Content -> continue
                                else ->
                                    return ChunkedTransferOutcome.Failed(
                                        partNumber = partNumber,
                                        reason = ChunkedTransferFailureReason.ControlError,
                                        controlError = renewed.asNothingError("UPLOAD_PART_URLS_FAILED"),
                                    )
                            }
                        }
                        return ChunkedTransferOutcome.Failed(
                            partNumber = partNumber,
                            reason = ChunkedTransferFailureReason.Refused,
                            httpStatus = outcome.httpStatus,
                        )
                    }
                    AttachmentUploadPartPutOutcomeKind.Transient,
                    AttachmentUploadPartPutOutcomeKind.Stalled -> {
                        if (tries < CHUNKED_PART_MAX_TRIES) {
                            val backoffMs = CHUNKED_PART_FIRST_BACKOFF_MS shl (tries - 1)
                            delayMillis(backoffMs)
                            tries += 1
                            continue
                        }
                        return ChunkedTransferOutcome.Failed(
                            partNumber = partNumber,
                            reason =
                                if (outcome.kind == AttachmentUploadPartPutOutcomeKind.Stalled) {
                                    ChunkedTransferFailureReason.Stalled
                                } else {
                                    ChunkedTransferFailureReason.RetriesExhausted
                                },
                            httpStatus = outcome.httpStatus,
                        )
                    }
                    AttachmentUploadPartPutOutcomeKind.Rejected ->
                        return ChunkedTransferOutcome.Failed(
                            partNumber = partNumber,
                            reason = ChunkedTransferFailureReason.Rejected,
                            httpStatus = outcome.httpStatus,
                        )
                }
            }
        }

        repeat(lanes) {
            launch {
                while (true) {
                    val nextPart =
                        synchronized(stateLock) {
                            if (terminalOutcome != null) return@synchronized null
                            queue.removeFirstOrNull()?.also { started.add(it) }
                        } ?: break
                    try {
                        val failure = sendPart(nextPart)
                        if (failure != null) {
                            stopWith(failure)
                            break
                        }
                    } finally {
                        synchronized(stateLock) { started.remove(nextPart) }
                    }
                }
            }
        }
    }

    currentCoroutineContext().ensureActive()
    return synchronized(stateLock) { terminalOutcome } ?: ChunkedTransferOutcome.Uploaded
}

/**
 * Full chunked upload lifecycle matching web `directAttachmentUpload.ts` + `chunkedAttachmentUpload.ts`:
 * 1. Check `GET .../active` + local `ChunkedUploadResumeKeyStore` (same-bytes SHA-256 check).
 * 2. Resume a matching session via `GET .../parts` (skipping valid uploaded parts), or cancel
 *    mismatched local-device stale sessions to release quota.
 * 3. Create a new chunked session (`transfer: "chunked"`, plus `fileLastModifiedMs` when advertised),
 *    retrying once on quota refusal if a stale device session was cancelled.
 * 4. If the server answers with single `upload` (e.g. flag turned off mid-flight), delegate to
 *    [runSingleUploadFallback].
 * 5. Transfer parts concurrently, complete (handling `UPLOAD_PARTS_INCOMPLETE` / `UPLOAD_STORAGE_UNAVAILABLE`
 *    / `UPLOAD_VERIFICATION_IN_PROGRESS`), and clean up the local resume key on completion or cancel.
 */
@RaftCoreInternalApi suspend fun DirectAttachmentUploadSessionGateway.runChunkedUploadLifecycle(
    channelId: ChannelId,
    file: PlatformFile,
    sizeBytes: Long,
    clientRequestId: String,
    chunkedCapability: AttachmentChunkedUploadCapability,
    authority: RaftExpectedAuthBinding?,
    resumeKeyStore: ChunkedUploadResumeKeyStore?,
    onPhase: (ThreadComposerDirectUploadPhase) -> Unit = {},
    onUploadProgress: ((RaftWireTransferProgress) -> Unit)? = null,
    onSessionKnown: (uploadId: String) -> Unit = {},
    runSingleUploadFallback: suspend (AttachmentUploadSessionCreateResult) -> DataResult<Attachment>,
    delayMillis: suspend (Long) -> Unit = ::delay,
    nowMillis: () -> Long = ::defaultNowMillis,
): DataResult<ChunkedSessionCompleteOutcome> {
    val stats = ChunkedUploadTransferStats()
    val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
    val envId = authority?.environmentId?.normalizedEnvironmentId().orEmpty()
    val accountId = authority?.accountId?.trim().orEmpty()
    val serverId = authority?.serverId?.trim().orEmpty()
    val hasResumeScope = resumeKeyStore != null && accountId.isNotEmpty() && serverId.isNotEmpty()

    val cachedHeadHashes = LinkedHashMap<Long, String?>()
    suspend fun headSha256(headBytes: Long): String? =
        if (cachedHeadHashes.containsKey(headBytes)) {
            cachedHeadHashes[headBytes]
        } else {
            computeHeadSha256(file, headBytes).also { cachedHeadHashes[headBytes] = it }
        }

    // Track mismatched local-device sessions whose cancel runs before create (slock #19304/#19311).
    val staleCancelIds = mutableListOf<String>()

    suspend fun cancelStaleSession(staleUploadId: String): Boolean {
        val cancelled =
            withContext(NonCancellable) {
                val res = runCatching { cancel(staleUploadId) }.getOrNull()
                val ok =
                    res is DataResult.Content ||
                        (res as? DataResult.Error)?.error?.code == "http_404" ||
                        (res as? DataResult.Error)?.error?.serverCode.equals("UPLOAD_SESSION_NOT_FOUND", ignoreCase = true)
                resumeKeyStore?.delete(staleUploadId)
                ok
            }
        stats.staleRelease = if (cancelled) "cancelled" else "no_answer"
        return cancelled
    }

    // 1. Inspect active sessions on this channel for same-bytes resume or stale local-device cancel.
    val activeUploads: List<AttachmentUploadRecoveryView> =
        if (hasResumeScope) {
            when (val activeResult = runCatching { listActive(channelId) }.getOrNull()) {
                is DataResult.Content -> activeResult.data
                else -> emptyList()
            }
        } else {
            emptyList()
        }

    var resumeCandidate: AttachmentUploadRecoveryView? = null
    if (hasResumeScope && activeUploads.isNotEmpty()) {
        for (entry in activeUploads) {
            if (!matchesRecoveryEntryMetadata(entry, file, sizeBytes)) continue
            val match =
                matchChunkedUploadResumeKey(
                    store = resumeKeyStore!!,
                    uploadId = entry.uploadId,
                    environmentId = envId,
                    accountId = accountId,
                    serverId = serverId,
                    sizeBytes = sizeBytes,
                    computeHeadSha256 = ::headSha256,
                )
            when (match) {
                ChunkedUploadResumeKeyMatch.Match -> {
                    if (resumeCandidate == null) {
                        resumeCandidate = entry
                    }
                }
                ChunkedUploadResumeKeyMatch.Mismatch -> {
                    staleCancelIds += entry.uploadId
                }
                ChunkedUploadResumeKeyMatch.Missing -> Unit
            }
        }
    }

    // Cancel mismatched local-device sessions to release monthly quota immediately (#19304).
    for (staleId in staleCancelIds) {
        cancelStaleSession(staleId)
    }

    // 2. Attempt resume if a same-bytes active session was found (#19276/#19303).
    var activeClientRequestId = clientRequestId
    if (resumeCandidate != null) {
        val candidate = resumeCandidate
        onSessionKnown(candidate.uploadId)
        val resumed =
            tryResumeChunkedSession(
                uploadId = candidate.uploadId,
                initialState = candidate.state,
                file = file,
                sizeBytes = sizeBytes,
                resumeKeyStore = resumeKeyStore,
                onPhase = onPhase,
                onUploadProgress = onUploadProgress,
                stats = stats,
                delayMillis = delayMillis,
                nowMillis = nowMillis,
            )
        when (resumed) {
            is ResumeAttemptResult.Completed -> {
                uploadTiming?.recordChunkedStats(
                    parts = stats.parts,
                    partRetries = stats.partRetries,
                    resumed = true,
                    concurrency = stats.concurrency,
                    staleRelease = stats.staleRelease,
                )
                return DataResult.Content(
                    ChunkedSessionCompleteOutcome(
                        uploadId = candidate.uploadId,
                        attachment = resumed.attachment,
                        stats = stats,
                    )
                )
            }
            is ResumeAttemptResult.StartOver -> {
                resumeKeyStore?.delete(candidate.uploadId)
                withContext(NonCancellable) { runCatching { cancel(candidate.uploadId) } }
                activeClientRequestId = newAttachmentUploadClientRequestId()
            }
            is ResumeAttemptResult.Failed -> {
                uploadTiming?.recordChunkedStats(
                    parts = stats.parts,
                    partRetries = stats.partRetries,
                    resumed = true,
                    concurrency = stats.concurrency,
                    staleRelease = stats.staleRelease,
                )
                return resumed.error
            }
        }
    }

    // 3. Create a fresh chunked session.
    currentCoroutineContext().ensureActive()
    onPhase(ThreadComposerDirectUploadPhase.Creating)
    val fileLastModifiedMs =
        if (chunkedCapability.acceptsFileLastModifiedMs) {
            file.lastModifiedMillis?.takeIf { it in 0L..9_007_199_254_740_991L }
        } else {
            null
        }
    val createRequest =
        AttachmentUploadSessionCreateRequest(
            channelId = channelId,
            filename = file.fileName,
            mimeType = file.mimeType.orEmpty().ifBlank { "application/octet-stream" },
            sizeBytes = sizeBytes,
            clientRequestId = activeClientRequestId,
            transfer = ATTACHMENT_UPLOAD_TRANSFER_CHUNKED,
            fileLastModifiedMs = fileLastModifiedMs,
        )

    var createResult = raftUploadControlCall { create(createRequest) }

    // 4. Quota / active-session refusal retry once after stale device session cancel (#19311).
    if (createResult.isQuotaOrActiveSessionLimitRefusal() && hasResumeScope) {
        var releasedForRetry = false
        val localStaleIds =
            resumeKeyStore!!
                .entriesFor(envId, accountId, serverId, channelId.value)
                .map { it.uploadId }
                .filter { it !in staleCancelIds }
        for (localStaleId in localStaleIds) {
            if (cancelStaleSession(localStaleId)) {
                releasedForRetry = true
            }
        }
        if (releasedForRetry) {
            createResult = create(createRequest)
        }
    }

    val created =
        when (createResult) {
            is DataResult.Content -> createResult.data
            is DataResult.Error -> return createResult
            is DataResult.NoPermission -> return createResult
            is DataResult.Empty ->
                return DataResult.Error(ScreenError("attachment_upload_session_create_failed", retryable = true))
        }

    onSessionKnown(created.uploadId)

    // Server may still answer with a single-PUT session (e.g. flag turned off between capabilities & create).
    val chunkedPlan = created.chunked
    if (chunkedPlan == null) {
        if (created.upload == null) {
            withContext(NonCancellable) { runCatching { cancel(created.uploadId) } }
            return DataResult.Error(ScreenError("attachment_upload_session_contract_invalid", retryable = false))
        }
        return when (val single = runSingleUploadFallback(created)) {
            is DataResult.Content ->
                DataResult.Content(
                    ChunkedSessionCompleteOutcome(
                        uploadId = created.uploadId,
                        attachment = single.data,
                        stats = stats,
                    )
                )
            is DataResult.Error -> single
            is DataResult.NoPermission -> single
            is DataResult.Empty ->
                DataResult.Error(ScreenError("attachment_upload_session_complete_failed", retryable = true))
        }
    }

    // Persist local resume key (NEVER presigned URLs!) so retry/re-pick can resume same bytes.
    if (hasResumeScope) {
        val headBytes = minOf(sizeBytes, chunkedPlan.partSizeBytes, CHUNKED_UPLOAD_RESUME_HEAD_MAX_BYTES)
        val digest = headSha256(headBytes)
        if (digest != null) {
            val now = nowMillis()
            val expiresAtMs =
                chunkedCapability.sessionExpiresInSeconds
                    .takeIf { it > 0 }
                    ?.let { now + it.toLong() * 1_000L }
                    ?: parseIsoEpochMillisOrNull(created.expiresAt)
            resumeKeyStore!!.put(
                ChunkedUploadResumeEntry(
                    uploadId = created.uploadId,
                    clientRequestId = activeClientRequestId,
                    environmentId = envId,
                    accountId = accountId,
                    serverId = serverId,
                    channelId = channelId.value,
                    filename = file.fileName,
                    sizeBytes = sizeBytes,
                    fileLastModifiedMs = fileLastModifiedMs,
                    fileRef = file.fileRef,
                    headBytes = headBytes,
                    headSha256 = digest,
                    savedAtMs = now,
                    expiresAtMs = expiresAtMs,
                )
            )
        }
    }

    return try {
        val attachmentResult =
            sendChunkedPartsAndComplete(
                uploadId = created.uploadId,
                expectedAttachmentId = created.attachmentId,
                file = file,
                sizeBytes = sizeBytes,
                partSizeBytes = chunkedPlan.partSizeBytes,
                partCount = chunkedPlan.partCount,
                maxConcurrency = chunkedPlan.maxConcurrency,
                initialUrls = chunkedPlan.parts.associateBy { it.partNumber },
                initialUrlsExpireAtIso = chunkedPlan.partUrlsExpireAt,
                heldPartNumbers = emptySet(),
                resumeKeyStore = resumeKeyStore,
                onPhase = onPhase,
                onUploadProgress = onUploadProgress,
                stats = stats,
                delayMillis = delayMillis,
                nowMillis = nowMillis,
            )
        uploadTiming?.recordChunkedStats(
            parts = stats.parts,
            partRetries = stats.partRetries,
            resumed = stats.resumed,
            concurrency = stats.concurrency,
            staleRelease = stats.staleRelease,
        )
        when (attachmentResult) {
            is DataResult.Content -> {
                resumeKeyStore?.delete(created.uploadId)
                DataResult.Content(
                    ChunkedSessionCompleteOutcome(
                        uploadId = created.uploadId,
                        attachment = attachmentResult.data,
                        stats = stats,
                    )
                )
            }
            is DataResult.Error -> attachmentResult
            is DataResult.NoPermission -> attachmentResult
            is DataResult.Empty ->
                DataResult.Error(ScreenError("attachment_upload_session_complete_failed", retryable = true))
        }
    } catch (cancellation: CancellationException) {
        withContext(NonCancellable) {
            resumeKeyStore?.delete(created.uploadId)
            runCatching { cancel(created.uploadId) }
        }
        throw cancellation
    }
}

private sealed interface ResumeAttemptResult {
    data class Completed(val attachment: Attachment) : ResumeAttemptResult
    data object StartOver : ResumeAttemptResult
    data class Failed(val error: DataResult<Nothing>) : ResumeAttemptResult
}

private suspend fun DirectAttachmentUploadSessionGateway.tryResumeChunkedSession(
    uploadId: String,
    initialState: String,
    file: PlatformFile,
    sizeBytes: Long,
    resumeKeyStore: ChunkedUploadResumeKeyStore?,
    onPhase: (ThreadComposerDirectUploadPhase) -> Unit,
    onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
    stats: ChunkedUploadTransferStats,
    delayMillis: suspend (Long) -> Unit,
    nowMillis: () -> Long,
): ResumeAttemptResult {
    stats.resumed = true
    if (initialState == "verifying") {
        onPhase(ThreadComposerDirectUploadPhase.Verifying)
        return when (
            val completed =
                completeChunkedWithRetries(
                    uploadId = uploadId,
                    expectedAttachmentId = null,
                    timeFirstAttempt = true,
                    delayMillis = delayMillis,
                )
        ) {
            is DataResult.Content -> {
                resumeKeyStore?.delete(uploadId)
                ResumeAttemptResult.Completed(completed.data)
            }
            else ->
                if (completed.isChunkedStartOverFailure()) {
                    ResumeAttemptResult.StartOver
                } else {
                    ResumeAttemptResult.Failed(completed.asNothingError("attachment_upload_session_complete_failed"))
                }
        }
    }

    val partsResult =
        controlCallWithRetries(delayMillis = delayMillis) {
            parts(uploadId)
        }
    val partsView =
        when (partsResult) {
            is DataResult.Content -> partsResult.data
            else -> {
                return if (partsResult.isChunkedStartOverFailure()) {
                    ResumeAttemptResult.StartOver
                } else {
                    ResumeAttemptResult.Failed(partsResult.asNothingError("UPLOAD_SESSION_STATUS_FAILED"))
                }
            }
        }

    when (partsView.state) {
        "completed" -> {
            onPhase(ThreadComposerDirectUploadPhase.Verifying)
            return when (
                val completed =
                    completeChunkedWithRetries(
                        uploadId = uploadId,
                        expectedAttachmentId = null,
                        timeFirstAttempt = true,
                        delayMillis = delayMillis,
                    )
            ) {
                is DataResult.Content -> {
                    resumeKeyStore?.delete(uploadId)
                    ResumeAttemptResult.Completed(completed.data)
                }
                else ->
                    if (completed.isChunkedStartOverFailure()) {
                        ResumeAttemptResult.StartOver
                    } else {
                        ResumeAttemptResult.Failed(completed.asNothingError("attachment_upload_session_complete_failed"))
                    }
            }
        }
        "canceled", "expired", "failed" -> return ResumeAttemptResult.StartOver
    }

    if (expectedChunkedPartCount(partsView.partSizeBytes, sizeBytes) != partsView.partCount) {
        return ResumeAttemptResult.StartOver
    }

    val heldParts =
        if (partsView.state == "verifying") {
            (1..partsView.partCount).toSet()
        } else {
            partsView.uploadedParts
                .filter { uploaded ->
                    uploaded.partNumber in 1..partsView.partCount &&
                        uploaded.sizeBytes == expectedChunkedPartBytes(
                            partSizeBytes = partsView.partSizeBytes,
                            partCount = partsView.partCount,
                            sizeBytes = sizeBytes,
                            partNumber = uploaded.partNumber,
                        )
                }
                .map { it.partNumber }
                .toSet()
        }

    return try {
        val result =
            sendChunkedPartsAndComplete(
                uploadId = uploadId,
                expectedAttachmentId = null,
                file = file,
                sizeBytes = sizeBytes,
                partSizeBytes = partsView.partSizeBytes,
                partCount = partsView.partCount,
                maxConcurrency = partsView.maxConcurrency,
                initialUrls = emptyMap(),
                initialUrlsExpireAtIso = null,
                heldPartNumbers = heldParts,
                resumeKeyStore = resumeKeyStore,
                onPhase = onPhase,
                onUploadProgress = onUploadProgress,
                stats = stats,
                delayMillis = delayMillis,
                nowMillis = nowMillis,
            )
        when (result) {
            is DataResult.Content -> {
                resumeKeyStore?.delete(uploadId)
                ResumeAttemptResult.Completed(result.data)
            }
            else ->
                if (result.isChunkedStartOverFailure()) {
                    ResumeAttemptResult.StartOver
                } else {
                    ResumeAttemptResult.Failed(result.asNothingError("attachment_upload_session_complete_failed"))
                }
        }
    } catch (cancellation: CancellationException) {
        withContext(NonCancellable) {
            resumeKeyStore?.delete(uploadId)
            runCatching { cancel(uploadId) }
        }
        throw cancellation
    }
}

private suspend fun DirectAttachmentUploadSessionGateway.sendChunkedPartsAndComplete(
    uploadId: String,
    expectedAttachmentId: AttachmentId?,
    file: PlatformFile,
    sizeBytes: Long,
    partSizeBytes: Long,
    partCount: Int,
    maxConcurrency: Int,
    initialUrls: Map<Int, AttachmentUploadPartUrl>,
    initialUrlsExpireAtIso: String?,
    heldPartNumbers: Set<Int>,
    resumeKeyStore: ChunkedUploadResumeKeyStore?,
    onPhase: (ThreadComposerDirectUploadPhase) -> Unit,
    onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
    stats: ChunkedUploadTransferStats,
    delayMillis: suspend (Long) -> Unit,
    nowMillis: () -> Long,
): DataResult<Attachment> {
    var toSend = (1..partCount).filter { it !in heldPartNumbers }
    var signedUrls = initialUrls
    var signedExpireAt = initialUrlsExpireAtIso
    stats.parts = partCount

    for (round in 0 until CHUNKED_COMPLETE_MAX_ROUNDS) {
        currentCoroutineContext().ensureActive()
        if (toSend.isNotEmpty()) {
            onPhase(ThreadComposerDirectUploadPhase.Putting)
            val sendingSet = toSend.toSet()
            var alreadySentBytes = 0L
            for (partNum in 1..partCount) {
                if (partNum !in sendingSet) {
                    alreadySentBytes += expectedChunkedPartBytes(partSizeBytes, partCount, sizeBytes, partNum)
                }
            }
            val transferOutcome =
                transferChunkedParts(
                    file = file,
                    sizeBytes = sizeBytes,
                    partSizeBytes = partSizeBytes,
                    partCount = partCount,
                    maxConcurrency = maxConcurrency,
                    partNumbers = toSend,
                    initialUrls = signedUrls,
                    initialUrlsExpireAtIso = signedExpireAt,
                    refreshUrls = { numbers ->
                        controlCallWithRetries(delayMillis = delayMillis) { partUrls(uploadId, numbers) }
                    },
                    putPart = { part, targetFile, offset, length, progress ->
                        putPart(part, targetFile, offset, length, progress)
                    },
                    alreadySentBytes = alreadySentBytes,
                    onUploadProgress = onUploadProgress,
                    stats = stats,
                    delayMillis = delayMillis,
                    nowMillis = nowMillis,
                )
            when (transferOutcome) {
                is ChunkedTransferOutcome.Uploaded -> Unit
                is ChunkedTransferOutcome.AuthorityChanged ->
                    return DataResult.Error(ScreenError("auth_authority_changed", retryable = true))
                is ChunkedTransferOutcome.UploadGone -> {
                    // 404 NoSuchUpload: contract says read GET .../{uploadId} to determine whether
                    // it was aborted or already assembled by a previous complete call.
                    val statusResult = status(uploadId)
                    val view = (statusResult as? DataResult.Content)?.data
                    if (view != null && view.state == "completed" && view.attachment != null) {
                        val validAttachment =
                            validateCompletedAttachment(
                                expectedUploadId = uploadId,
                                expectedAttachmentId = expectedAttachmentId,
                                actualUploadId = view.uploadId,
                                state = view.state,
                                attachment = view.attachment,
                            )
                        if (validAttachment is DataResult.Content) {
                            return validAttachment
                        }
                    }
                    if (view != null && view.state == "verifying") {
                        onPhase(ThreadComposerDirectUploadPhase.Verifying)
                        return completeChunkedWithRetries(
                            uploadId = uploadId,
                            expectedAttachmentId = expectedAttachmentId,
                            timeFirstAttempt = round == 0,
                            delayMillis = delayMillis,
                        )
                    }
                    resumeKeyStore?.delete(uploadId)
                    return when (view?.state) {
                        "canceled" -> DataResult.Error(ScreenError("UPLOAD_SESSION_CANCELED", retryable = false, serverCode = "UPLOAD_SESSION_CANCELED"))
                        "expired" -> DataResult.Error(ScreenError("UPLOAD_SESSION_EXPIRED", retryable = false, serverCode = "UPLOAD_SESSION_EXPIRED"))
                        "failed" -> DataResult.Error(ScreenError("UPLOAD_OBJECT_MISMATCH", retryable = false, serverCode = "UPLOAD_OBJECT_MISMATCH"))
                        else -> DataResult.Error(ScreenError("UPLOAD_SESSION_NOT_FOUND", retryable = false, serverCode = "UPLOAD_SESSION_NOT_FOUND"))
                    }
                }
                is ChunkedTransferOutcome.Failed -> {
                    return when (transferOutcome.reason) {
                        ChunkedTransferFailureReason.Stalled ->
                            // Keep session & local resume key for Retry.
                            DataResult.Error(
                                ScreenError(
                                    code = "attachment_presigned_upload_timeout",
                                    retryable = true,
                                    serverCode = "UPLOAD_OBJECT_PUT_UNCERTAIN",
                                )
                            )
                        ChunkedTransferFailureReason.RetriesExhausted ->
                            // Keep session & local resume key for Retry.
                            DataResult.Error(
                                ScreenError(
                                    code = "UPLOAD_OBJECT_PUT_UNCERTAIN",
                                    retryable = true,
                                    serverCode = "UPLOAD_OBJECT_PUT_UNCERTAIN",
                                )
                            )
                        ChunkedTransferFailureReason.Refused,
                        ChunkedTransferFailureReason.Rejected -> {
                            withContext(NonCancellable) {
                                resumeKeyStore?.delete(uploadId)
                                runCatching { cancel(uploadId) }
                            }
                            DataResult.Error(
                                ScreenError(
                                    code = "UPLOAD_OBJECT_PUT_FAILED",
                                    retryable = false,
                                    serverCode = "UPLOAD_OBJECT_PUT_FAILED",
                                )
                            )
                        }
                        ChunkedTransferFailureReason.ControlError ->
                            transferOutcome.controlError ?: DataResult.Error(
                                ScreenError("UPLOAD_PART_URLS_FAILED", retryable = true)
                            )
                    }
                }
            }
        }

        currentCoroutineContext().ensureActive()
        onPhase(ThreadComposerDirectUploadPhase.Verifying)
        val completed =
            completeChunkedWithRetries(
                uploadId = uploadId,
                expectedAttachmentId = expectedAttachmentId,
                timeFirstAttempt = round == 0,
                delayMillis = delayMillis,
            )
        if (completed is DataResult.Content) {
            return completed
        }
        val error = (completed as? DataResult.Error)?.error
        val serverCode = error?.serverCode?.trim()?.lowercase() ?: error?.code?.lowercase()
        val missing =
            if (serverCode == "upload_parts_incomplete") {
                error?.missingPartNumbers.orEmpty().filter { it in 1..partCount }.distinct()
            } else {
                emptyList()
            }
        if (missing.isEmpty() || round + 1 >= CHUNKED_COMPLETE_MAX_ROUNDS) {
            if (completed is DataResult.Error && completed.error.code == "attachment_upload_session_contract_invalid") {
                withContext(NonCancellable) {
                    resumeKeyStore?.delete(uploadId)
                    runCatching { cancel(uploadId) }
                }
            }
            return completed
        }
        toSend = missing
        signedUrls = emptyMap()
        signedExpireAt = null
    }
    return DataResult.Error(ScreenError("attachment_upload_session_complete_failed", retryable = true))
}

private suspend fun DirectAttachmentUploadSessionGateway.completeChunkedWithRetries(
    uploadId: String,
    expectedAttachmentId: AttachmentId?,
    timeFirstAttempt: Boolean,
    delayMillis: suspend (Long) -> Unit,
): DataResult<Attachment> {
    var last: DataResult<AttachmentUploadSessionCompleteResult>? = null
    for (attempt in 0 until CHUNKED_CONTROL_MAX_TRIES) {
        currentCoroutineContext().ensureActive()
        val result = raftUploadControlCall(counted = timeFirstAttempt && attempt == 0) { complete(uploadId) }
        last = result
        if (result is DataResult.Content) {
            return validateCompletedAttachment(
                expectedUploadId = uploadId,
                expectedAttachmentId = expectedAttachmentId,
                actualUploadId = result.data.uploadId,
                state = result.data.state,
                attachment = result.data.attachment,
            )
        }
        val error = (result as? DataResult.Error)?.error
        val code = error?.serverCode?.trim()?.lowercase() ?: error?.code?.lowercase()
        if (code !in CHUNKED_COMPLETE_RETRY_CODES || attempt + 1 >= CHUNKED_CONTROL_MAX_TRIES) {
            return result.asNothingError("attachment_upload_session_complete_failed")
        }
        delayMillis(error?.retryAfterMillis ?: (error?.retryAfterSeconds?.times(1_000L)) ?: 1_000L)
    }
    return last.asNothingError("attachment_upload_session_complete_failed")
}

private suspend fun <T> controlCallWithRetries(
    delayMillis: suspend (Long) -> Unit,
    call: suspend () -> DataResult<T>,
): DataResult<T> {
    var last: DataResult<T>? = null
    for (attempt in 0 until CHUNKED_CONTROL_MAX_TRIES) {
        currentCoroutineContext().ensureActive()
        val result = call()
        last = result
        if (result is DataResult.Content) return result
        val error = (result as? DataResult.Error)?.error
        val code = error?.serverCode?.trim()?.lowercase() ?: error?.code?.lowercase()
        if (code !in CHUNKED_CONTROL_RETRY_CODES || attempt + 1 >= CHUNKED_CONTROL_MAX_TRIES) {
            return result
        }
        delayMillis(error?.retryAfterMillis ?: (error?.retryAfterSeconds?.times(1_000L)) ?: 1_000L)
    }
    return last ?: DataResult.Error(ScreenError("attachment_upload_session_unavailable", retryable = true))
}

private fun validateCompletedAttachment(
    expectedUploadId: String,
    expectedAttachmentId: AttachmentId?,
    actualUploadId: String,
    state: String,
    attachment: Attachment?,
): DataResult<Attachment> {
    if (
        state != "completed" ||
        actualUploadId != expectedUploadId ||
        !isLegalAttachmentUploadSessionId(actualUploadId) ||
        attachment == null ||
        (expectedAttachmentId != null && attachment.id != expectedAttachmentId) ||
        !isLegalAttachmentUploadSessionId(attachment.id.value)
    ) {
        return DataResult.Error(ScreenError("attachment_upload_session_contract_invalid", retryable = false))
    }
    return DataResult.Content(attachment)
}

private fun matchesRecoveryEntryMetadata(
    entry: AttachmentUploadRecoveryView,
    file: PlatformFile,
    sizeBytes: Long,
): Boolean {
    if (entry.filename != file.fileName || entry.sizeBytes != sizeBytes) return false
    val entryLastModified = entry.fileLastModifiedMs ?: return true
    val fileLastModified = file.lastModifiedMillis ?: return false
    return entryLastModified == fileLastModified
}

private fun DataResult<*>.isChunkedStartOverFailure(): Boolean {
    val error = (this as? DataResult.Error)?.error ?: return false
    val serverCode = error.serverCode?.trim()?.lowercase()
    val code = error.code.trim().lowercase()
    return serverCode in CHUNKED_START_OVER_CODES || code in CHUNKED_START_OVER_CODES || code == "http_404" || code == "http_410"
}

private fun DataResult<*>.isQuotaOrActiveSessionLimitRefusal(): Boolean {
    val error = (this as? DataResult.Error)?.error ?: return false
    val serverCode = error.serverCode?.trim()?.lowercase()
    val code = error.code.trim().lowercase()
    if (serverCode == "upload_idempotency_conflict" || serverCode == "upload_rate_limited") {
        return false
    }
    return serverCode == "file_upload_quota_exceeded" ||
        serverCode == "upload_quota_exceeded" ||
        code == "file_upload_quota_exceeded" ||
        code == "upload_quota_exceeded" ||
        code == "http_409" ||
        code == "http_429"
}

private fun DataResult<*>?.asNothingError(fallbackCode: String): DataResult<Nothing> =
    when (this) {
        is DataResult.Error -> this
        is DataResult.NoPermission -> this
        else -> DataResult.Error(ScreenError(fallbackCode, retryable = true))
    }

private fun parseIsoEpochMillisOrNull(iso: String?): Long? =
    iso?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        runCatching { Instant.parse(raw).toEpochMilliseconds() }.getOrNull()
    }

private fun parseIsoEpochMillisOrInfinity(iso: String?): Long =
    parseIsoEpochMillisOrNull(iso) ?: Long.MAX_VALUE
