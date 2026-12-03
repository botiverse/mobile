package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.InboxItem
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Completeness tier for Priority 3 same-version tie-breaking (Unified Message Sync Engine RFC v2 §2.2).
 */
enum class MessageFactCompleteness(val rank: Int) {
    PreviewStub(0),
    PartialRealtime(1),
    CanonicalFull(2),
}

/** Provenance tag stored on `messagePreviewEntity.source`. */
enum class MessagePreviewSource(val wire: String) {
    ActivityReply("activity_reply"),
    ActivityParent("activity_parent"),
    ChannelReplySummary("channel_reply_summary"),
    ;

    companion object {
        fun fromWire(value: String): MessagePreviewSource? =
            entries.firstOrNull { it.wire == value }
    }
}

/**
 * Comparable version/body snapshot fed into [evaluateVersionFirstMerge].
 */
data class MessageVersionSnapshot(
    val deletedAt: String? = null,
    val bodyRevision: String? = null,
    val editedAt: String? = null,
    val updatedAt: String? = null,
    val content: String = "",
    val completeness: MessageFactCompleteness = MessageFactCompleteness.CanonicalFull,
    val truncated: Boolean = false,
    /**
     * Explicit versionless flag (defaults to true when no deletion/version/timestamp metadata is present,
     * e.g. a legacy `InboxItem.parentMessagePreview` from a server before `slock#18192`).
     */
    val versionless: Boolean =
        deletedAt == null && bodyRevision == null && editedAt == null && updatedAt == null,
)

/**
 * Exact decision produced by the Version-First Merge Lattice (RFC v2 §2.2).
 */
sealed interface MessageVersionMergeDecision {
    /** Discard incoming write; keep stored fact/preview untouched. */
    data object KeepStored : MessageVersionMergeDecision

    /**
     * Incoming version wins unconditionally.
     * - [needsFullHydration]: true when a truncated preview stub should still trigger background hydration.
     * - [deletePreview]: true when a canonical write supersedes any isolated preview row in the same tx.
     */
    data class AcceptIncoming(
        val needsFullHydration: Boolean = false,
        val deletePreview: Boolean = false,
    ) : MessageVersionMergeDecision

    /**
     * Rule B1 / C non-body guard: `incoming.updatedAt > stored.updatedAt` (or newer preview revision),
     * but normalized preview text matches the stored canonical body. Keep the stored `CanonicalFull` body
     * untouched and mark `needsFullHydration = true` for silent background metadata refresh.
     */
    data object KeepStoredBodyMarkNeedsFullHydration : MessageVersionMergeDecision

    /**
     * Rule A / B1 / C text-diff replacement: incoming preview is strictly newer AND its normalized text
     * genuinely differs from the stored canonical body. Surface the updated preview text and mark
     * `needsFullHydration = true` for silent background canonical refetch.
     */
    data object ReplaceDisplayedBodyWithPreviewAndHydrate : MessageVersionMergeDecision

    /**
     * Priority 3 same-version resolution (`CanonicalFull > PartialRealtime > PreviewStub`):
     * callers merge known fields over unknown fields and apply the `localRev` guard.
     */
    data class MergeSameVersion(
        val incomingWinsBody: Boolean,
        val deletePreview: Boolean,
    ) : MessageVersionMergeDecision
}

/**
 * Arbitrary-precision numeric comparison of canonical positive decimal bigint strings
 * (e.g. `"10" > "9"`, `"100000000000000000000" > "99999999999999999999"`).
 * Never uses lexicographical string comparison.
 */
fun compareCanonicalBodyRevision(a: String, b: String): Int {
    val normA = requireNotNull(normalizeCanonicalBodyRevision(a)) { "Non-canonical bodyRevision: '$a'" }
    val normB = requireNotNull(normalizeCanonicalBodyRevision(b)) { "Non-canonical bodyRevision: '$b'" }
    val lengthDiff = normA.length.compareTo(normB.length)
    if (lengthDiff != 0) return lengthDiff
    return normA.compareTo(normB)
}

private val WHITESPACE_RUN_REGEX = Regex("\\s+")

/**
 * Normalizes message text for B1/C preview-vs-canonical body comparison:
 * trims surrounding whitespace and collapses internal whitespace runs (newlines, tabs, spaces)
 * to single ASCII spaces so single-line server previews match multiline canonical bodies cleanly.
 */
fun normalizeMessagePreviewText(text: String): String =
    text.trim().replace(WHITESPACE_RUN_REGEX, " ")

/**
 * Strips trailing truncation ellipsis (`…` or `...`) and trailing whitespace from a normalized preview.
 */
fun stripPreviewEllipsis(normalizedPreview: String): String {
    var trimmed = normalizedPreview.trimEnd()
    while (trimmed.endsWith("\u2026") || trimmed.endsWith("...")) {
        trimmed = when {
            trimmed.endsWith("\u2026") -> trimmed.dropLast(1).trimEnd()
            else -> trimmed.dropLast(3).trimEnd()
        }
    }
    return trimmed
}

/**
 * RFC v2 §2.2 Rule B1 text-diff predicate:
 * - `truncated == false`: differs iff `normalize(preview) != normalize(stored)`
 * - `truncated == true`: differs iff `!normalize(stored).startsWith(stripEllipsis(normalize(preview)))`
 */
fun doesPreviewTextDifferFromCanonical(
    storedContent: String,
    previewContent: String,
    truncated: Boolean,
): Boolean {
    val normStored = normalizeMessagePreviewText(storedContent)
    val normPreview = normalizeMessagePreviewText(previewContent)
    if (!truncated) {
        return normPreview != normStored
    }
    val prefix = stripPreviewEllipsis(normPreview)
    if (prefix.isEmpty()) return false
    return !normStored.startsWith(prefix)
}

/**
 * Pure Version-First Merge Lattice (Unified Message Sync Engine RFC v2 §2.2):
 * 1. Priority 1: One-way tombstone (`deletedAt != null` wins forever).
 * 2. Priority 2: Authoritative `bodyRevision` (Case A), cross-key rules (B1/B2), fallback timestamps (Case C).
 * 3. Priority 3: Same-version completeness (`CanonicalFull > PartialRealtime > PreviewStub`).
 */
fun evaluateVersionFirstMerge(
    stored: MessageVersionSnapshot?,
    incoming: MessageVersionSnapshot,
): MessageVersionMergeDecision {
    val incomingIsCanonical = incoming.completeness != MessageFactCompleteness.PreviewStub
    if (stored == null) {
        return MessageVersionMergeDecision.AcceptIncoming(
            needsFullHydration = !incomingIsCanonical && incoming.truncated,
            deletePreview = incomingIsCanonical,
        )
    }

    val storedDeleted = normalizeCanonicalRetraction(stored.deletedAt) != null
    val incomingDeleted = normalizeCanonicalRetraction(incoming.deletedAt) != null

    // Priority 1: One-way tombstone (deletedAt != null wins forever).
    if (storedDeleted && !incomingDeleted) {
        return MessageVersionMergeDecision.KeepStored
    }
    if (!storedDeleted && incomingDeleted) {
        return MessageVersionMergeDecision.AcceptIncoming(
            needsFullHydration = false,
            deletePreview = incomingIsCanonical,
        )
    }
    if (storedDeleted && incomingDeleted) {
        return evaluatePriority3Completeness(stored, incoming)
    }

    val storedRev = normalizeCanonicalBodyRevision(stored.bodyRevision)
    val incomingRev = normalizeCanonicalBodyRevision(incoming.bodyRevision)
    val storedEditedMs = normalizeCanonicalTimestamp(stored.editedAt)?.let(::parseRaftTimestampEpochMillisOrNull)
    val incomingEditedMs = normalizeCanonicalTimestamp(incoming.editedAt)?.let(::parseRaftTimestampEpochMillisOrNull)
    val storedUpdatedMs = normalizeCanonicalTimestamp(stored.updatedAt)?.let(::parseRaftTimestampEpochMillisOrNull)
    val incomingUpdatedMs = normalizeCanonicalTimestamp(incoming.updatedAt)?.let(::parseRaftTimestampEpochMillisOrNull)

    // Priority 2 — Case A: both sides have authoritative bodyRevision.
    if (storedRev != null && incomingRev != null) {
        val revCmp = compareCanonicalBodyRevision(incomingRev, storedRev)
        return when {
            revCmp < 0 -> MessageVersionMergeDecision.KeepStored
            revCmp > 0 -> {
                if (!incomingIsCanonical && stored.completeness != MessageFactCompleteness.PreviewStub) {
                    if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                        MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
                    } else {
                        MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
                    }
                } else {
                    MessageVersionMergeDecision.AcceptIncoming(
                        needsFullHydration = !incomingIsCanonical && incoming.truncated,
                        deletePreview = incomingIsCanonical,
                    )
                }
            }
            else -> evaluatePriority3Completeness(stored, incoming)
        }
    }

    // Priority 2 — Case B1: stored has bodyRevision, incoming only has timestamp / preview.
    if (storedRev != null && incomingRev == null) {
        if (incoming.versionless) {
            return MessageVersionMergeDecision.KeepStored
        }
        if (!incomingIsCanonical) {
            // Never unconditionally overwrite CanonicalFull body based on updatedAt.
            if (incomingUpdatedMs != null && storedUpdatedMs != null && incomingUpdatedMs > storedUpdatedMs) {
                return if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                    MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
                } else {
                    MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
                }
            }
            return MessageVersionMergeDecision.KeepStored
        }
        // Incoming is canonical/partial without bodyRevision (e.g. older endpoint): compare editedAt if present.
        if (storedEditedMs != null && incomingEditedMs != null) {
            if (incomingEditedMs < storedEditedMs) return MessageVersionMergeDecision.KeepStored
            if (incomingEditedMs > storedEditedMs) {
                return MessageVersionMergeDecision.AcceptIncoming(deletePreview = true)
            }
        }
        return evaluatePriority3Completeness(stored, incoming)
    }

    // Priority 2 — Case B2: incoming has bodyRevision, stored only has timestamp / preview.
    if (storedRev == null && incomingRev != null) {
        if (incomingIsCanonical) {
            return MessageVersionMergeDecision.AcceptIncoming(
                needsFullHydration = false,
                deletePreview = true,
            )
        }
        // Incoming is a PreviewStub with bodyRevision; stored is legacy canonical or preview without bodyRevision.
        return if (stored.completeness == MessageFactCompleteness.PreviewStub) {
            MessageVersionMergeDecision.AcceptIncoming(
                needsFullHydration = incoming.truncated,
                deletePreview = false,
            )
        } else if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
            MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
        } else {
            MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
        }
    }

    // Priority 2 — Case C: neither side has bodyRevision.
    if (incoming.versionless) {
        // Versionless previews (e.g. legacy parentMessagePreview) only insert when nothing exists locally.
        return MessageVersionMergeDecision.KeepStored
    }

    // C1: Compare editedAt first (only set on actual body edits).
    if (incomingEditedMs != null && (storedEditedMs == null || incomingEditedMs > storedEditedMs)) {
        return if (!incomingIsCanonical && stored.completeness != MessageFactCompleteness.PreviewStub) {
            if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
            } else {
                MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
            }
        } else {
            MessageVersionMergeDecision.AcceptIncoming(
                needsFullHydration = !incomingIsCanonical && incoming.truncated,
                deletePreview = incomingIsCanonical,
            )
        }
    }
    if (storedEditedMs != null && incomingEditedMs != null && incomingEditedMs < storedEditedMs) {
        return MessageVersionMergeDecision.KeepStored
    }

    // C2: No strictly newer editedAt -> apply B1 updatedAt + text-diff guard when incoming is preview.
    if (!incomingIsCanonical) {
        if (stored.completeness != MessageFactCompleteness.PreviewStub) {
            if (incomingUpdatedMs != null && storedUpdatedMs != null && incomingUpdatedMs > storedUpdatedMs) {
                return if (doesPreviewTextDifferFromCanonical(stored.content, incoming.content, incoming.truncated)) {
                    MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate
                } else {
                    MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration
                }
            }
            return MessageVersionMergeDecision.KeepStored
        }
        // Preview vs preview without bodyRevision: compare updatedAt.
        if (incomingUpdatedMs != null && storedUpdatedMs != null) {
            if (incomingUpdatedMs < storedUpdatedMs) return MessageVersionMergeDecision.KeepStored
            if (incomingUpdatedMs > storedUpdatedMs) {
                return MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = incoming.truncated)
            }
        } else if (incomingUpdatedMs != null && storedUpdatedMs == null) {
            return MessageVersionMergeDecision.AcceptIncoming(needsFullHydration = incoming.truncated)
        }
    }

    // Priority 3: Same version -> completeness ordering.
    return evaluatePriority3Completeness(stored, incoming)
}

private fun evaluatePriority3Completeness(
    stored: MessageVersionSnapshot,
    incoming: MessageVersionSnapshot,
): MessageVersionMergeDecision {
    if (incoming.completeness.rank < stored.completeness.rank) {
        return MessageVersionMergeDecision.KeepStored
    }
    val incomingIsCanonical = incoming.completeness != MessageFactCompleteness.PreviewStub
    return MessageVersionMergeDecision.MergeSameVersion(
        incomingWinsBody = incoming.completeness.rank >= stored.completeness.rank,
        deletePreview = incomingIsCanonical,
    )
}

/**
 * Isolated message preview record stored in `messagePreviewEntity`.
 */
@RaftCoreInternalApi data class MessagePreviewRecord(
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

/**
 * One preview write candidate targeted at a specific `(scopeKind, scopeId)` within a partition.
 */
@RaftCoreInternalApi data class ScopedMessagePreviewCandidate(
    val scopeKind: String,
    val scopeId: SyncScopeId,
    val preview: MessagePreviewRecord,
)

/**
 * Extracts message preview write candidates from an [InboxItem] while strictly enforcing the
 * `botiverse/slock#18192` message-ID-to-revision binding invariants:
 * - `parentMessageBodyRevision` binds ONLY to `parentMessageId` (never compared against `latestActivityBodyRevision`).
 * - `lastMessageBodyRevision` binds ONLY to `lastMessageId`.
 * - `latestActivityBodyRevision` binds ONLY to `latestActivityMessageId`.
 * - On thread rows, when the latest reply is attachment-only, `latestActivityPreview` falls back to
 *   the parent message's text while `latestActivityBodyRevision` still belongs to the reply. Never
 *   ingest a parent-text fallback preview as the body of `latestActivityMessageId`; prefer `latestReplies[]`
 *   which carries each reply's own content, `attachmentCount`, and `bodyRevision`.
 */
@RaftCoreInternalApi fun extractInboxItemMessagePreviews(
    item: InboxItem,
    writtenAtMs: Long,
): List<ScopedMessagePreviewCandidate> = buildList {
    when (item.kind) {
        InboxItemKind.Thread -> {
            val threadScopeId = item.threadChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
            val parentId = item.parentMessageId?.value?.trim()?.takeIf { it.isNotEmpty() }
            val parentScopeId = item.parentChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
            val parentScopeKind = item.parentChannelType?.trim()?.takeIf { it in CANONICAL_MESSAGE_V2_REPLY_PARENT_SCOPE_KINDS }
                ?: when (item.parentChannelKind) {
                    ConversationKind.DirectMessage -> "dm"
                    ConversationKind.Joint -> "joint"
                    ConversationKind.Channel -> "channel"
                    else -> null
                }

            // 1. Thread parent message preview: strictly keyed to parentMessageId + parentMessageBodyRevision.
            // Task conversation rows carry a task title in parentMessagePreview, never a message body.
            if (
                item.taskConversation == null &&
                parentId != null &&
                parentScopeId != null &&
                parentScopeKind != null &&
                !item.hiddenForMe &&
                !item.parentRetracted &&
                !item.parentMessagePreview.isNullOrBlank()
            ) {
                add(
                    ScopedMessagePreviewCandidate(
                        scopeKind = parentScopeKind,
                        scopeId = parentScopeId,
                        preview = MessagePreviewRecord(
                            id = parentId,
                            content = item.parentMessagePreview,
                            senderId = item.parentMessageSenderId?.trim()?.takeIf { it.isNotEmpty() },
                            senderName = null,
                            senderType = null,
                            createdAt = item.parentMessageCreatedAt,
                            updatedAt = null,
                            bodyRevision = normalizeCanonicalBodyRevision(item.parentMessageBodyRevision),
                            truncated = false,
                            attachmentCount = 0,
                            needsFullHydration = false,
                            source = MessagePreviewSource.ActivityParent,
                            writtenAtMs = writtenAtMs,
                        ),
                    ),
                )
            }

            // 2. Thread latestReplies[]: authoritative per-reply preview + own bodyRevision + attachmentCount.
            val coveredReplyIds = mutableSetOf<String>()
            if (threadScopeId != null) {
                item.latestReplies.forEach { reply ->
                    val replyId = reply.messageId.trim().takeIf { it.isNotEmpty() } ?: return@forEach
                    coveredReplyIds += replyId
                    add(
                        ScopedMessagePreviewCandidate(
                            scopeKind = "thread",
                            scopeId = threadScopeId,
                            preview = MessagePreviewRecord(
                                id = replyId,
                                content = reply.content,
                                senderId = reply.senderId.trim().takeIf { it.isNotEmpty() },
                                senderName = (reply.senderDisplayName ?: reply.senderName).trim().takeIf { it.isNotEmpty() },
                                senderType = reply.senderType.trim().takeIf { it.isNotEmpty() },
                                createdAt = reply.createdAt.trim().takeIf { it.isNotEmpty() },
                                updatedAt = reply.updatedAt?.trim()?.takeIf { it.isNotEmpty() },
                                bodyRevision = normalizeCanonicalBodyRevision(reply.bodyRevision),
                                truncated = reply.truncated == true,
                                attachmentCount = (reply.attachmentCount ?: 0).coerceAtLeast(0),
                                needsFullHydration = reply.truncated == true,
                                source = MessagePreviewSource.ActivityReply,
                                writtenAtMs = writtenAtMs,
                            ),
                        ),
                    )
                }

                // 3. Thread latestActivityMessageId fallback ONLY when not already covered by latestReplies,
                // NOT equal to parentMessageId, and NOT mirroring parentMessagePreview (guards against
                // attachment-only reply parent-text fallback per slock#18192).
                val latestActivityId = item.latestActivityMessageId?.value?.trim()?.takeIf { it.isNotEmpty() }
                val latestPreviewText = item.latestActivityPreview?.takeIf { it.isNotBlank() }
                val isParentTextFallback =
                    latestPreviewText != null &&
                        !item.parentMessagePreview.isNullOrBlank() &&
                        normalizeMessagePreviewText(latestPreviewText) ==
                        normalizeMessagePreviewText(item.parentMessagePreview)
                if (
                    latestActivityId != null &&
                    latestPreviewText != null &&
                    latestActivityId != parentId &&
                    latestActivityId !in coveredReplyIds &&
                    !isParentTextFallback &&
                    !item.latestHiddenForMe &&
                    !item.latestRetracted
                ) {
                    add(
                        ScopedMessagePreviewCandidate(
                            scopeKind = "thread",
                            scopeId = threadScopeId,
                            preview = MessagePreviewRecord(
                                id = latestActivityId,
                                content = latestPreviewText,
                                senderId = item.latestActivitySenderId?.trim()?.takeIf { it.isNotEmpty() },
                                senderName = item.latestActivitySenderName?.trim()?.takeIf { it.isNotEmpty() },
                                senderType = null,
                                createdAt = item.latestActivityAt?.trim()?.takeIf { it.isNotEmpty() },
                                updatedAt = item.latestActivityAt?.trim()?.takeIf { it.isNotEmpty() },
                                bodyRevision = normalizeCanonicalBodyRevision(item.latestActivityBodyRevision),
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

        InboxItemKind.Channel,
        InboxItemKind.DirectMessage,
        -> {
            val scopeId = item.channelId.value.trim().takeIf { it.isNotEmpty() }
            val scopeKind = item.channelType?.trim()?.takeIf { it in CANONICAL_MESSAGE_V2_REPLY_PARENT_SCOPE_KINDS }
                ?: if (item.kind == InboxItemKind.DirectMessage) "dm" else "channel"
            val lastMessageId = item.lastMessageId?.value?.trim()?.takeIf { it.isNotEmpty() }
            if (
                scopeId != null &&
                lastMessageId != null &&
                !item.latestHiddenForMe &&
                !item.latestRetracted &&
                !item.lastMessagePreview.isNullOrBlank()
            ) {
                add(
                    ScopedMessagePreviewCandidate(
                        scopeKind = scopeKind,
                        scopeId = scopeId,
                        preview = MessagePreviewRecord(
                            id = lastMessageId,
                            content = item.lastMessagePreview,
                            senderId = item.lastMessageSenderId?.trim()?.takeIf { it.isNotEmpty() },
                            senderName = item.lastMessageSenderName?.trim()?.takeIf { it.isNotEmpty() },
                            senderType = null,
                            createdAt = item.lastMessageAt?.trim()?.takeIf { it.isNotEmpty() },
                            updatedAt = item.lastMessageAt?.trim()?.takeIf { it.isNotEmpty() },
                            bodyRevision = normalizeCanonicalBodyRevision(item.lastMessageBodyRevision),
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

        InboxItemKind.Object,
        InboxItemKind.MentionAction,
        InboxItemKind.System,
        -> Unit
    }
}

/**
 * Telemetry counters & diagnostic hook for RFC v2 Phase 1 metrics:
 * - `preview_refetch_body_diff_count` (`changed` vs `unchanged`)
 * - `db_auto_reset_count`
 */
@RaftCoreInternalApi interface MessageSyncTelemetryListener {
    fun onPreviewRefetchBodyDiff(
        changed: Boolean,
        scopeKind: String,
        scopeId: String,
        messageId: String,
    ) = Unit

    fun onDbAutoReset(
        appVersion: String,
        schemaVersion: Long,
        reason: String,
    ) = Unit
}

@RaftCoreInternalApi object MessageSyncEngineMetrics {
    const val METRIC_PREVIEW_REFETCH_BODY_DIFF_COUNT: String = "preview_refetch_body_diff_count"
    const val METRIC_DB_AUTO_RESET_COUNT: String = "db_auto_reset_count"

    private val previewRefetchChanged = atomic(0L)
    private val previewRefetchUnchanged = atomic(0L)
    private val dbAutoReset = atomic(0L)
    private val listenerLock = SynchronizedObject()
    private val listeners = mutableListOf<MessageSyncTelemetryListener>()
    private var diagnosticsLogger: ((String) -> Unit)? = null

    val previewRefetchBodyDiffChangedCount: Long
        get() = previewRefetchChanged.value

    val previewRefetchBodyDiffUnchangedCount: Long
        get() = previewRefetchUnchanged.value

    val dbAutoResetCount: Long
        get() = dbAutoReset.value

    fun installDiagnosticsLogger(logger: ((String) -> Unit)?) {
        synchronized(listenerLock) { diagnosticsLogger = logger }
    }

    fun addListener(listener: MessageSyncTelemetryListener) {
        synchronized(listenerLock) { listeners += listener }
    }

    fun removeListener(listener: MessageSyncTelemetryListener) {
        synchronized(listenerLock) { listeners.remove(listener) }
    }

    fun recordPreviewRefetchBodyDiff(
        changed: Boolean,
        scopeKind: String,
        scopeId: String,
        messageId: String,
    ) {
        if (changed) previewRefetchChanged.incrementAndGet() else previewRefetchUnchanged.incrementAndGet()
        val outcome = if (changed) "changed" else "unchanged"
        val (snapshotListeners, logger) = synchronized(listenerLock) { listeners.toList() to diagnosticsLogger }
        logger?.invoke(
            "metric=$METRIC_PREVIEW_REFETCH_BODY_DIFF_COUNT outcome=$outcome " +
                "scopeKind=$scopeKind scopeId=$scopeId messageId=$messageId",
        )
        snapshotListeners.forEach { listener ->
            runCatching { listener.onPreviewRefetchBodyDiff(changed, scopeKind, scopeId, messageId) }
        }
    }

    /**
     * Evaluates whether a canonical refetch triggered by a preview (`needsFullHydration = true`)
     * actually changed the normalized message body, and records [METRIC_PREVIEW_REFETCH_BODY_DIFF_COUNT].
     */
    fun recordPreviewRefetchResult(
        previousCanonicalBody: String,
        refetchedCanonicalBody: String,
        scopeKind: String,
        scopeId: String,
        messageId: String,
    ): Boolean {
        val changed =
            normalizeMessagePreviewText(previousCanonicalBody) !=
                normalizeMessagePreviewText(refetchedCanonicalBody)
        recordPreviewRefetchBodyDiff(
            changed = changed,
            scopeKind = scopeKind,
            scopeId = scopeId,
            messageId = messageId,
        )
        return changed
    }

    fun recordDbAutoReset(
        appVersion: String,
        schemaVersion: Long,
        reason: String,
    ) {
        dbAutoReset.incrementAndGet()
        val (snapshotListeners, logger) = synchronized(listenerLock) { listeners.toList() to diagnosticsLogger }
        logger?.invoke(
            "metric=$METRIC_DB_AUTO_RESET_COUNT appVersion=$appVersion " +
                "schemaVersion=$schemaVersion reason=$reason",
        )
        snapshotListeners.forEach { listener ->
            runCatching { listener.onDbAutoReset(appVersion, schemaVersion, reason) }
        }
    }

    fun resetForTests() {
        previewRefetchChanged.value = 0L
        previewRefetchUnchanged.value = 0L
        dbAutoReset.value = 0L
        synchronized(listenerLock) {
            listeners.clear()
            diagnosticsLogger = null
        }
    }
}
