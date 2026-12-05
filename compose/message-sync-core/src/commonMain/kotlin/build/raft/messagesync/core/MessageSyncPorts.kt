package build.raft.messagesync.core

/**
 * Platform-agnostic storage, preview-extraction, and transport ports for `:message-sync-core`
 * (Unified Message Sync Engine RFC v9).
 *
 * Implementations live in `:shared-data` (SQLDelight + Ktor + MMKV); `:message-sync-core` stays
 * 100% pure common Kotlin with zero platform, SQLite, MMKV, Ktor, or UI dependencies.
 */

data class MessageSyncPartition(
    val environmentId: String,
    val serverId: String,
    val principalId: String,
    val consumerId: String,
)

data class MessageSyncScope(
    val partition: MessageSyncPartition,
    val scopeKind: String,
    val scopeId: String,
)

data class MessageSyncPreviewRecord(
    val id: String,
    val content: String,
    val senderId: String? = null,
    val senderName: String? = null,
    val senderType: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val bodyRevision: String? = null,
    val truncated: Boolean = false,
    val attachmentCount: Int = 0,
    val needsFullHydration: Boolean = false,
    val source: MessagePreviewSource,
    val writtenAtMs: Long,
)

data class ScopedPreviewWriteCandidate(
    val scopeKind: String,
    val scopeId: String,
    val preview: MessageSyncPreviewRecord,
)

/**
 * Pure wire-agnostic input describing a reply preview entry (`ThreadSummary.latestReplies[]` or
 * `InboxItem.latestReplies[]`).
 */
data class ReplyPreviewExtractInput(
    val messageId: String,
    val content: String,
    val senderId: String? = null,
    val senderName: String? = null,
    val senderType: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val bodyRevision: String? = null,
    val truncated: Boolean = false,
    val attachmentCount: Int = 0,
)

/**
 * Pure wire-agnostic input describing an Activity/Inbox row (`InboxItem`), used by
 * [extractInboxPreviewCandidates] to enforce the `botiverse/slock#18192` message-ID-to-revision
 * binding invariants in pure common code.
 */
data class InboxPreviewExtractInput(
    val isThreadRow: Boolean,
    val isChannelOrDmRow: Boolean,
    val isTaskConversation: Boolean = false,
    val channelId: String? = null,
    val channelScopeKind: String? = null,
    val threadChannelId: String? = null,
    val parentChannelId: String? = null,
    val parentScopeKind: String? = null,
    val parentMessageId: String? = null,
    val parentMessagePreview: String? = null,
    val parentMessageBodyRevision: String? = null,
    val parentMessageSenderId: String? = null,
    val parentMessageSenderType: String? = null,
    val parentMessageCreatedAt: String? = null,
    val parentRetracted: Boolean = false,
    val hiddenForMe: Boolean = false,
    val lastMessageId: String? = null,
    val lastMessagePreview: String? = null,
    val lastMessageBodyRevision: String? = null,
    val lastMessageSenderId: String? = null,
    val lastMessageSenderName: String? = null,
    val lastMessageSenderType: String? = null,
    val lastMessageAt: String? = null,
    val latestActivityMessageId: String? = null,
    val latestActivityPreview: String? = null,
    val latestActivityBodyRevision: String? = null,
    val latestActivitySenderId: String? = null,
    val latestActivitySenderName: String? = null,
    val latestActivitySenderType: String? = null,
    val latestActivityAt: String? = null,
    val latestRetracted: Boolean = false,
    val latestHiddenForMe: Boolean = false,
    val latestReplies: List<ReplyPreviewExtractInput> = emptyList(),
)

/**
 * Strictly enforces `botiverse/slock#18192` message-ID-to-revision binding invariants:
 * - `parentMessageBodyRevision` binds ONLY to `parentMessageId` (NEVER compared against `latestActivityBodyRevision`).
 * - `lastMessageBodyRevision` binds ONLY to `lastMessageId`.
 * - `latestActivityBodyRevision` binds ONLY to `latestActivityMessageId`.
 * - Never ingests a parent-text fallback preview as the body of an attachment-only reply.
 */
fun extractInboxPreviewCandidates(
    input: InboxPreviewExtractInput,
    writtenAtMs: Long,
): List<ScopedPreviewWriteCandidate> = buildList {
    if (input.isThreadRow) {
        val threadScopeId = input.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
        val parentId = input.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }
        val parentScopeId = input.parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
        val parentScopeKind = input.parentScopeKind?.trim()?.takeIf { it.isNotEmpty() }

        if (
            !input.isTaskConversation &&
            parentId != null &&
            parentScopeId != null &&
            parentScopeKind != null &&
            !input.hiddenForMe &&
            !input.parentRetracted &&
            !input.parentMessagePreview.isNullOrBlank()
        ) {
            add(
                ScopedPreviewWriteCandidate(
                    scopeKind = parentScopeKind,
                    scopeId = parentScopeId,
                    preview = MessageSyncPreviewRecord(
                        id = parentId,
                        content = input.parentMessagePreview,
                        senderId = input.parentMessageSenderId?.trim()?.takeIf { it.isNotEmpty() },
                        senderType = input.parentMessageSenderType?.trim()?.takeIf { it.isNotEmpty() },
                        createdAt = input.parentMessageCreatedAt?.trim()?.takeIf { it.isNotEmpty() },
                        bodyRevision = normalizeCanonicalBodyRevision(input.parentMessageBodyRevision),
                        truncated = false,
                        attachmentCount = 0,
                        needsFullHydration = false,
                        source = MessagePreviewSource.ActivityParent,
                        writtenAtMs = writtenAtMs,
                    ),
                ),
            )
        }

        val coveredReplyIds = LinkedHashSet<String>()
        if (threadScopeId != null) {
            input.latestReplies.forEach { reply ->
                val replyId = reply.messageId.trim().takeIf { it.isNotEmpty() } ?: return@forEach
                coveredReplyIds += replyId
                add(
                    ScopedPreviewWriteCandidate(
                        scopeKind = "thread",
                        scopeId = threadScopeId,
                        preview = MessageSyncPreviewRecord(
                            id = replyId,
                            content = reply.content,
                            senderId = reply.senderId?.trim()?.takeIf { it.isNotEmpty() },
                            senderName = reply.senderName?.trim()?.takeIf { it.isNotEmpty() },
                            senderType = reply.senderType?.trim()?.takeIf { it.isNotEmpty() },
                            createdAt = reply.createdAt?.trim()?.takeIf { it.isNotEmpty() },
                            updatedAt = reply.updatedAt?.trim()?.takeIf { it.isNotEmpty() },
                            bodyRevision = normalizeCanonicalBodyRevision(reply.bodyRevision),
                            truncated = reply.truncated,
                            attachmentCount = reply.attachmentCount.coerceAtLeast(0),
                            needsFullHydration = reply.truncated,
                            source = MessagePreviewSource.ActivityReply,
                            writtenAtMs = writtenAtMs,
                        ),
                    ),
                )
            }

            val latestActivityId = input.latestActivityMessageId?.trim()?.takeIf { it.isNotEmpty() }
            val latestPreviewText = input.latestActivityPreview?.takeIf { it.isNotBlank() }
            val isParentTextFallback =
                latestPreviewText != null &&
                    !input.parentMessagePreview.isNullOrBlank() &&
                    normalizeMessagePreviewText(latestPreviewText) ==
                    normalizeMessagePreviewText(input.parentMessagePreview)
            if (
                latestActivityId != null &&
                latestPreviewText != null &&
                latestActivityId != parentId &&
                latestActivityId !in coveredReplyIds &&
                !isParentTextFallback &&
                !input.latestHiddenForMe &&
                !input.latestRetracted
            ) {
                add(
                    ScopedPreviewWriteCandidate(
                        scopeKind = "thread",
                        scopeId = threadScopeId,
                        preview = MessageSyncPreviewRecord(
                            id = latestActivityId,
                            content = latestPreviewText,
                            senderId = input.latestActivitySenderId?.trim()?.takeIf { it.isNotEmpty() },
                            senderName = input.latestActivitySenderName?.trim()?.takeIf { it.isNotEmpty() },
                            senderType = input.latestActivitySenderType?.trim()?.takeIf { it.isNotEmpty() },
                            createdAt = input.latestActivityAt?.trim()?.takeIf { it.isNotEmpty() },
                            updatedAt = input.latestActivityAt?.trim()?.takeIf { it.isNotEmpty() },
                            bodyRevision = normalizeCanonicalBodyRevision(input.latestActivityBodyRevision),
                            truncated = false,
                            attachmentCount = 0,
                            needsFullHydration = false,
                            source = MessagePreviewSource.ActivityReply,
                            writtenAtMs = writtenAtMs,
                        ),
                    ),
                )
            }
        }
    } else if (input.isChannelOrDmRow) {
        val scopeId = input.channelId?.trim()?.takeIf { it.isNotEmpty() }
        val scopeKind = input.channelScopeKind?.trim()?.takeIf { it.isNotEmpty() }
        val lastMessageId = input.lastMessageId?.trim()?.takeIf { it.isNotEmpty() }
        if (
            scopeId != null &&
            scopeKind != null &&
            lastMessageId != null &&
            !input.latestHiddenForMe &&
            !input.latestRetracted &&
            !input.lastMessagePreview.isNullOrBlank()
        ) {
            add(
                ScopedPreviewWriteCandidate(
                    scopeKind = scopeKind,
                    scopeId = scopeId,
                    preview = MessageSyncPreviewRecord(
                        id = lastMessageId,
                        content = input.lastMessagePreview,
                        senderId = input.lastMessageSenderId?.trim()?.takeIf { it.isNotEmpty() },
                        senderName = input.lastMessageSenderName?.trim()?.takeIf { it.isNotEmpty() },
                        senderType = input.lastMessageSenderType?.trim()?.takeIf { it.isNotEmpty() },
                        createdAt = input.lastMessageAt?.trim()?.takeIf { it.isNotEmpty() },
                        updatedAt = input.lastMessageAt?.trim()?.takeIf { it.isNotEmpty() },
                        bodyRevision = normalizeCanonicalBodyRevision(input.lastMessageBodyRevision),
                        truncated = false,
                        attachmentCount = 0,
                        needsFullHydration = false,
                        source = MessagePreviewSource.ActivityReply,
                        writtenAtMs = writtenAtMs,
                    ),
                ),
            )
        }
    }
}

/** Storage port implemented by `:shared-data`'s SQLite engine for preview & scope operations. */
interface MessageSyncStoragePort {
    suspend fun readPreviews(scope: MessageSyncScope, unifiedMessageStoreEnabled: Boolean): List<MessageSyncPreviewRecord>
    suspend fun readPreviewById(
        partition: MessageSyncPartition,
        messageId: String,
        unifiedMessageStoreEnabled: Boolean,
    ): List<ScopedPreviewWriteCandidate>
    suspend fun readKnownReplyCount(scope: MessageSyncScope, unifiedMessageStoreEnabled: Boolean): Int?
    suspend fun clearStaleThreadPreviews(
        partition: MessageSyncPartition,
        oldThreadScopeId: String,
        resolvedLocalThreadScopeId: String,
    ): Int
}

/** Transport port implemented by `:shared-data` for silent background hydration and reconciliation. */
interface MessageSyncTransportPort {
    suspend fun requestSilentScopeCalibration(scope: MessageSyncScope)
    suspend fun requestSilentParentHydration(partition: MessageSyncPartition, parentChannelId: String, parentMessageId: String)
}
