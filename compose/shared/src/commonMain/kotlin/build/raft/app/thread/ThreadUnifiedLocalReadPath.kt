@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.MessageFactCompleteness
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.messagesync.core.MessageVersionMergeDecision
import build.raft.app.network.sync.MessageVersionSnapshot
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.evaluateVersionFirstMerge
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
    val focusedId = routePayload.focusedMessageId?.trim()?.takeIf { it.isNotEmpty() }
    val focusedAtLatestReply =
        focusedId != null && mergedTimeline.messages.lastOrNull()?.id == focusedId
    val silentCalibration =
        shouldUseSilentFirstFrameCalibration(
            unifiedMessageStoreEnabled = true,
            durableLastKnown = true,
            durableReachedOldest = baseDurablePayload?.durableReachedOldest == true,
            mainLoadFailed = workingBase.mainLoadFailed,
            localReplyCount = mergedTimeline.messages.size,
            knownReplyCount = effectiveKnownReplyCount,
            hasTruncatedLocalReply = hasTruncatedLocalReply,
            originReady = originReady,
            focusedAtLatestReply = focusedAtLatestReply,
        )

    val hasContent = mergedTimeline.messages.isNotEmpty() || resolvedOrigin != null
    return workingBase.copy(
        status = if (hasContent) "content" else workingBase.status,
        originMessage = resolvedOrigin,
        originStatus = resolvedOriginStatus,
        originErrorCode = if (resolvedOrigin != null) null else workingBase.originErrorCode,
        originNeedsSilentHydration = originNeedsSilentHydration,
        messages = mergedTimeline.messages,
        durableLastKnown = true,
        durableReachedOldest = baseDurablePayload?.durableReachedOldest == true,
        canLoadMoreBefore = if (silentCalibration && isReplyThread) false else (baseDurablePayload?.canLoadMoreBefore ?: false),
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
            "external", "external_projection" -> "external"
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
        isOwn = kind != "system" && authorId.isNotEmpty() && authorId == currentUserId,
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
