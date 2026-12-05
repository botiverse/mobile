package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.InboxItem
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.messagesync.core.InboxPreviewExtractInput
import build.raft.messagesync.core.MessageFactCompleteness as CoreMessageFactCompleteness
import build.raft.messagesync.core.MessagePreviewSource as CoreMessagePreviewSource
import build.raft.messagesync.core.MessageSyncPreviewRecord
import build.raft.messagesync.core.MessageVersionMergeDecision as CoreMessageVersionMergeDecision
import build.raft.messagesync.core.MessageVersionSnapshot as CoreMessageVersionSnapshot
import build.raft.messagesync.core.ReplyPreviewExtractInput
import build.raft.messagesync.core.ScopedPreviewWriteCandidate
import build.raft.messagesync.core.ThreadIdEvolutionOutcome as CoreThreadIdEvolutionOutcome
import build.raft.messagesync.core.compareCanonicalBodyRevision as coreCompareCanonicalBodyRevision
import build.raft.messagesync.core.doesPreviewTextDifferFromCanonical as coreDoesPreviewTextDifferFromCanonical
import build.raft.messagesync.core.evaluateThreadIdNonBodyEvolution as coreEvaluateThreadIdNonBodyEvolution
import build.raft.messagesync.core.evaluateVersionFirstMerge as coreEvaluateVersionFirstMerge
import build.raft.messagesync.core.extractInboxPreviewCandidates
import build.raft.messagesync.core.normalizeMessagePreviewText as coreNormalizeMessagePreviewText
import build.raft.messagesync.core.stripPreviewEllipsis as coreStripPreviewEllipsis
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Forwarding aliases into pure-common `:message-sync-core` (RFC v9). */
typealias MessageFactCompleteness = CoreMessageFactCompleteness
typealias MessagePreviewSource = CoreMessagePreviewSource
typealias MessageVersionSnapshot = CoreMessageVersionSnapshot
typealias MessageVersionMergeDecision = CoreMessageVersionMergeDecision
typealias ThreadIdEvolutionOutcome = CoreThreadIdEvolutionOutcome

fun compareCanonicalBodyRevision(a: String, b: String): Int =
    coreCompareCanonicalBodyRevision(a, b)

fun normalizeMessagePreviewText(text: String): String =
    coreNormalizeMessagePreviewText(text)

fun stripPreviewEllipsis(normalizedPreview: String): String =
    coreStripPreviewEllipsis(normalizedPreview)

fun doesPreviewTextDifferFromCanonical(
    storedContent: String,
    previewContent: String,
    truncated: Boolean,
): Boolean = coreDoesPreviewTextDifferFromCanonical(storedContent, previewContent, truncated)

fun evaluateVersionFirstMerge(
    stored: MessageVersionSnapshot?,
    incoming: MessageVersionSnapshot,
): MessageVersionMergeDecision = coreEvaluateVersionFirstMerge(stored, incoming)

fun evaluateThreadIdNonBodyEvolution(
    storedThreadId: String?,
    incomingThreadId: String?,
): ThreadIdEvolutionOutcome = coreEvaluateThreadIdNonBodyEvolution(storedThreadId, incomingThreadId)

/** Isolated message preview record stored in `messagePreviewEntity` (mirrors [MessageSyncPreviewRecord]). */
@RaftCoreInternalApi typealias MessagePreviewRecord = MessageSyncPreviewRecord

/** One preview write candidate targeted at a specific `(scopeKind, scopeId)` within a partition. */
@RaftCoreInternalApi typealias ScopedMessagePreviewCandidate = ScopedPreviewWriteCandidate

/**
 * Extracts message preview write candidates from an [InboxItem] via `:message-sync-core`'s
 * [extractInboxPreviewCandidates], strictly enforcing the `botiverse/slock#18192` message-ID-to-revision
 * binding invariants.
 */
@RaftCoreInternalApi fun extractInboxItemMessagePreviews(
    item: InboxItem,
    writtenAtMs: Long,
): List<ScopedMessagePreviewCandidate> {
    val parentScopeKind =
        item.parentChannelType?.trim()?.takeIf { it in CANONICAL_MESSAGE_V2_REPLY_PARENT_SCOPE_KINDS }
            ?: when (item.parentChannelKind) {
                ConversationKind.DirectMessage -> "dm"
                ConversationKind.Joint -> "joint"
                ConversationKind.Channel -> "channel"
                else -> null
            }
    val channelScopeKind =
        item.channelType?.trim()?.takeIf { it in CANONICAL_MESSAGE_V2_REPLY_PARENT_SCOPE_KINDS }
            ?: if (item.kind == InboxItemKind.DirectMessage) "dm" else "channel"
    return extractInboxPreviewCandidates(
        input = InboxPreviewExtractInput(
            isThreadRow = item.kind == InboxItemKind.Thread,
            isChannelOrDmRow = item.kind == InboxItemKind.Channel || item.kind == InboxItemKind.DirectMessage,
            isTaskConversation = item.taskConversation != null,
            channelId = item.channelId.value,
            channelScopeKind = channelScopeKind,
            threadChannelId = item.threadChannelId?.value,
            parentChannelId = item.parentChannelId?.value,
            parentScopeKind = parentScopeKind,
            parentMessageId = item.parentMessageId?.value,
            parentMessagePreview = item.parentMessagePreview,
            parentMessageBodyRevision = item.parentMessageBodyRevision,
            parentMessageSenderId = item.parentMessageSenderId,
            parentMessageSenderType = item.parentMessageSenderKind?.toPreviewSenderTypeWireValue(),
            parentMessageCreatedAt = item.parentMessageCreatedAt,
            parentRetracted = item.parentRetracted,
            hiddenForMe = item.hiddenForMe,
            lastMessageId = item.lastMessageId?.value,
            lastMessagePreview = item.lastMessagePreview,
            lastMessageBodyRevision = item.lastMessageBodyRevision,
            lastMessageSenderId = item.lastMessageSenderId,
            lastMessageSenderName = item.lastMessageSenderName,
            lastMessageSenderType = item.lastMessageSenderKind?.toPreviewSenderTypeWireValue(),
            lastMessageAt = item.lastMessageAt,
            latestActivityMessageId = item.latestActivityMessageId?.value,
            latestActivityPreview = item.latestActivityPreview,
            latestActivityBodyRevision = item.latestActivityBodyRevision,
            latestActivitySenderId = item.latestActivitySenderId,
            latestActivitySenderName = item.latestActivitySenderName,
            latestActivitySenderType = item.latestActivitySenderKind?.toPreviewSenderTypeWireValue(),
            latestActivityAt = item.latestActivityAt,
            latestRetracted = item.latestRetracted,
            latestHiddenForMe = item.latestHiddenForMe,
            latestReplies = item.latestReplies.map { reply ->
                ReplyPreviewExtractInput(
                    messageId = reply.messageId,
                    content = reply.content,
                    senderId = reply.senderId,
                    senderName = reply.senderDisplayName ?: reply.senderName,
                    senderType = reply.senderType,
                    createdAt = reply.createdAt,
                    updatedAt = reply.updatedAt,
                    bodyRevision = reply.bodyRevision,
                    truncated = reply.truncated == true,
                    attachmentCount = reply.attachmentCount ?: 0,
                )
            },
        ),
        writtenAtMs = writtenAtMs,
    )
}

private fun MemberKind.toPreviewSenderTypeWireValue(): String =
    when (this) {
        MemberKind.Human -> "user"
        MemberKind.Agent -> "agent"
        MemberKind.System -> "system"
        MemberKind.External -> "external"
    }

/**
 * Telemetry counters & diagnostic hook for RFC v9 Phase 1 metrics:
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
