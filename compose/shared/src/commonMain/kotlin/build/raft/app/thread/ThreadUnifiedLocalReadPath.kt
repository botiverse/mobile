@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.MessageFactCompleteness
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.messagesync.core.MessageVersionMergeDecision
import build.raft.app.network.sync.MessageVersionSnapshot
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadDurableReplyParent
import build.raft.app.network.sync.ThreadDurableTimelineAnchor
import build.raft.app.network.sync.ThreadRepliesReadModel
import build.raft.app.network.sync.applyReplyFrame
import build.raft.app.network.sync.evaluateVersionFirstMerge
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.network.sync.toThreadMessageItem
import build.raft.app.toRaftAvatarLabel

internal data class UnifiedLocalMemberProfile(
    val displayName: String,
    val handle: String = displayName,
    val kind: String? = null,
    val avatarWireValue: String? = null,
)

internal fun RaftThreadMessageItem.withUnifiedLocalMemberFallback(
    sourceSenderNameBlank: Boolean,
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile?,
): RaftThreadMessageItem {
    if (authorKind == "system" || authorKind == "external") return this
    val cleanAuthorId = authorId.trim().takeIf { it.isNotEmpty() && it != "unknown" } ?: return this
    val needsName = sourceSenderNameBlank || authorName.isBlank() || authorName == cleanAuthorId
    val needsAvatar = avatarWireValue.isNullOrBlank()
    if (!needsName && !needsAvatar) return this
    val member = memberResolver(cleanAuthorId) ?: return this
    val resolvedName =
        if (needsName) {
            listOf(member.displayName, member.handle)
                .mapNotNull { candidate -> candidate.trim().takeIf { it.isNotEmpty() && it != cleanAuthorId } }
                .firstOrNull()
                ?: authorName
        } else {
            authorName
        }
    val resolvedHandle =
        if (needsName || authorHandle.isBlank()) {
            listOf(member.handle, resolvedName)
                .mapNotNull { candidate -> candidate.trim().takeIf { it.isNotEmpty() && it != cleanAuthorId } }
                .firstOrNull()
                ?: authorHandle
        } else {
            authorHandle
        }
    val resolvedAvatar =
        if (needsAvatar) {
            member.avatarWireValue?.trim()?.takeIf { it.isNotEmpty() } ?: avatarWireValue
        } else {
            avatarWireValue
        }
    if (resolvedName == authorName && resolvedHandle == authorHandle && resolvedAvatar == avatarWireValue) {
        return this
    }
    return copy(
        authorName = resolvedName,
        authorHandle = resolvedHandle,
        avatarLabel = resolvedName.toRaftAvatarLabel(),
        avatarWireValue = resolvedAvatar,
    )
}

internal data class UnifiedOriginLookupResult(
    val message: RaftThreadMessageItem,
    val needsSilentHydration: Boolean,
    val source: String,
)

internal data class UnifiedMergedTimelineResult(
    val messages: List<RaftThreadMessageItem>,
    val previewSuppliedIds: Set<String>,
    val hydrationNeededIds: Set<String>,
)

/**
 * Unified Message Sync Engine Phase 1b (RFC v9 §5):
 * Cross-scope parent message lookup for reply threads:
 * 1. First searches `messageEntity` across scopes for the active account/server partition via
 *    [ThreadDurableLastKnownReader.locateMessage] + [ThreadDurableLastKnownReader.readFactById].
 * 2. Falls back to isolated `messagePreviewEntity` via [ThreadDurableLastKnownReader.readPreviewById]
 *    (setting `needsSilentHydration = true` so the full canonical parent upgrades silently in the
 *    background without flashing `"Refreshing original message…"`).
 * 3. Strictly gated on `mobile_unified_message_store_v0`: performs ZERO preview reads when OFF.
 */
internal suspend fun resolveUnifiedReplyOriginFromLocalStore(
    reader: ThreadDurableLastKnownReader,
    partition: DurablePartitionKey,
    parentChannelId: String?,
    parentMessageId: String,
    currentUserId: String,
    unifiedMessageStoreEnabled: Boolean,
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile? = { null },
    diagnostics: (String) -> Unit = {},
): UnifiedOriginLookupResult? {
    if (!unifiedMessageStoreEnabled) return null
    val cleanParentId = parentMessageId.trim().takeIf { it.isNotEmpty() } ?: return null
    if (partition.consumerId != SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID) return null

    // 1. Cross-scope canonical fact lookup (locateFact -> readFactById).
    val locations = reader.locateMessage(partition, cleanParentId)
    if (locations.isNotEmpty()) {
        val preferred =
            parentChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let { expectedChannelId ->
                locations.firstOrNull { it.scopeId == expectedChannelId }
            } ?: locations.first()
        val scope = SyncScopeKey(partition = partition, scopeId = preferred.scopeId, scopeKind = preferred.scopeKind)
        val fact = reader.readFactById(scope, cleanParentId)
        val projected =
            fact?.envelope?.toThreadMessageItem(
                currentUserId = currentUserId,
                diagnostics = diagnostics,
            )?.withUnifiedLocalMemberFallback(
                sourceSenderNameBlank = fact.envelope.fact.senderName.isBlank(),
                memberResolver = memberResolver,
            )
        if (projected != null) {
            return UnifiedOriginLookupResult(
                message = projected,
                needsSilentHydration = false,
                source = "canonical_fact",
            )
        }
    }

    // 2. Fallback to isolated messagePreviewEntity (never reads SQLite if flag is OFF).
    val previewHits = reader.readPreviewById(partition, cleanParentId, unifiedMessageStoreEnabled = true)
    if (previewHits.isNotEmpty()) {
        val preferred =
            parentChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let { expectedChannelId ->
                previewHits.firstOrNull { it.scopeId == expectedChannelId }
            } ?: previewHits.first()
        val projected =
            preferred.preview.toUnifiedPreviewThreadMessageItem(
                currentUserId = currentUserId,
                memberResolver = memberResolver,
            )
        if (projected != null) {
            return UnifiedOriginLookupResult(
                message = projected,
                needsSilentHydration = true,
                source = "preview_stub",
            )
        }
    }
    return null
}

/**
 * Merges canonical [canonicalMessages] from `messageEntity` with isolated [previews] from
 * `messagePreviewEntity` using `:message-sync-core`'s [evaluateVersionFirstMerge]:
 * - Canonical full bodies are NEVER downgraded by same-version or non-body-updatedAt previews.
 * - Previews fill missing messages (e.g., 1-reply thread opened from Activity or Channel).
 * - Strictly newer previews whose normalized text differs replace displayed text and mark
 *   [UnifiedMergedTimelineResult.hydrationNeededIds] for silent background canonical refetch.
 */
internal fun mergeUnifiedThreadLocalMessages(
    canonicalMessages: List<RaftThreadMessageItem>,
    previews: List<MessagePreviewRecord>,
    currentUserId: String,
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile? = { null },
): UnifiedMergedTimelineResult {
    if (previews.isEmpty()) {
        return UnifiedMergedTimelineResult(
            messages = canonicalMessages,
            previewSuppliedIds = emptySet(),
            hydrationNeededIds = emptySet(),
        )
    }
    val byId = LinkedHashMap<String, RaftThreadMessageItem>(canonicalMessages.size + previews.size)
    canonicalMessages.forEach { byId[it.id] = it }
    val previewSuppliedIds = LinkedHashSet<String>()
    val hydrationNeededIds = LinkedHashSet<String>()

    previews.forEach { preview ->
        val cleanId = preview.id.trim().takeIf { it.isNotEmpty() } ?: return@forEach
        val existing = byId[cleanId]
        val incomingSnapshot =
            MessageVersionSnapshot(
                deletedAt = null,
                bodyRevision = preview.bodyRevision,
                editedAt = null,
                updatedAt = preview.updatedAt,
                content = preview.content,
                completeness = MessageFactCompleteness.PreviewStub,
                truncated = preview.truncated,
            )
        if (existing == null) {
            val projected =
                preview.toUnifiedPreviewThreadMessageItem(
                    currentUserId = currentUserId,
                    memberResolver = memberResolver,
                ) ?: return@forEach
            byId[cleanId] = projected
            previewSuppliedIds += cleanId
            if (preview.needsFullHydration || preview.truncated) {
                hydrationNeededIds += cleanId
            }
            return@forEach
        }
        val storedSnapshot =
            MessageVersionSnapshot(
                deletedAt = existing.deletedAt,
                bodyRevision = existing.bodyRevision?.toString(),
                editedAt = existing.editedAt,
                updatedAt = existing.editedAt ?: existing.timestampLabel,
                content = existing.body,
                completeness =
                    if (existing.activityPreviewSeed) {
                        MessageFactCompleteness.PreviewStub
                    } else {
                        MessageFactCompleteness.CanonicalFull
                    },
                truncated = existing.activityPreviewTruncated,
            )
        when (evaluateVersionFirstMerge(storedSnapshot, incomingSnapshot)) {
            MessageVersionMergeDecision.KeepStored,
            is MessageVersionMergeDecision.MergeSameVersion,
            -> Unit

            MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration -> {
                hydrationNeededIds += cleanId
            }

            MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate,
            is MessageVersionMergeDecision.AcceptIncoming,
            -> {
                val updated =
                    existing.copy(
                        body = preview.content,
                        bodyRevision = preview.bodyRevision?.toLongOrNull() ?: existing.bodyRevision,
                        activityPreviewSeed = true,
                        activityPreviewTruncated = preview.truncated,
                    ).withUnifiedLocalMemberFallback(
                        sourceSenderNameBlank = existing.authorName.isBlank(),
                        memberResolver = memberResolver,
                    )
                byId[cleanId] = updated
                previewSuppliedIds += cleanId
                hydrationNeededIds += cleanId
            }
        }
    }

    return UnifiedMergedTimelineResult(
        messages = byId.values.toList().sortedByThreadTimeline(),
        previewSuppliedIds = previewSuppliedIds,
        hydrationNeededIds = hydrationNeededIds,
    )
}

/**
 * Applies the Unified Read Path (cross-scope parent lookup + canonical-first preview merge +
 * `knownReplyCount` soft-hint silent calibration) to a first-frame thread open payload.
 *
 * When [unifiedMessageStoreEnabled] is false, returns [baseDurablePayload] completely untouched
 * with ZERO reads from `messagePreviewEntity` or `syncCursorEntity.knownReplyCount`.
 */
/**
 * Whether focusing on the latest local message may suppress first-frame loading chrome
 * (Hands 60eace4a). Never silences a preview-only stand-in or a lone 1-message loose anchor
 * whose older history has not been proved yet, nor a thread known to have missing older replies.
 */
internal fun canUseFocusedLatestSilentCalibration(
    messages: List<RaftThreadMessageItem>,
    focusedMessageId: String?,
    durableReachedOldest: Boolean,
    effectiveKnownReplyCount: Int?,
): Boolean {
    val anchor = focusedMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (messages.lastOrNull()?.id != anchor) return false
    if (messages.none { !it.activityPreviewSeed }) return false
    if (durableReachedOldest) return true
    if (effectiveKnownReplyCount != null && effectiveKnownReplyCount > 0) {
        return messages.size >= effectiveKnownReplyCount
    }
    return messages.size > 1
}

internal suspend fun applyUnifiedLocalThreadOpen(
    routePayload: RaftThreadScreenPayload,
    baseDurablePayload: RaftThreadScreenPayload?,
    reader: ThreadDurableLastKnownReader,
    partition: DurablePartitionKey,
    threadChannelId: String?,
    currentUserId: String,
    unifiedMessageStoreEnabled: Boolean,
    fallbackKnownReplyCount: Int? = null,
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile? = { null },
    diagnostics: (String) -> Unit = {},
): RaftThreadScreenPayload? {
    if (!unifiedMessageStoreEnabled) return baseDurablePayload
    if (partition.consumerId != SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID) return baseDurablePayload

    val isReplyThread = routePayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread
    val workingBase = baseDurablePayload ?: routePayload

    // 1. Cross-scope parent message resolution for reply threads.
    var resolvedOrigin = workingBase.originMessage
    var resolvedOriginStatus = workingBase.originStatus
    var originNeedsSilentHydration = workingBase.originNeedsSilentHydration
    if (isReplyThread && resolvedOrigin == null) {
        val parentMessageId =
            workingBase.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }
                ?: workingBase.originParentMessageId?.trim()?.takeIf { it.isNotEmpty() }
        if (parentMessageId != null) {
            val originHit =
                resolveUnifiedReplyOriginFromLocalStore(
                    reader = reader,
                    partition = partition,
                    parentChannelId = workingBase.parentChannelId,
                    parentMessageId = parentMessageId,
                    currentUserId = currentUserId,
                    unifiedMessageStoreEnabled = true,
                    memberResolver = memberResolver,
                    diagnostics = diagnostics,
                )
            if (originHit != null) {
                resolvedOrigin = originHit.message
                resolvedOriginStatus = "loaded"
                originNeedsSilentHydration = originHit.needsSilentHydration
                diagnostics(
                    "unified_thread_open_origin threadId=${threadChannelId.orEmpty()} " +
                        "parentMessageId=$parentMessageId source=${originHit.source} " +
                        "needsSilentHydration=${originHit.needsSilentHydration}",
                )
            }
        }
    }

    // 2. Read isolated previews & soft knownReplyCount hint for the opened thread scope.
    val cleanThreadId = threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val threadScope =
        if (isReplyThread && cleanThreadId != null) {
            SyncScopeKey(partition = partition, scopeId = cleanThreadId, scopeKind = "thread")
        } else {
            null
        }
    val scopePreviews =
        if (threadScope != null) {
            reader.readPreviews(threadScope, unifiedMessageStoreEnabled = true)
        } else {
            emptyList()
        }
    val storedKnownReplyCount =
        if (threadScope != null) {
            reader.readKnownReplyCount(threadScope, unifiedMessageStoreEnabled = true)
        } else {
            null
        }
    val effectiveKnownReplyCount =
        listOfNotNull(
            storedKnownReplyCount?.takeIf { it > 0 },
            fallbackKnownReplyCount?.takeIf { it > 0 },
            resolvedOrigin?.replyCount?.takeIf { it > 0 },
        ).maxOrNull()

    // First-principles invariant (Hands 3f83b320): a canonical fact already stored in messageEntity
    // (including loose realtime rows outside the segmented timeline window) ALWAYS beats a lossy
    // messagePreviewEntity stub of the same or older version.
    val canonicalMessages =
        buildList {
            val baseMessages = baseDurablePayload?.messages.orEmpty()
            addAll(baseMessages)
            if (threadScope != null && scopePreviews.isNotEmpty()) {
                val presentIds = baseMessages.mapTo(HashSet(baseMessages.size)) { it.id }
                scopePreviews.forEach { preview ->
                    val cleanId = preview.id.trim().takeIf { it.isNotEmpty() } ?: return@forEach
                    if (!presentIds.add(cleanId)) return@forEach
                    val canonicalFact = reader.readFactById(threadScope, cleanId) ?: return@forEach
                    val projected =
                        canonicalFact.envelope.toThreadMessageItem(
                            currentUserId = currentUserId,
                            diagnostics = diagnostics,
                        )?.withUnifiedLocalMemberFallback(
                            sourceSenderNameBlank = canonicalFact.envelope.fact.senderName.isBlank(),
                            memberResolver = memberResolver,
                        ) ?: return@forEach
                    add(projected)
                }
            }
        }

    val mergedTimeline =
        mergeUnifiedThreadLocalMessages(
            canonicalMessages = canonicalMessages,
            previews = scopePreviews,
            currentUserId = currentUserId,
            memberResolver = memberResolver,
        )

    val hasAnyLocalData =
        baseDurablePayload != null ||
            mergedTimeline.messages.isNotEmpty() ||
            resolvedOrigin != null
    if (!hasAnyLocalData) {
        return null
    }

    val originReady = !isReplyThread || (resolvedOrigin != null && resolvedOriginStatus == "loaded")
    val hasTruncatedLocalReply = mergedTimeline.messages.any { it.activityPreviewTruncated }
    val baseReachedOldest = baseDurablePayload?.durableReachedOldest == true
    val focusedAtLatestReply =
        canUseFocusedLatestSilentCalibration(
            messages = mergedTimeline.messages,
            focusedMessageId = routePayload.focusedMessageId,
            durableReachedOldest = baseReachedOldest,
            effectiveKnownReplyCount = effectiveKnownReplyCount,
        )
    val silentCalibration =
        shouldUseSilentFirstFrameCalibration(
            unifiedMessageStoreEnabled = true,
            durableLastKnown = true,
            durableReachedOldest = baseReachedOldest,
            mainLoadFailed = workingBase.mainLoadFailed,
            localReplyCount = mergedTimeline.messages.size,
            knownReplyCount = effectiveKnownReplyCount,
            hasTruncatedLocalReply = hasTruncatedLocalReply,
            originReady = originReady,
            focusedAtLatestReply = focusedAtLatestReply,
        )
    val knownRepliesCoveredLocally =
        effectiveKnownReplyCount != null &&
            effectiveKnownReplyCount > 0 &&
            mergedTimeline.messages.size >= effectiveKnownReplyCount

    val hasContent = mergedTimeline.messages.isNotEmpty() || resolvedOrigin != null
    val previewAppended =
        previewStubPastStoredTail(
            mergedMessages = mergedTimeline.messages,
            previewSuppliedIds = mergedTimeline.previewSuppliedIds,
            canonicalMessageIds = canonicalMessages.map { it.id },
        )
    val previewOnly = canonicalMessages.isEmpty() && mergedTimeline.messages.isNotEmpty()
    // #proj-mobile:#687: when durable SQLite reaches the start of a reply thread yet holds fewer
    // replies than knownReplyCount, newer replies are missing below the stored tail.
    val knownReplyCountGap =
        isReplyThread &&
            baseReachedOldest &&
            canonicalMessages.isNotEmpty() &&
            effectiveKnownReplyCount != null &&
            effectiveKnownReplyCount > 0 &&
            mergedTimeline.messages.size < effectiveKnownReplyCount
    val resolvedStandInSource =
        when {
            previewOnly -> ThreadDurableStandInSource.ActivitySeedOnly
            previewAppended -> ThreadDurableStandInSource.DurableWithAppendedSeed
            else -> baseDurablePayload?.durableStandInSource ?: ThreadDurableStandInSource.Durable
        }
    return workingBase.copy(
        status = if (hasContent) "content" else workingBase.status,
        originMessage = resolvedOrigin,
        originStatus = resolvedOriginStatus,
        originErrorCode = if (resolvedOrigin != null) null else workingBase.originErrorCode,
        originNeedsSilentHydration = originNeedsSilentHydration,
        messages = mergedTimeline.messages,
        durableLastKnown = true,
        // #proj-mobile:#601 / #687: a preview stub newer than every stored message sits past an
        // unproven gap (seq is sparse: nothing proves the messages between), and a complete-prefix
        // reply window shorter than knownReplyCount is missing newer replies.
        durableTailGapKnown =
            (baseDurablePayload?.durableTailGapKnown == true) ||
                previewAppended ||
                knownReplyCountGap,
        durableStandInSource = resolvedStandInSource,
        durableReachedOldest = baseReachedOldest,
        canLoadMoreBefore =
            if (isReplyThread && (baseReachedOldest || knownRepliesCoveredLocally)) {
                false
            } else {
                baseDurablePayload?.canLoadMoreBefore ?: false
            },
        canLoadMoreAfter =
            if (silentCalibration && isReplyThread && baseDurablePayload?.canLoadMoreAfter != true) {
                false
            } else {
                baseDurablePayload?.canLoadMoreAfter ?: false
            },
        olderMessagesStatus = "idle",
        newerMessagesStatus = "idle",
        backgroundRefreshing = false,
        errorCode = null,
        silentFirstFrameCalibration = silentCalibration,
        unifiedMessageStoreEnabled = true,
    )
}

internal fun MessagePreviewRecord.toUnifiedPreviewThreadMessageItem(
    currentUserId: String,
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile? = { null },
): RaftThreadMessageItem? {
    val cleanId = id.trim().takeIf { it.isNotEmpty() } ?: return null
    if (content.isBlank() && attachmentCount <= 0) return null
    val authorId = senderId?.trim().orEmpty()
    val member = authorId.takeIf { it.isNotEmpty() && it != ActivitySeedSystemSenderId }?.let(memberResolver)
    val rawKind = senderType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: member?.kind?.trim()?.lowercase()
    val kind =
        when (rawKind) {
            "agent" -> "agent"
            "system" -> "system"
            "external", "external_projection", "third_party_app" -> "external"
            else -> "human"
        }.let { projected -> if (authorId == ActivitySeedSystemSenderId) "system" else projected }
    val authorName =
        if (kind == "system") {
            ActivitySeedSystemAuthorName
        } else {
            listOf(senderName, member?.displayName, member?.handle)
                .mapNotNull { candidate -> candidate?.trim()?.takeIf { it.isNotEmpty() && it != authorId } }
                .firstOrNull()
                .orEmpty()
        }
    val authorHandle =
        if (kind == "system") {
            ActivitySeedSystemAuthorName
        } else {
            listOf(member?.handle, authorName)
                .mapNotNull { candidate -> candidate?.trim()?.takeIf { it.isNotEmpty() && it != authorId } }
                .firstOrNull()
                .orEmpty()
        }
    val avatarWireValue =
        if (kind == "system") {
            null
        } else {
            member?.avatarWireValue?.trim()?.takeIf { it.isNotEmpty() }
        }
    val timestamp = createdAt?.trim()?.takeIf { it.isNotEmpty() } ?: updatedAt?.trim().orEmpty()
    return RaftThreadMessageItem(
        id = cleanId,
        authorId = authorId,
        authorName = authorName,
        authorHandle = authorHandle,
        authorKind = kind,
        isOwn = kind != "system" && kind != "external" && authorId.isNotEmpty() && authorId == currentUserId,
        avatarLabel = authorName.toRaftAvatarLabel(),
        avatarWireValue = avatarWireValue,
        timestampLabel = timestamp,
        createdAtEpochMillis = timestamp.takeIf { it.isNotEmpty() }?.let(::parseRaftTimestampEpochMillisOrNull),
        bodyRevision = bodyRevision?.toLongOrNull(),
        messageType = if (kind == "system") "System" else "Chat",
        body = content,
        activityPreviewTruncated = truncated,
        activityPreviewSeed = true,
    )
}

internal fun mergeMonotonicInlineReplies(
    existing: ThreadRepliesReadModel?,
    incoming: ThreadRepliesReadModel?,
): ThreadRepliesReadModel? {
    if (existing == null) return incoming
    if (incoming == null) return existing
    val incomingReplies = incoming.replies
    if (incomingReplies.isEmpty()) {
        return if (incoming.replyCount > existing.replyCount) {
            existing.copy(replyCount = incoming.replyCount)
        } else {
            existing
        }
    }
    var merged: ThreadRepliesReadModel = existing
    val targetCount = maxOf(existing.replyCount, incoming.replyCount)
    incomingReplies.sortedBy { it.seq }.forEach { reply ->
        merged = merged.applyReplyFrame(reply, targetCount, InlineThreadReplyPreviewLimit)
    }
    val finalCount = maxOf(merged.replyCount, targetCount)
    val finalSnapshotSeq = maxOf(merged.snapshotSeq, incoming.snapshotSeq)
    return if (merged.replyCount == finalCount && merged.snapshotSeq == finalSnapshotSeq) {
        merged
    } else {
        merged.copy(replyCount = finalCount, snapshotSeq = finalSnapshotSeq)
    }
}

private const val UnifiedChildThreadInlineEnrichMaxParents = 16

/**
 * First-principles unified channel-open inline-thread enrichment: when `mobile_unified_message_store_v0`
 * is active, any parent message in the opened channel/DM whose `threadChannelId` is known and whose
 * `inlineReplies` preview is missing or behind `replyCount` synthesizes/merges the latest 1–3
 * non-system replies directly from Sync Core's local child thread scope (`messageEntity` +
 * `messagePreviewEntity`), so Frame 1 expands threads immediately without waiting for network
 * `reply-summaries`.
 */
internal suspend fun RaftThreadScreenPayload.withUnifiedLocalChildThreadInlineReplies(
    reader: ThreadDurableLastKnownReader,
    partition: DurablePartitionKey,
    unifiedMessageStoreEnabled: Boolean,
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile? = { null },
): RaftThreadScreenPayload {
    if (!unifiedMessageStoreEnabled) return this
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) return this
    if (partition.consumerId != SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID) return this
    if (messages.isEmpty()) return this

    val parentChannelId =
        sourceThreadId?.trim()?.takeIf { it.isNotEmpty() }
            ?: streamChannelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return this

    val qualifyingIndices =
        buildList {
            for (idx in messages.indices.reversed()) {
                val msg = messages[idx]
                val childThreadId = msg.threadChannelId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val existing = msg.inlineReplies
                val expectedPreviewCount = minOf(maxOf(msg.replyCount, 1), InlineThreadReplyPreviewLimit)
                val needsEnrich =
                    existing == null ||
                        existing.replies.isEmpty() ||
                        existing.replyCount < msg.replyCount ||
                        existing.replies.size < expectedPreviewCount
                if (needsEnrich && childThreadId != parentChannelId) {
                    add(idx)
                    if (size >= UnifiedChildThreadInlineEnrichMaxParents) break
                }
            }
        }
    if (qualifyingIndices.isEmpty()) return this

    var updated: MutableList<RaftThreadMessageItem>? = null
    for (idx in qualifyingIndices) {
        val msg = messages[idx]
        val childThreadId = msg.threadChannelId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val childScope = SyncScopeKey(partition = partition, scopeId = childThreadId, scopeKind = "thread")
        val canonicalEnvelopes =
            if (reader.supportsTimelineReads) {
                reader.readReplyThreadTimeline(
                    partition = partition,
                    threadChannelId = childThreadId,
                    replyParent = ThreadDurableReplyParent(parentChannelId = parentChannelId, rootMessageId = msg.id),
                    anchor = ThreadDurableTimelineAnchor.Newest(InlineThreadReplyPreviewLimit + 2),
                    touchUserAccess = false,
                )?.envelopes.orEmpty()
            } else {
                emptyList()
            }
        val previews = reader.readPreviews(childScope, unifiedMessageStoreEnabled = true)
        val storedKnownCount = reader.readKnownReplyCount(childScope, unifiedMessageStoreEnabled = true) ?: 0
        if (canonicalEnvelopes.isEmpty() && previews.isEmpty()) continue

        val canonicalFactsById = LinkedHashMap<String, CanonicalMessageNodeV2>(canonicalEnvelopes.size + previews.size)
        canonicalEnvelopes.forEach { envelope ->
            val fact = envelope.fact
            if (fact.id.isNotBlank()) canonicalFactsById[fact.id] = fact
        }
        previews.forEach { preview ->
            val cleanId = preview.id.trim().takeIf { it.isNotEmpty() } ?: return@forEach
            if (cleanId !in canonicalFactsById) {
                reader.readFactById(childScope, cleanId)?.envelope?.fact?.let { fact ->
                    canonicalFactsById[cleanId] = fact
                }
            }
        }

        val candidates = ArrayList<ReplyPreview>(canonicalFactsById.size + previews.size)
        val seenIds = HashSet<String>(canonicalFactsById.size + previews.size)
        canonicalFactsById.values.forEach { fact ->
            val preview = fact.toInlineReplyPreviewOrNull(memberResolver) ?: return@forEach
            if (seenIds.add(preview.messageId)) {
                candidates += preview
            }
        }
        previews.forEach { record ->
            val cleanId = record.id.trim().takeIf { it.isNotEmpty() } ?: return@forEach
            if (cleanId in seenIds) return@forEach
            val preview = record.toInlineReplyPreviewOrNull(memberResolver) ?: return@forEach
            if (seenIds.add(preview.messageId)) {
                candidates += preview
            }
        }
        if (candidates.isEmpty()) continue

        val baseline = msg.inlineReplies ?: initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit)
        val targetCount = maxOf(msg.replyCount, baseline.replyCount, storedKnownCount, candidates.size)
        var merged = baseline
        candidates.sortedWith(compareBy<ReplyPreview>({ it.seq }, { it.createdAt }, { it.messageId })).forEach { reply ->
            merged = merged.applyReplyFrame(reply, targetCount, InlineThreadReplyPreviewLimit)
        }
        val finalModel =
            if (merged.replyCount < targetCount) merged.copy(replyCount = targetCount) else merged
        if (finalModel.replies.isEmpty()) continue
        val nextMsg =
            msg.copy(
                replyCount = maxOf(msg.replyCount, finalModel.replyCount),
                inlineReplies = finalModel,
            )
        if (nextMsg != msg) {
            val list = updated ?: messages.toMutableList().also { updated = it }
            list[idx] = nextMsg
        }
    }
    return updated?.let { copy(messages = it) } ?: this
}

private fun CanonicalMessageNodeV2.toInlineReplyPreviewOrNull(
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile?,
): ReplyPreview? {
    val cleanId = id.trim().takeIf { it.isNotEmpty() } ?: return null
    if (!deletedAt.isNullOrBlank()) return null
    val normalizedType = senderType.trim().lowercase()
    if (normalizedType == "system" || senderId.trim() == ActivitySeedSystemSenderId) return null
    val attachmentCount = attachments.size
    if (content.isBlank() && attachmentCount <= 0) return null
    val cleanSenderId = senderId.trim()
    val member = cleanSenderId.takeIf { it.isNotEmpty() }?.let(memberResolver)
    val resolvedName =
        listOf(senderName, member?.displayName, member?.handle)
            .mapNotNull { candidate -> candidate?.trim()?.takeIf { it.isNotEmpty() && it != cleanSenderId } }
            .firstOrNull()
            .orEmpty()
    val resolvedDisplayName =
        member?.displayName?.trim()?.takeIf { it.isNotEmpty() && it != cleanSenderId }
            ?: resolvedName.takeIf { it.isNotEmpty() }
    val resolvedAvatar = member?.avatarWireValue?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedSenderType =
        normalizedType.takeIf { it.isNotEmpty() }
            ?: when (member?.kind?.trim()?.lowercase()) {
                "agent" -> "agent"
                "external", "external_projection", "third_party_app" -> "external"
                else -> "user"
            }
    return ReplyPreview(
        messageId = cleanId,
        seq = seq.coerceAtLeast(1L),
        content = content,
        senderId = cleanSenderId,
        senderType = resolvedSenderType,
        senderName = resolvedName,
        senderAvatarUrl = resolvedAvatar,
        createdAt = createdAt,
        senderDisplayName = resolvedDisplayName,
        updatedAt = editedAt ?: updatedAt ?: createdAt,
        truncated = false,
        attachmentCount = attachmentCount.takeIf { it > 0 },
    )
}

private fun MessagePreviewRecord.toInlineReplyPreviewOrNull(
    memberResolver: (memberId: String) -> UnifiedLocalMemberProfile?,
): ReplyPreview? {
    val cleanId = id.trim().takeIf { it.isNotEmpty() } ?: return null
    if (content.isBlank() && attachmentCount <= 0) return null
    val cleanSenderId = senderId?.trim().orEmpty()
    val normalizedType = senderType?.trim()?.lowercase().orEmpty()
    if (normalizedType == "system" || cleanSenderId == ActivitySeedSystemSenderId) return null
    val member = cleanSenderId.takeIf { it.isNotEmpty() }?.let(memberResolver)
    val resolvedName =
        listOf(senderName, member?.displayName, member?.handle)
            .mapNotNull { candidate -> candidate?.trim()?.takeIf { it.isNotEmpty() && it != cleanSenderId } }
            .firstOrNull()
            .orEmpty()
    val resolvedDisplayName =
        member?.displayName?.trim()?.takeIf { it.isNotEmpty() && it != cleanSenderId }
            ?: resolvedName.takeIf { it.isNotEmpty() }
    val resolvedAvatar = member?.avatarWireValue?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedSenderType =
        normalizedType.takeIf { it.isNotEmpty() }
            ?: when (member?.kind?.trim()?.lowercase()) {
                "agent" -> "agent"
                "external", "external_projection", "third_party_app" -> "external"
                else -> "user"
            }
    val timestamp = createdAt?.trim()?.takeIf { it.isNotEmpty() } ?: updatedAt?.trim().orEmpty()
    val syntheticSeq =
        (parseRaftTimestampEpochMillisOrNull(timestamp) ?: writtenAtMs).coerceAtLeast(1L)
    return ReplyPreview(
        messageId = cleanId,
        seq = syntheticSeq,
        content = content,
        senderId = cleanSenderId,
        senderType = resolvedSenderType,
        senderName = resolvedName,
        senderAvatarUrl = resolvedAvatar,
        createdAt = timestamp,
        senderDisplayName = resolvedDisplayName,
        updatedAt = updatedAt ?: timestamp,
        truncated = truncated,
        attachmentCount = attachmentCount.takeIf { it > 0 },
    )
}

/**
 * #proj-mobile:#601: the merged local timeline's newest row is a preview stub that no stored message
 * backs, while some stored messages exist: the stub sits past an unproven gap (seq is sparse), so the
 * stored tail is not the conversation's latest. With nothing stored, the stubs are the whole copy.
 */
internal fun previewStubPastStoredTail(
    mergedMessages: List<RaftThreadMessageItem>,
    previewSuppliedIds: Set<String>,
    canonicalMessageIds: List<String>,
): Boolean {
    val newestId = mergedMessages.lastOrNull()?.id ?: return false
    return canonicalMessageIds.isNotEmpty() && newestId in previewSuppliedIds && newestId !in canonicalMessageIds
}
