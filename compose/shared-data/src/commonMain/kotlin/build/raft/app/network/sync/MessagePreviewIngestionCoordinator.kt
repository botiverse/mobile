package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.InboxItem
import build.raft.app.model.InboxItemKind
import build.raft.messagesync.core.MessageVersionMergeDecision

/** Outcome of ingesting Activity or Channel thread summary previews into isolated `messagePreviewEntity`. */
@RaftCoreInternalApi data class MessagePreviewIngestionReport(
    val scopesWritten: Int = 0,
    val previewsWritten: Int = 0,
    val hydrationNeededIds: Set<String> = emptySet(),
    val partitionRevoked: Boolean = false,
    val skippedFlagOff: Boolean = false,
) {
    companion object {
        val SkippedFlagOff: MessagePreviewIngestionReport = MessagePreviewIngestionReport(skippedFlagOff = true)
    }
}

/**
 * Unified Message Sync Engine Phase 1b preview ingestion coordinator (RFC v5 §5 Phase 1):
 * ingests previews and soft `knownReplyCount` hints from Activity (`InboxItem`s) and Channel
 * thread summaries (`ThreadRepliesAcceptedProjection`s) into isolated `messagePreviewEntity` and
 * `syncCursorEntity.knownReplyCount`.
 *
 * Invariants:
 * 1. Strictly gated on `mobile_unified_message_store_v0`: when [unifiedMessageStoreEnabled] is
 *    false, performs ZERO reads from and ZERO writes to `messagePreviewEntity` or `syncCursorEntity`.
 * 2. Preserves the `botiverse/slock#18192` message-ID-to-revision binding invariants via
 *    [extractInboxItemMessagePreviews]: `parentMessageBodyRevision` binds ONLY to `parentMessageId`,
 *    `lastMessageBodyRevision` binds ONLY to `lastMessageId`, and `latestActivityBodyRevision` binds
 *    ONLY to `latestActivityMessageId` (never compared against `parentMessageId`).
 * 3. Every write is provenance-fenced by [expectedPartitionGeneration]; account/server switches
 *    mid-flight discard the batch cleanly.
 */
@RaftCoreInternalApi class MessagePreviewIngestionCoordinator(
    private val engine: CanonicalMessageV2GenerationEngine,
    private val nowMillis: () -> Long,
    /**
     * Optional scope-partition resolver seam for routing specific scopes (e.g. Joint Channel
     * partition rules) before committing to `messagePreviewEntity`. Defaults to [basePartition].
     */
    private val scopePartitionResolver: (
        basePartition: DurablePartitionKey,
        scopeKind: String,
        scopeId: SyncScopeId,
    ) -> DurablePartitionKey = { basePartition, _, _ -> basePartition },
    private val diagnosticsLogger: (String) -> Unit = {},
) {
    suspend fun ingestActivityItems(
        partition: DurablePartitionKey,
        items: List<InboxItem>,
        expectedPartitionGeneration: Long,
        unifiedMessageStoreEnabled: Boolean,
        writtenAtMs: Long = nowMillis(),
    ): MessagePreviewIngestionReport {
        if (!unifiedMessageStoreEnabled) return MessagePreviewIngestionReport.SkippedFlagOff
        if (items.isEmpty()) return MessagePreviewIngestionReport()
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)

        val previewsByScope = LinkedHashMap<Pair<String, SyncScopeId>, MutableList<MessagePreviewRecord>>()
        val knownReplyCountByScope = LinkedHashMap<Pair<String, SyncScopeId>, Int>()

        items.forEach { item ->
            extractInboxItemMessagePreviews(item, writtenAtMs).forEach { candidate ->
                val key = candidate.scopeKind to candidate.scopeId
                previewsByScope.getOrPut(key) { mutableListOf() }.add(candidate.preview)
            }
            if (item.kind == InboxItemKind.Thread && item.replyCount > 0) {
                val threadScopeId = item.threadChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
                if (threadScopeId != null) {
                    val key = "thread" to threadScopeId
                    val previous = knownReplyCountByScope[key]
                    if (previous == null || item.replyCount > previous) {
                        knownReplyCountByScope[key] = item.replyCount
                    }
                    // Ensure thread scope still updates knownReplyCount even when it had no preview rows.
                    previewsByScope.getOrPut(key) { mutableListOf() }
                }
            }
        }

        if (previewsByScope.isEmpty()) return MessagePreviewIngestionReport()

        var scopesWritten = 0
        var previewsWritten = 0
        val hydrationNeededIds = LinkedHashSet<String>()
        var partitionRevoked = false

        for ((scopePair, previews) in previewsByScope) {
            val (scopeKind, scopeId) = scopePair
            val targetPartition = scopePartitionResolver(partition, scopeKind, scopeId)
            val scope = SyncScopeKey(partition = targetPartition, scopeId = scopeId, scopeKind = scopeKind)
            val knownReplyCount = knownReplyCountByScope[scopePair]
            val dedupedPreviews = dedupePreviewRecordsById(previews)
            val expectedGen =
                if (targetPartition == partition) {
                    expectedPartitionGeneration
                } else {
                    engine.partitionGeneration(targetPartition)
                }
            when (
                val commit =
                    engine.upsertPreviews(
                        scope = scope,
                        previews = dedupedPreviews,
                        expectedPartitionGeneration = expectedGen,
                        knownReplyCount = knownReplyCount,
                    )
            ) {
                CanonicalMessageV2PreviewCommitResult.PartitionRevoked -> {
                    partitionRevoked = true
                    break
                }
                is CanonicalMessageV2PreviewCommitResult.Committed -> {
                    if (commit.write.writtenIds.isNotEmpty() || knownReplyCount != null) {
                        scopesWritten += 1
                    }
                    previewsWritten += commit.write.writtenIds.size
                    hydrationNeededIds += commit.write.hydrationNeededIds
                }
            }
        }

        if (scopesWritten > 0 || hydrationNeededIds.isNotEmpty() || partitionRevoked) {
            diagnosticsLogger(
                "unified_preview_ingest source=activity server=${partition.serverId} " +
                    "scopes=$scopesWritten previews=$previewsWritten " +
                    "hydrationNeeded=${hydrationNeededIds.size} revoked=$partitionRevoked",
            )
        }
        return MessagePreviewIngestionReport(
            scopesWritten = scopesWritten,
            previewsWritten = previewsWritten,
            hydrationNeededIds = hydrationNeededIds,
            partitionRevoked = partitionRevoked,
        )
    }

    suspend fun ingestChannelThreadSummaries(
        partition: DurablePartitionKey,
        projections: Collection<ThreadRepliesAcceptedProjection>,
        expectedPartitionGeneration: Long,
        unifiedMessageStoreEnabled: Boolean,
        writtenAtMs: Long = nowMillis(),
    ): MessagePreviewIngestionReport {
        if (!unifiedMessageStoreEnabled) return MessagePreviewIngestionReport.SkippedFlagOff
        if (projections.isEmpty()) return MessagePreviewIngestionReport()
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)

        var scopesWritten = 0
        var previewsWritten = 0
        val hydrationNeededIds = LinkedHashSet<String>()
        var partitionRevoked = false

        for (projection in projections) {
            if (projection.fromLocalCache) continue
            if (!projection.identity.isValid()) continue
            val threadScopeId = projection.identity.threadChannelId.trim().takeIf { it.isNotEmpty() } ?: continue
            val previews =
                projection.model.replies.mapNotNull { reply ->
                    reply.toChannelSummaryPreviewRecord(writtenAtMs)
                }
            val knownReplyCount = projection.model.replyCount.takeIf { it >= 0 }
            if (previews.isEmpty() && knownReplyCount == null) continue

            val targetPartition = scopePartitionResolver(partition, "thread", threadScopeId)
            val scope = SyncScopeKey(partition = targetPartition, scopeId = threadScopeId, scopeKind = "thread")
            val expectedGen =
                if (targetPartition == partition) {
                    expectedPartitionGeneration
                } else {
                    engine.partitionGeneration(targetPartition)
                }
            when (
                val commit =
                    engine.upsertPreviews(
                        scope = scope,
                        previews = dedupePreviewRecordsById(previews),
                        expectedPartitionGeneration = expectedGen,
                        knownReplyCount = knownReplyCount,
                    )
            ) {
                CanonicalMessageV2PreviewCommitResult.PartitionRevoked -> {
                    partitionRevoked = true
                    break
                }
                is CanonicalMessageV2PreviewCommitResult.Committed -> {
                    if (commit.write.writtenIds.isNotEmpty() || knownReplyCount != null) {
                        scopesWritten += 1
                    }
                    previewsWritten += commit.write.writtenIds.size
                    hydrationNeededIds += commit.write.hydrationNeededIds
                }
            }
        }

        if (scopesWritten > 0 || hydrationNeededIds.isNotEmpty() || partitionRevoked) {
            diagnosticsLogger(
                "unified_preview_ingest source=channel_summary server=${partition.serverId} " +
                    "scopes=$scopesWritten previews=$previewsWritten " +
                    "hydrationNeeded=${hydrationNeededIds.size} revoked=$partitionRevoked",
            )
        }
        return MessagePreviewIngestionReport(
            scopesWritten = scopesWritten,
            previewsWritten = previewsWritten,
            hydrationNeededIds = hydrationNeededIds,
            partitionRevoked = partitionRevoked,
        )
    }
}

private fun ReplyPreview.toChannelSummaryPreviewRecord(writtenAtMs: Long): MessagePreviewRecord? {
    val cleanId = messageId.trim().takeIf { it.isNotEmpty() } ?: return null
    val isTruncated = truncated == true
    return MessagePreviewRecord(
        id = cleanId,
        content = content,
        senderId = senderId.trim().takeIf { it.isNotEmpty() },
        senderName = (senderDisplayName ?: senderName).trim().takeIf { it.isNotEmpty() },
        senderType = senderType.trim().takeIf { it.isNotEmpty() },
        createdAt = createdAt.trim().takeIf { it.isNotEmpty() },
        updatedAt = updatedAt?.trim()?.takeIf { it.isNotEmpty() },
        bodyRevision = normalizeCanonicalBodyRevision(bodyRevision),
        truncated = isTruncated,
        attachmentCount = (attachmentCount ?: 0).coerceAtLeast(0),
        needsFullHydration = isTruncated,
        source = MessagePreviewSource.ChannelReplySummary,
        writtenAtMs = writtenAtMs,
    )
}

private fun dedupePreviewRecordsById(records: List<MessagePreviewRecord>): List<MessagePreviewRecord> {
    if (records.size <= 1) return records
    val byId = LinkedHashMap<String, MessagePreviewRecord>(records.size)
    records.forEach { candidate ->
        val existing = byId[candidate.id]
        if (existing == null) {
            byId[candidate.id] = candidate
        } else {
            val decision =
                evaluateVersionFirstMerge(
                    stored = MessageVersionSnapshot(
                        bodyRevision = existing.bodyRevision,
                        updatedAt = existing.updatedAt,
                        content = existing.content,
                        completeness = MessageFactCompleteness.PreviewStub,
                        truncated = existing.truncated,
                    ),
                    incoming = MessageVersionSnapshot(
                        bodyRevision = candidate.bodyRevision,
                        updatedAt = candidate.updatedAt,
                        content = candidate.content,
                        completeness = MessageFactCompleteness.PreviewStub,
                        truncated = candidate.truncated,
                    ),
                )
            val replace =
                when (decision) {
                    is MessageVersionMergeDecision.AcceptIncoming,
                    MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate,
                    -> true
                    is MessageVersionMergeDecision.MergeSameVersion ->
                        // Prefer non-truncated preview over truncated preview at the same version.
                        existing.truncated && !candidate.truncated
                    else -> false
                }
            if (replace) byId[candidate.id] = candidate
        }
    }
    return byId.values.toList()
}
