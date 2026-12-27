package build.raft.app

import build.raft.app.transfer.RaftTransferProgress
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.MviDispatchReceipt
import build.raft.app.data.MviPersistSlice
import build.raft.app.data.MviPersistSliceTransitionSnapshot
import build.raft.app.data.MviStoreRuntime
import build.raft.app.data.RaftMessageDeliveryWarning
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.ThreadSendMessageMention
import build.raft.app.model.InboxItemKind
import build.raft.app.model.TaskSummary
import build.raft.app.normalized
import build.raft.app.reduce
import build.raft.app.shell.normalized
import build.raft.app.thread.ThreadComposerOwnedTemporarySources
import build.raft.app.thread.appendThreadQuoteToComposer
import build.raft.app.thread.dispatch
import build.raft.app.thread.key
import build.raft.app.thread.reduce
import build.raft.designsystem.focus.RaftFocusRequestSource
import build.raft.designsystem.focus.RaftFocusTicket
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.ReentrantLock
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock
import kotlin.time.TimeSource

internal data class SharedThreadComposerDraftState(
    val instanceId: String = "",
    val draftKey: String? = null,
    val serverId: String? = null,
    val seedText: String = "",
    val seedAsTask: Boolean = false,
    /** Session-only image policy; deliberately excluded from persisted drafts. */
    val originalImage: Boolean = false,
    val syncNonce: Int = 0,
    val editorCommandNonce: Int = 0,
    val editorCommand: ThreadComposerEditorCommand? = null,
    val persistBoundaryNonce: Int = 0,
    val focusRequestNonce: Int = 0,
    /**
     * Source, keyboard policy, and optional deferred ticket behind [focusRequestNonce].
     * A send only keeps an open keyboard (artin 11-02); deferred async completions carry a
     * coordinator ticket and focus without raising the IME.
     */
    val focusRequestMeta: ThreadComposerFocusRequestMeta = ThreadComposerFocusRequestMeta(),
    val sending: Boolean = false,
    val failureLabel: String? = null,
    val removedAttachmentIds: Set<String> = emptySet(),
    val uploadedAttachments: List<SharedThreadComposerAttachment> = emptyList(),
    /**
     * Process-local ownership witnesses for local attachment rows.  These are deliberately
     * state-only (never persisted): a generation is minted every time a local row is admitted,
     * so a remove -> re-add of the same id cannot be mistaken for the old upload attempt.
     */
    val nextAttachmentAdmissionGeneration: Long = 0L,
    val attachmentAdmissionsByLocalId: Map<String, SharedThreadComposerAttachmentAdmission> = emptyMap(),
    val externalShareSources: List<SharedThreadComposerExternalShareSource> = emptyList(),
    /**
     * Structured `mentions` picked from the @ suggestions or added by "Mention" on a message
     * (`type: user | agent | external`, with the actor's id), kept only while their `@handle` is
     * still in [seedText]; sent and journaled as recorded.
     */
    val structuredMentions: List<ThreadSendMessageMention> = emptyList(),
    val pendingMentionActions: List<RaftPendingMentionActionItem> = emptyList(),
    /**
     * The last send's `unresolvedMentionHandles` (`@handle` tokens that notified nobody), shown as
     * web MessageInput's "Not notified" banner until dismissed, the next send or a composer switch.
     */
    val unresolvedMentionHandles: List<String> = emptyList(),
    /**
     * The last send's `deliveryWarnings` (DM agent stopped / stuck / busy on a long-running tool),
     * shown above the DM composer until dismissed, the next send or a composer switch (slock #19639).
     */
    val deliveryWarnings: List<RaftMessageDeliveryWarning> = emptyList(),
    val mentionActionNoticeTitle: String? = null,
    val mentionActionNotice: String? = null,
    val mentionActionStates: Map<String, String> = emptyMap(),
    val removingMentionActionIds: Set<String> = emptySet(),
    val executingMentionActionIds: Set<String> = emptySet(),
    val executingMentionActionStates: Map<String, String> = emptyMap(),
    /**
     * Session-only: the persist slice's account epoch this composer was started under.  A
     * composer started for one signed-in account never writes its text after that account
     * signed out or another one signed in (see [SharedThreadComposerDraftPersistSlice]).
     */
    val accountEpoch: Long = 0L
) {
    /** Compatibility getter: whether the active focus request explicitly raises the IME. */
    val focusRequestShowsKeyboard: Boolean
        get() = focusRequestMeta.showsKeyboard
}

/**
 * Exact identity of one local attachment admission.  The local id alone is not an ownership
 * boundary: picker retries and editor replacements can reuse it while changing the underlying
 * file.  Bind the monotonic generation to the platform handle, source, and exact replacement
 * slot so a stale or wrong-row result cannot publish into a successor row.
 */
internal data class SharedThreadComposerAttachmentAdmission(
    val localAttachmentId: String,
    val generation: Long,
    val fileRef: String?,
    val source: String?,
    /** Exact local placeholder or pre-existing remote row targeted by this upload. */
    val replacementAttachmentId: String = ""
)

internal data class SharedThreadComposerPersistedDraft(
    val text: String = "",
    val asTask: Boolean = false,
    val uploadedAttachments: List<SharedThreadComposerAttachment> = emptyList(),
    val externalShareSources: List<SharedThreadComposerExternalShareSource> = emptyList(),
    val structuredMentions: List<ThreadSendMessageMention> = emptyList(),
)

@Serializable
internal data class SharedThreadComposerExternalShareSource(
    val token: String,
    val accountId: String,
    val serverId: String
)

internal data class SharedThreadComposerDraftRecord(
    val key: String,
    val sendChannelId: String,
    val parentMessageId: String? = null,
    val mentionChannelId: String? = null,
    val jointChannelId: String? = null
) {
    val isRootComposer: Boolean
        get() = parentMessageId.isNullOrBlank()

    fun matchesRootConversation(conversationId: String, jointChannelId: String? = null): Boolean =
        isRootComposer && (
            sendChannelId == conversationId ||
                (!jointChannelId.isNullOrBlank() && this.jointChannelId == jointChannelId)
        )

    fun matchesReplyThread(parentMessageId: String): Boolean =
        !isRootComposer && this.parentMessageId == parentMessageId

    fun matchesSharedDraftIdentity(other: SharedThreadComposerDraftRecord): Boolean {
        if (isRootComposer != other.isRootComposer) return false
        val joint = jointChannelId?.takeIf { it.isNotBlank() }
        val otherJoint = other.jointChannelId?.takeIf { it.isNotBlank() }
        if (isRootComposer) {
            return sendChannelId == other.sendChannelId || (joint != null && joint == otherJoint)
        }
        val parent = parentMessageId?.takeIf { it.isNotBlank() }
        val otherParent = other.parentMessageId?.takeIf { it.isNotBlank() }
        if (parent == null || parent != otherParent) return false
        val mention = mentionChannelId?.takeIf { it.isNotBlank() }
        val otherMention = other.mentionChannelId?.takeIf { it.isNotBlank() }
        return (mention != null && mention == otherMention) || (joint != null && joint == otherJoint)
    }

    fun matchesReplyThreadIdentity(other: SharedThreadComposerDraftRecord): Boolean =
        !isRootComposer && !other.isRootComposer && matchesSharedDraftIdentity(other)
}

/** One active draft as the Drafts list reads it: where it was typed, its text and its last edit. */
internal data class SharedThreadComposerDraftListing(
    val record: SharedThreadComposerDraftRecord,
    val text: String,
    /** Null for a draft saved before edit times were kept. */
    val editedAtEpochMillis: Long?,
    /** Server on which this draft was saved; null for legacy drafts saved before server metadata was kept. */
    val serverId: String? = null,
)

/** Exact key/value image used to undo a multi-key draft transition. */
internal data class SharedThreadComposerDraftStorageSnapshot(
    val values: Map<String, String?>
)

/** Post-write image used to make a non-transactional rollback compare-and-swap safe. */
private data class SharedThreadComposerDraftNonTransactionalMutation(
    val before: SharedThreadComposerDraftStorageSnapshot,
    val after: SharedThreadComposerDraftStorageSnapshot,
    val key: String
)

internal class SharedThreadComposerDraftPersistenceTransaction(
    internal val owner: SharedThreadComposerDraftPersistence,
    val durable: SharedThreadComposerDraftStorageSnapshot
) : MviPersistSliceTransitionSnapshot {
    /**
     * A transition can replace a row more than once (for example a fallback migration followed
     * by a send reset).  Keep one retirement bucket per draft key so finalize cannot invoke the
     * native seam repeatedly for the same path.  The public image is sorted below; persistence
     * callbacks therefore observe deterministic key/ref ordering regardless of reducer order.
     */
    private val deferredRetirementsByKey = mutableMapOf<String, MutableSet<String>>()
    private val potentiallyMissingRefs = linkedSetOf<String>()
    private var prepared = false
    /**
     * Irreversible-finalization fence.  This is distinct from [finalized]: a finalizer can move
     * one or more native files and then throw, so a failed finalizer is still an unknown outcome
     * and must never make a later rollback restore the old file references.
     */
    private var finalizeAttempted = false
    private var finalized = false
    private var completed = false
    private var rolledBack = false

    fun deferRetirement(key: String, refs: Set<String>) {
        val normalizedKey = key.trim()
        val normalizedRefs = refs.map(String::trim).filter(String::isNotBlank)
        if (normalizedKey.isBlank() || normalizedRefs.isEmpty()) return
        deferredRetirementsByKey.getOrPut(normalizedKey) { linkedSetOf() } += normalizedRefs
    }

    fun deferredRetirements(): List<Pair<String, Set<String>>> =
        deferredRetirementsByKey
            .entries
            .sortedBy { (key, _) -> key }
            // `toSortedSet` is JVM-only in this project's common source set.  Keep the
            // deterministic ordering without relying on the platform collection extension.
            .map { (key, refs) -> key to refs.toList().sorted().toSet() }

    internal fun recordPotentiallyMissingRefs(refs: Set<String>) {
        potentiallyMissingRefs += refs
    }

    internal fun potentiallyMissingRefs(): Set<String> = potentiallyMissingRefs.toSet()

    /** Whether the irreversible finalization boundary has been entered. */
    internal fun isFinalizeAttempted(): Boolean = finalizeAttempted

    /**
     * Every ref planned for retirement by this transaction.  Once finalization is attempted we
     * conservatively treat the whole planned set as potentially missing, even if the native seam
     * failed before it could return a per-ref receipt.
     */
    internal fun deferredRetirementRefs(): Set<String> =
        deferredRetirementsByKey.values
            .flatMap { refs -> refs.asSequence() }
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()

    internal fun isPrepared(): Boolean = prepared

    internal fun isFinalized(): Boolean = finalized

    internal fun save(
        key: String,
        text: String,
        asTask: Boolean,
        uploadedAttachments: List<SharedThreadComposerAttachment>,
        externalShareSources: List<SharedThreadComposerExternalShareSource>,
        structuredMentions: List<ThreadSendMessageMention>? = null,
        preserveEditedAt: Boolean = false,
        preservedEditedAtEpochMillis: Long? = null,
        serverId: String? = null,
    ): Set<String> = owner.saveInTransaction(
        transaction = this,
        key = key,
        text = text,
        asTask = asTask,
        uploadedAttachments = uploadedAttachments,
        externalShareSources = externalShareSources,
        structuredMentions = structuredMentions,
        preserveEditedAt = preserveEditedAt,
        preservedEditedAtEpochMillis = preservedEditedAtEpochMillis,
        serverId = serverId,
    )

    internal fun clear(key: String): Set<String> = owner.clearInTransaction(this, key)

    internal fun stageExternalShare(
        key: String,
        text: String,
        attachments: List<SharedThreadComposerAttachment>,
        source: SharedThreadComposerExternalShareSource
    ): ExternalShareComposerDraftStageResult =
        owner.stageExternalShareInTransaction(this, key, text, attachments, source)

    override fun commit() {
        if (completed || rolledBack || prepared) return
        owner.commitTransition(this)
        prepared = true
    }

    override fun finalize() {
        if (completed || rolledBack || finalized) return
        check(prepared) { "thread composer draft persistence must be prepared before finalize" }
        check(finalizeAttempted) {
            "thread composer draft persistence must mark finalize attempted before finalize"
        }
        owner.finalizeTransition(this)
        finalized = true
    }

    override fun markFinalizeAttempted() {
        if (completed || rolledBack || finalized || finalizeAttempted) return
        check(prepared) { "thread composer draft persistence must be prepared before finalize" }
        // Set the fence before invoking any owner/native code.  If a subsequent finalizer throws,
        // a caller which tries to compensate manually still receives fail-closed rollback.
        finalizeAttempted = true
    }

    override fun complete() {
        if (completed || rolledBack) return
        check(finalized) { "thread composer draft persistence must be finalized before complete" }
        completed = true
    }

    /**
     * Gate release is intentionally separate from [complete].  The runtime may have already
     * completed a sibling snapshot when another completion reports an error; releasing here is
     * therefore idempotent and must never attempt to roll back this transaction.
     */
    override fun release() {
        owner.releaseTransition(this)
    }

    override fun rollback() {
        if (rolledBack || completed) return
        try {
            owner.rollbackTransition(this)
        } finally {
            // Even when restoring a broken storage backend fails, the shared registry gate must
            // not remain held forever. The owner clears it in its own finally block; this flag
            // prevents repeated rollback attempts from masking the primary transition error.
            rolledBack = true
        }
    }
}

internal sealed interface ExternalShareComposerDraftStageResult {
    data object Staged : ExternalShareComposerDraftStageResult
    data class Rejected(val code: String) : ExternalShareComposerDraftStageResult
}

internal class SharedThreadComposerDraftPersistenceFailure(
    val operation: String,
    val key: String,
    val code: String,
    val affectedFileRefs: Set<String> = emptySet(),
    cause: Throwable? = null
) : IllegalStateException(
    "thread_composer_draft_${operation}_failed key=$key code=$code",
    cause
)

internal data class SharedThreadComposerDraftProjection(
    private val rootConversationIds: Set<String> = emptySet(),
    private val rootJointChannelIds: Set<String> = emptySet(),
    private val replyParentMessageIds: Set<String> = emptySet()
) {
    fun hasRootDraft(conversationId: String, jointChannelId: String? = null): Boolean =
        conversationId in rootConversationIds ||
            jointChannelId?.takeIf { it.isNotBlank() } in rootJointChannelIds

    fun hasReplyDraft(parentMessageId: String?): Boolean =
        parentMessageId?.takeIf { it.isNotBlank() } in replyParentMessageIds

    fun hasDraftForInboxItem(item: InboxItem, jointChannelId: String? = null): Boolean =
        when (item.kind) {
            InboxItemKind.Thread -> hasReplyDraft(item.parentMessageId?.value)
            InboxItemKind.Channel,
            InboxItemKind.DirectMessage,
            InboxItemKind.MentionAction,
            InboxItemKind.System -> hasRootDraft(item.channelId.value, jointChannelId)
            InboxItemKind.Object -> false
        }

    fun hasDraftForTask(task: TaskSummary): Boolean =
        hasReplyDraft(task.parentMessageId?.value)
            || hasReplyDraft(task.messageId?.value)

    companion object {
        val Empty = SharedThreadComposerDraftProjection()
    }
}

internal fun Set<SharedThreadComposerDraftRecord>.toSharedThreadComposerDraftProjection(
    conversationDirectory: SharedConversationDirectoryState? = null
): SharedThreadComposerDraftProjection {
    val rootJointIds =
        mapNotNull { record ->
            record.jointChannelId?.takeIf { record.isRootComposer && it.isNotBlank() }
        }.toSet()
    val directRootIds =
        mapNotNull { record ->
            record.sendChannelId.takeIf { record.isRootComposer }
        }.toSet()
    val directoryJointRootIds =
        if (conversationDirectory == null || rootJointIds.isEmpty()) {
            emptySet()
        } else {
            conversationDirectory.projectionsByCanonicalId.values
                .mapNotNull { projection ->
                    projection.canonicalChannelId.takeIf {
                        projection.jointChannelId?.takeIf { id -> id.isNotBlank() } in rootJointIds
                    }
                }
                .toSet()
        }
    return SharedThreadComposerDraftProjection(
        rootConversationIds = directRootIds + directoryJointRootIds,
        rootJointChannelIds = rootJointIds,
        replyParentMessageIds = mapNotNull { record ->
            record.parentMessageId?.takeIf { !record.isRootComposer && it.isNotBlank() }
        }.toSet()
    )
}

internal fun InboxItem.withComposerDraftProjection(
    draftProjection: SharedThreadComposerDraftProjection,
    jointChannelId: String? = null
): InboxItem =
    copy(hasDraft = draftProjection.hasDraftForInboxItem(this, jointChannelId))

internal fun InboxSnapshot.withComposerDraftProjection(
    draftProjection: SharedThreadComposerDraftProjection,
    jointChannelIdForChannel: (String) -> String? = { null }
): InboxSnapshot =
    copy(items = items.map { item -> item.withComposerDraftProjection(draftProjection, jointChannelIdForChannel(item.channelId.value)) })

/**
 * A preference store is the synchronization domain for composer drafts.  A page can construct
 * more than one persistence facade around the same app-scope store (for example Home and Thread,
 * or two remounted surfaces), so an instance-local lock is not sufficient for the active-key
 * index and attachment rows.  Match stores by object identity: wrappers are deliberately not
 * treated as equivalent merely because they expose the same interface.
 *
 * The registry is process-lived just like the app-scope preference store.  Keeping the lock after
 * a facade is released is intentional: dropping it would permit an ABA where a waiter still owns
 * the old lock while a later facade obtains a fresh lock for the same store.
 */
private class SharedThreadComposerDraftStoreLockEntry(
    val store: SharedPreferenceStore,
    val lock: ReentrantLock
) {
    /**
     * A transition is a store-wide gate, not a facade-local detail.  Home and Thread can wrap
     * the same preference store with different persistence facades; keeping the active owner in
     * this entry prevents one facade from silently joining (or clobbering) another facade's
     * rollback image.
     */
    var activeTransition: SharedThreadComposerDraftPersistenceTransaction? = null
    var activeOwner: SharedThreadComposerDraftPersistence? = null

    /**
     * Held by an MVI runtime for a whole reducer transition (begin → release) on this store.
     * Every composer draft view model shares one slice, but each has its own runtime; without a
     * shared admission lock, a transition on a background thread (for example the send
     * completion's CompleteSend) made a keystroke's Change on the main thread fail with
     * `transition_conflict`, which crashed the app (iOS crash c2d27ebd).  Re-entrant, so a
     * same-thread nested transition still reaches the fail-closed conflict check.
     */
    val transitionAdmissionLock: ReentrantLock = reentrantLock()

    /**
     * Refs reserved for a native retirement whose callback is executing outside [lock].  A
     * concurrent draft write must not re-introduce one of these paths while the callback is in
     * flight; otherwise the callback could delete bytes which the new draft just claimed.
     */
    val retiringRefs: MutableSet<String> = linkedSetOf()
}

private object SharedThreadComposerDraftStoreLockRegistry {

    private val registryLock = SynchronizedObject()
    private val entries = mutableListOf<SharedThreadComposerDraftStoreLockEntry>()

    fun entryFor(store: SharedPreferenceStore): SharedThreadComposerDraftStoreLockEntry =
        synchronized(registryLock) {
            entries.firstOrNull { entry -> entry.store === store }
                ?: SharedThreadComposerDraftStoreLockEntry(
                    store = store,
                    lock = reentrantLock()
                ).also { entry -> entries += entry }
        }
}

internal class SharedThreadComposerDraftPersistence(
    private val store: SharedPreferenceStore,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
    /**
     * Retire only cache-owned temporary refs which leave the durable draft.  The callback is
     * deliberately injected at the host/provider seam so this persistence class never guesses
     * how a platform deletes a file.  This legacy Unit callback remains available to focused
     * tests and source-compatible callers; production uses [temporaryFileRetirement] below.
     */
    private val retireTemporaryFileRefs: ((String, Set<String>) -> Unit)? = null,
    /**
     * Typed synchronous retirement seam.  The default registry path is fail-closed when no
     * platform handler is installed; it never silently treats a missing handler as success.
     */
    private val temporaryFileRetirement: ThreadComposerTemporaryFileRetirementHandler =
        ThreadComposerTemporaryFileRetirementHandler { sessionId, refs ->
            ThreadComposerTemporaryFileRetirement.retire(sessionId, refs)
        },
    /** Test seam for the write→retirement race; production leaves it null. */
    private val beforeTemporaryFileRefsRetirementFence: (() -> Unit)? = null,
    /**
     * Temporary files a message being sent owns (dm:@artin:#210): the draft that sent them never
     * retires them; the pending send does, once it is done with them.
     */
    private val pendingSendFileClaims: build.raft.app.thread.ThreadPendingSendFileClaimRegistry =
        build.raft.app.thread.ThreadPendingSendFileClaims.registry,
    /** When a draft's text was last edited ([EditedAtSuffix]); tests pass a fixed clock. */
    private val nowEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    /** Shared with every facade which wraps the same [store]. */
    private val lockEntry = SharedThreadComposerDraftStoreLockRegistry.entryFor(store)
    private val lock = lockEntry.lock

    /** Store-wide; see [SharedThreadComposerDraftStoreLockEntry.transitionAdmissionLock]. */
    internal val transitionAdmissionLock: ReentrantLock
        get() = lockEntry.transitionAdmissionLock

    /**
     * Capture every durable row which a draft transition can touch.  The active-key index is
     * always included, and active rows are included even when the caller only names a new key;
     * this closes the fallback/clear multi-key window on rollback.
     */
    internal fun beginTransition(
        extraKeys: Iterable<String>
    ): SharedThreadComposerDraftPersistenceTransaction {
        val requestedKeys = extraKeys.toList()
        return lock.withLock {
        val active = lockEntry.activeTransition
        if (active != null) {
            throw transitionConflict(
                key = requestedKeys.firstOrNull()?.trim().orEmpty().ifBlank { "<multiple>" },
                activeOwner = lockEntry.activeOwner
            )
        }
        SharedThreadComposerDraftPersistenceTransaction(
            owner = this,
            durable = captureTransitionSnapshotUnlocked(requestedKeys)
        ).also {
            lockEntry.activeTransition = it
            lockEntry.activeOwner = this
        }
        }
    }

    /** Restore a captured durable image under the same process-wide store lock. */
    internal fun restoreTransitionSnapshot(
        snapshot: SharedThreadComposerDraftStorageSnapshot,
        missingRefs: Set<String> = emptySet()
    ) {
        lock.withLock {
            val image =
                if (missingRefs.isEmpty()) snapshot
                else sanitizeSnapshotForMissingRefs(snapshot, missingRefs)
            var firstFailure: Throwable? = null
            image.values.forEach { (key, value) ->
                try {
                    store.putString(key, value)
                } catch (error: Throwable) {
                    if (firstFailure == null) firstFailure = error
                }
            }
            firstFailure?.let { throw it }
        }
    }

    internal fun commitTransition(transaction: SharedThreadComposerDraftPersistenceTransaction) {
        lock.withLock {
            checkOwnsTransitionLocked(transaction)
            // Commit is deliberately only the reversible prepare phase.  Temporary files are
            // quarantined in [finalizeTransition], after every persistence slice has prepared.
            safeDiagnostics(
                "thread_composer_draft_transition_prepared keys=${transaction.deferredRetirements().size}"
            )
        }
    }

    internal fun finalizeTransition(transaction: SharedThreadComposerDraftPersistenceTransaction) {
        val deferred = lock.withLock {
            checkOwnsTransitionLocked(transaction)
            transaction.deferredRetirements().toList()
        }
        // Native retirement deliberately runs outside the preference lock.  The transaction gate
        // remains active while this method is in flight, and each ref is marked in
        // [lockEntry.retiringRefs] before the lock is released, so another facade cannot reclaim
        // the path during the check -> callback window.
        deferred.forEach { (key, refs) ->
            retireTemporaryFileRefsSafely(key, refs, transaction)
        }
        safeDiagnostics("thread_composer_draft_transition_finalized keys=${deferred.size}")
    }

    /**
     * Release the store-wide transaction gate after a committed MVI transition.  This method is
     * deliberately idempotent and fail-safe: if this transaction has already released the gate,
     * or a later owner has acquired it, do nothing rather than throwing from post-commit cleanup.
     */
    internal fun releaseTransition(transaction: SharedThreadComposerDraftPersistenceTransaction) {
        lock.withLock {
            if (lockEntry.activeTransition === transaction && lockEntry.activeOwner === this) {
                clearActiveTransitionLocked(transaction)
                safeDiagnostics("thread_composer_draft_transition_completed")
            }
        }
    }

    internal fun rollbackTransition(transaction: SharedThreadComposerDraftPersistenceTransaction) {
        lock.withLock {
            if (lockEntry.activeTransition !== transaction) return
            try {
                // A finalizer may have crossed the native seam and failed before reporting which
                // paths it moved.  Once the marker is set, include the complete deferred plan in
                // the missing-ref set as a conservative union with the per-ref reservations;
                // restoring any of those fileRefs could otherwise publish a dangling path.
                val potentiallyMissing =
                    buildSet {
                        addAll(transaction.potentiallyMissingRefs())
                        if (transaction.isFinalizeAttempted()) {
                            addAll(transaction.deferredRetirementRefs())
                        }
                    }
                val snapshot =
                    if (potentiallyMissing.isEmpty()) {
                        transaction.durable
                    } else {
                        sanitizeSnapshotForMissingRefs(
                            snapshot = transaction.durable,
                            missingRefs = potentiallyMissing
                        )
                    }
                restoreTransitionSnapshotUnlocked(snapshot)
            } finally {
                // A broken preference backend must not strand the process-wide gate.  The
                // rollback error is propagated to MviStoreRuntime as suppressed evidence.
                clearActiveTransitionLocked(transaction)
            }
        }
    }

    /**
     * If a native retirement moved (or may have moved) a path before a later transition step
     * failed, restoring the old attachment JSON would create a durable row pointing at a vacant
     * pathname.  Repair the captured image instead: preserve text/task/share fields, remove every
     * affected attachment, and drop active-index entries which no longer contain any draft data.
     */
    private fun sanitizeSnapshotForMissingRefs(
        snapshot: SharedThreadComposerDraftStorageSnapshot,
        missingRefs: Set<String>
    ): SharedThreadComposerDraftStorageSnapshot {
        if (missingRefs.isEmpty()) return snapshot
        val values = snapshot.values.toMutableMap()
        val attachmentKeys =
            values.keys.filter { storageKey ->
                storageKey.startsWith(DraftStoragePrefix) && storageKey.endsWith(AttachmentsSuffix)
            }
        val affectedDraftKeys = linkedSetOf<String>()
        attachmentKeys.forEach { storageKey ->
            val draftKey = storageKey.removePrefix(DraftStoragePrefix).removeSuffix(AttachmentsSuffix)
            val encoded = values[storageKey]
            if (encoded == null) return@forEach
            val decoded =
                runCatching {
                    ComposerDraftJson.decodeFromString<List<SharedThreadComposerAttachment>>(encoded)
                }.getOrNull()
            if (decoded == null) {
                // A malformed row is already unusable; keep the repair fail-closed and remove it.
                values[storageKey] = null
                affectedDraftKeys += draftKey
                return@forEach
            }
            val retained = decoded.filterNot { attachment ->
                attachment.fileRef?.trim()?.takeIf(String::isNotBlank) in missingRefs
            }
            if (retained.size != decoded.size) {
                values[storageKey] =
                    retained.takeIf { it.isNotEmpty() }
                        ?.let { ComposerDraftJson.encodeToString(it) }
                affectedDraftKeys += draftKey
            }
        }

        val activeIndex = values[ActiveIndexKey]
        if (activeIndex != null) {
            val retainedActiveKeys =
                activeIndex.lineSequence()
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .filter { draftKey ->
                        draftKey.toSharedThreadComposerDraftRecord() != null &&
                            hasDurableContentInSnapshot(values, draftKey)
                    }
                    .distinct()
                    .toList()
            values[ActiveIndexKey] = retainedActiveKeys
                .takeIf { it.isNotEmpty() }
                ?.joinToString(separator = "\n")
        }
        return SharedThreadComposerDraftStorageSnapshot(values = values)
    }

    /** A row is active only when it still contains at least one usable durable field. */
    private fun hasDurableContentInSnapshot(
        values: Map<String, String?>,
        draftKey: String
    ): Boolean {
        if (values[textKey(draftKey)]?.isNotBlank() == true) return true
        if (values[asTaskKey(draftKey)] == "true") return true
        val attachments =
            values[attachmentsKey(draftKey)]
                ?.let { encoded ->
                    runCatching {
                        ComposerDraftJson.decodeFromString<List<SharedThreadComposerAttachment>>(encoded)
                            .persistableThreadComposerDraftAttachments()
                    }.getOrNull()
                }
        if (!attachments.isNullOrEmpty()) return true
        val sources =
            values[sourcesKey(draftKey)]
                ?.let { encoded ->
                    runCatching {
                        ComposerDraftJson.decodeFromString<List<SharedThreadComposerExternalShareSource>>(encoded)
                            .validExternalShareComposerSources()
                    }.getOrNull()
                }
        return !sources.isNullOrEmpty()
    }

    private fun checkOwnsTransitionLocked(transaction: SharedThreadComposerDraftPersistenceTransaction) {
        check(lockEntry.activeTransition === transaction && lockEntry.activeOwner === this) {
            "thread composer draft persistence transition is not owned by this facade"
        }
    }

    private fun clearActiveTransitionLocked(transaction: SharedThreadComposerDraftPersistenceTransaction) {
        if (lockEntry.activeTransition === transaction) {
            lockEntry.activeTransition = null
            lockEntry.activeOwner = null
        }
    }

    private fun transitionConflict(
        key: String,
        activeOwner: SharedThreadComposerDraftPersistence?
    ): SharedThreadComposerDraftPersistenceFailure =
        SharedThreadComposerDraftPersistenceFailure(
            operation = "transition",
            key = key,
            code = "transition_conflict"
        ).also {
            safeDiagnostics(
                "thread_composer_draft_transition_conflict key=$key " +
                    "activeOwner=${activeOwner?.let { it.hashCode().toString(16) }.orEmpty()}"
            )
        }

    private fun safeDiagnostics(message: String) {
        runCatching { diagnosticsLogger?.invoke(message) }
    }

    private fun captureTransitionSnapshotUnlocked(
        extraKeys: Iterable<String>
    ): SharedThreadComposerDraftStorageSnapshot {
        val keys =
            (setOf(ActiveIndexKey) +
                activeKeys().flatMap(::storageKeysForDraft) +
                extraKeys.flatMap(::storageKeysForDraft))
                .toSet()
        return SharedThreadComposerDraftStorageSnapshot(
            values = keys.sorted().associateWith { key -> store.getString(key) }
        )
    }

    /** Capture a durable image while holding the process-wide preference-store lock. */
    private fun captureTransitionSnapshot(
        extraKeys: Iterable<String>
    ): SharedThreadComposerDraftStorageSnapshot = lock.withLock {
        captureTransitionSnapshotUnlocked(extraKeys)
    }

    private fun restoreTransitionSnapshotUnlocked(snapshot: SharedThreadComposerDraftStorageSnapshot) {
        var firstFailure: Throwable? = null
        snapshot.values.forEach { (key, value) ->
            try {
                store.putString(key, value)
            } catch (error: Throwable) {
                if (firstFailure == null) firstFailure = error
            }
        }
        firstFailure?.let { throw it }
    }

    internal fun storageKeysForDraft(key: String): Set<String> =
        setOf(
            textKey(key),
            asTaskKey(key),
            attachmentsKey(key),
            sourcesKey(key),
            mentionsKey(key),
            editedAtKey(key),
            serverIdKey(key),
        )

    fun read(key: String): SharedThreadComposerPersistedDraft? = lock.withLock {
        val text = store.getString(textKey(key)) ?: return@withLock null
        SharedThreadComposerPersistedDraft(
            text = text,
            asTask = store.getString(asTaskKey(key)) == "true",
            uploadedAttachments = readUploadedAttachments(key),
            externalShareSources = readExternalShareSources(key),
            structuredMentions = readStructuredMentions(key),
        )
    }

    fun readWithReplyFallback(key: String): Pair<String, SharedThreadComposerPersistedDraft>? = lock.withLock {
        readWithReplyFallbackUnlocked(key)
    }

    fun readEditedAtEpochMillis(key: String): Long? = lock.withLock {
        store.getString(editedAtKey(key))?.toLongOrNull()
    }

    fun readServerId(key: String): String? = lock.withLock {
        store.getString(serverIdKey(key))?.trim()?.takeIf { it.isNotBlank() }
    }

    fun matchingSiblingKeys(key: String): List<String> = lock.withLock {
        matchingSiblingKeysUnlocked(key)
    }

    private fun matchingSiblingRecordsUnlocked(
        key: String,
        currentRecord: SharedThreadComposerDraftRecord
    ): List<SharedThreadComposerDraftRecord> =
        activeKeys().mapNotNull { candidateKey ->
            if (candidateKey == key) return@mapNotNull null
            val record = candidateKey.toSharedThreadComposerDraftRecord() ?: return@mapNotNull null
            if (!record.matchesSharedDraftIdentity(currentRecord)) return@mapNotNull null
            record.takeIf { hasDurableContentUnlocked(candidateKey) }
        }

    private fun matchingSiblingKeysUnlocked(key: String): List<String> {
        val currentRecord = key.toSharedThreadComposerDraftRecord() ?: return emptyList()
        return matchingSiblingRecordsUnlocked(key, currentRecord)
            .map { record -> record.key }
            .sorted()
    }

    private fun readWithReplyFallbackUnlocked(key: String): Pair<String, SharedThreadComposerPersistedDraft>? {
        val directDraft = readUnlocked(key)
        val currentRecord = key.toSharedThreadComposerDraftRecord()
            ?: return directDraft?.let { key to it }
        val siblings = matchingSiblingRecordsUnlocked(key, currentRecord)
        if (siblings.isEmpty()) {
            return directDraft?.let { key to it }
        }
        val candidates =
            buildList {
                if (directDraft != null) {
                    add(key to store.getString(editedAtKey(key))?.toLongOrNull())
                }
                siblings.forEach { sibling ->
                    add(sibling.key to store.getString(editedAtKey(sibling.key))?.toLongOrNull())
                }
            }
        return candidates
            .sortedWith(
                compareByDescending<Pair<String, Long?>> { (_, editedAt) ->
                    editedAt ?: Long.MIN_VALUE
                }.thenBy { (candidateKey, _) ->
                    if (candidateKey == key) 0 else 1
                }.thenBy { (candidateKey, _) ->
                    candidateKey
                }
            )
            .mapNotNull { (candidateKey, _) ->
                val draft = if (candidateKey == key) directDraft else readUnlocked(candidateKey)
                draft?.let { candidateKey to it }
            }
            .firstOrNull()
    }

    fun save(
        key: String,
        text: String,
        asTask: Boolean,
        uploadedAttachments: List<SharedThreadComposerAttachment> = emptyList(),
        externalShareSources: List<SharedThreadComposerExternalShareSource> = emptyList(),
        /** Null keeps what is stored (a caller that does not own the mention list). */
        structuredMentions: List<ThreadSendMessageMention>? = null,
        /**
         * False for typed-text writes inside a burst (task #246): they skip the routine
         * `persist_save[d]` lines; the slice logs one summary line for the burst instead.
         */
        routineDiagnostics: Boolean = true,
        preserveEditedAt: Boolean = false,
        preservedEditedAtEpochMillis: Long? = null,
        /** Server on which this draft was typed; null preserves any already-stored serverId. */
        serverId: String? = null,
    ) {
        var durableSnapshot: SharedThreadComposerDraftStorageSnapshot? = null
        var mutation: SharedThreadComposerDraftNonTransactionalMutation? = null
        var refsToRetire = emptySet<String>()
        var transactionOwned = false
        try {
            lock.withLock {
                val transaction = lockEntry.activeTransition
                if (transaction != null) {
                    if (transaction.owner !== this) {
                        throw transitionConflict(key, lockEntry.activeOwner)
                    }
                    transaction.save(
                        key = key,
                        text = text,
                        asTask = asTask,
                        uploadedAttachments = uploadedAttachments,
                        externalShareSources = externalShareSources,
                        structuredMentions = structuredMentions,
                        preserveEditedAt = preserveEditedAt,
                        preservedEditedAtEpochMillis = preservedEditedAtEpochMillis,
                        serverId = serverId,
                    )
                    transactionOwned = true
                    return@withLock
                }

                // Snapshot and the complete row/index write are one critical section.  A
                // different facade may still write an unrelated key while the native retirement
                // callback below is blocked, but it can never slip a write between this snapshot
                // and the mutation and later be erased by rollback.
                durableSnapshot = captureTransitionSnapshotUnlocked(setOf(key))
                refsToRetire = saveUnlocked(
                    key = key,
                    text = text,
                    asTask = asTask,
                    uploadedAttachments = uploadedAttachments,
                    externalShareSources = externalShareSources,
                    structuredMentions = structuredMentions,
                    routineDiagnostics = routineDiagnostics,
                    preserveEditedAt = preserveEditedAt,
                    preservedEditedAtEpochMillis = preservedEditedAtEpochMillis,
                    serverId = serverId,
                )
                mutation =
                    SharedThreadComposerDraftNonTransactionalMutation(
                        before = requireNotNull(durableSnapshot),
                        after = captureTransitionSnapshotUnlocked(setOf(key)),
                        key = key
                    )
            }
            if (transactionOwned) return
            retireTemporaryFileRefsSafely(key, refsToRetire)
        } catch (error: Throwable) {
            // A transaction-owned save already has a slice-level undo image; only restore the
            // non-transactional path which captured its image above.
            mutation?.let { changed ->
                runCatching {
                    restoreNonTransactionalMutation(
                        mutation = changed,
                        missingRefs = (error as? SharedThreadComposerDraftPersistenceFailure)
                            ?.affectedFileRefs
                            .orEmpty()
                    )
                }
                    .onFailure { rollback -> error.addSuppressed(rollback) }
            }
            throw error
        }
    }

    internal fun saveInTransaction(
        transaction: SharedThreadComposerDraftPersistenceTransaction,
        key: String,
        text: String,
        asTask: Boolean,
        uploadedAttachments: List<SharedThreadComposerAttachment>,
        externalShareSources: List<SharedThreadComposerExternalShareSource>,
        structuredMentions: List<ThreadSendMessageMention>? = null,
        preserveEditedAt: Boolean = false,
        preservedEditedAtEpochMillis: Long? = null,
        serverId: String? = null,
    ): Set<String> = lock.withLock {
        checkOwnsTransitionLocked(transaction)
        saveUnlocked(
            key = key,
            text = text,
            asTask = asTask,
            uploadedAttachments = uploadedAttachments,
            externalShareSources = externalShareSources,
            structuredMentions = structuredMentions,
            preserveEditedAt = preserveEditedAt,
            preservedEditedAtEpochMillis = preservedEditedAtEpochMillis,
            serverId = serverId,
        ).also { refs -> transaction.deferRetirement(key, refs) }
    }

    internal fun clearInTransaction(
        transaction: SharedThreadComposerDraftPersistenceTransaction,
        key: String
    ): Set<String> = lock.withLock {
        checkOwnsTransitionLocked(transaction)
        clearUnlocked(key, previous = readUnlocked(key)).also { refs ->
            transaction.deferRetirement(key, refs)
        }
    }

    private fun saveUnlocked(
        key: String,
        text: String,
        asTask: Boolean,
        uploadedAttachments: List<SharedThreadComposerAttachment>,
        externalShareSources: List<SharedThreadComposerExternalShareSource>,
        structuredMentions: List<ThreadSendMessageMention>? = null,
        routineDiagnostics: Boolean = true,
        preserveEditedAt: Boolean = false,
        preservedEditedAtEpochMillis: Long? = null,
        serverId: String? = null,
    ): Set<String> {
        val previous = readUnlocked(key)
        val persistedMentions =
            (structuredMentions ?: previous?.structuredMentions.orEmpty()).visibleStructuredMentionsIn(text)
        val persistedAttachments = uploadedAttachments.persistableThreadComposerDraftAttachments()
        val persistedSources = externalShareSources.validExternalShareComposerSources()
        val persistedServerId =
            serverId?.trim()?.takeIf { it.isNotBlank() }
                ?: store.getString(serverIdKey(key))?.trim()?.takeIf { it.isNotBlank() }
        if (routineDiagnostics) safeDiagnostics(
            "thread_composer_draft_persist_save key=$key textLen=${text.length} " +
                "textBlank=${text.isBlank()} asTask=$asTask attachments=${persistedAttachments.size} " +
                "activeBefore=${activeKeys().sorted().joinToString(separator = ",")}"
        )
        if (text.isBlank() && !asTask && persistedAttachments.isEmpty() && persistedSources.isEmpty()) {
            return clearUnlocked(key, previous = previous)
        }
        val claimedWhileRetiring =
            persistedAttachments.claimedLocalFileRefs() intersect lockEntry.retiringRefs
        if (claimedWhileRetiring.isNotEmpty()) {
            throw SharedThreadComposerDraftPersistenceFailure(
                operation = "temporary_file_retirement",
                key = key,
                code = "temporary_file_retirement_in_progress",
                affectedFileRefs = claimedWhileRetiring
            )
        }
        val refsToRetire =
            temporaryRefsLeavingDraft(
                key = key,
                previous = previous?.uploadedAttachments.orEmpty(),
                next = persistedAttachments
            )
        val before = captureTransitionSnapshotUnlocked(setOf(key))
        try {
            store.putString(textKey(key), text)
            store.putString(asTaskKey(key), asTask.toString())
            store.putString(
                attachmentsKey(key),
                persistedAttachments
                    .takeIf { it.isNotEmpty() }
                    ?.let { attachments -> ComposerDraftJson.encodeToString(attachments) }
            )
            store.putString(
                sourcesKey(key),
                persistedSources.takeIf { it.isNotEmpty() }
                    ?.let { sources -> ComposerDraftJson.encodeToString(sources) }
            )
            store.putString(
                mentionsKey(key),
                persistedMentions.takeIf { it.isNotEmpty() }
                    ?.let { mentions -> ComposerDraftJson.encodeToString(mentions) }
            )
            // Drafts (drafts_section_v0): the text's last edit, beside the draft's other rows. A save
            // that leaves the text as it was (a flush, an attachment change) keeps the old time; a
            // draft saved before this row existed has none until its text changes.
            store.putString(
                editedAtKey(key),
                when {
                    preserveEditedAt -> preservedEditedAtEpochMillis?.toString()
                    previous != null && previous.text == text -> store.getString(editedAtKey(key))
                    else -> nowEpochMillis().toString()
                }
            )
            store.putString(serverIdKey(key), persistedServerId)
            addActiveKey(key)
        } catch (error: Throwable) {
            runCatching { restoreTransitionSnapshotUnlocked(before) }
                .onFailure { rollback -> error.addSuppressed(rollback) }
            throw SharedThreadComposerDraftPersistenceFailure(
                operation = "save",
                key = key,
                code = "storage_write_failed",
                cause = error
            )
        }
        if (routineDiagnostics) safeDiagnostics(
            "thread_composer_draft_persist_saved key=$key activeAfter=${activeKeys().sorted().joinToString(separator = ",")}"
        )
        return refsToRetire
    }

    /*
     * Keep the old implementation's shape in one place: all writes go through saveUnlocked so
     * callers can compute ownership changes while holding the same storage lock.  In particular,
     * a replacement must not retire a ref which is still referenced by a sibling row or another
     * draft key.
     */
    private fun temporaryRefsLeavingDraft(
        key: String,
        previous: List<SharedThreadComposerAttachment>,
        next: List<SharedThreadComposerAttachment>
    ): Set<String> {
        val candidates = previous.temporaryFileRefs() - next.temporaryFileRefs()
        if (candidates.isEmpty()) return emptySet()
        val referencedElsewhere =
            activeKeys()
                .filterNot { activeKey -> activeKey == key }
                .flatMap { activeKey -> readUnlocked(activeKey)?.uploadedAttachments.orEmpty() }
                .temporaryFileRefs()
        return candidates - referencedElsewhere
    }

    private fun retireTemporaryFileRefsSafely(
        key: String,
        fileRefs: Set<String>,
        transaction: SharedThreadComposerDraftPersistenceTransaction? = null,
    ) {
        val normalized = fileRefs.map(String::trim).filter(String::isNotBlank).toSet()
        if (normalized.isEmpty()) return

        // Phase 1: confirm durable ownership and reserve the exact paths while holding the shared
        // lock.  The reservation is the fence: a concurrent save which tries to claim one of
        // these refs fails closed instead of racing the native callback.
        val reserved = lock.withLock {
            // A ref a pending send claimed left the draft because it was sent: that send owns it
            // now (the sent-image local copy and the pending row read it) and retires it itself.
            val ownedBySend = pendingSendFileClaims.claimedAmong(normalized)
            if (ownedBySend.isNotEmpty()) {
                safeDiagnostics("thread_composer_draft_temp_retire_handed_to_send refs=${ownedBySend.size}")
            }
            val stillUnreferenced =
                normalized -
                    ownedBySend -
                    activeKeys()
                        .flatMap { activeKey -> readUnlocked(activeKey)?.uploadedAttachments.orEmpty() }
                        .temporaryFileRefs()
            if (stillUnreferenced.isEmpty()) return@withLock emptySet<String>()
            val alreadyRetiring = stillUnreferenced intersect lockEntry.retiringRefs
            if (alreadyRetiring.isNotEmpty()) {
                throw SharedThreadComposerDraftPersistenceFailure(
                    operation = "temporary_file_retirement",
                    key = key,
                    code = "temporary_file_retirement_in_progress",
                    affectedFileRefs = alreadyRetiring
                )
            }
            lockEntry.retiringRefs += stillUnreferenced
            // Record the attempted set before crossing the platform seam.  A handler may
            // quarantine zero, some, or all refs and then fail; every attempted path is therefore
            // unsafe to put back into a durable attachment row during rollback.
            transaction?.recordPotentiallyMissingRefs(stillUnreferenced)
            stillUnreferenced
        }
        if (reserved.isEmpty()) return

        // Phase 2: the fence is installed, so release the preference lock before invoking native
        // code.  This is important both for deadlock avoidance and for proving that the callback
        // cannot observe a lock held by the persistence layer.  Keep the test seam inside the
        // guarded region: a fence callback is allowed to reject a sibling claim, and that
        // rejection must still release the reservation in the `finally` below.
        try {
            beforeTemporaryFileRefsRetirementFence?.invoke()
            if (retireTemporaryFileRefs != null) {
                retireTemporaryFileRefs.invoke(key, reserved)
            } else {
                val result = temporaryFileRetirement.retire(key, reserved)
                if (!result.succeeded) {
                    throw SharedThreadComposerDraftPersistenceFailure(
                        operation = "temporary_file_retirement",
                        key = key,
                        code = result.errorCode
                            ?: "temporary_file_retirement_incomplete",
                        affectedFileRefs = reserved
                    )
                }
            }
        } catch (error: Throwable) {
            safeDiagnostics(
                "thread_composer_draft_temp_retire_failed refs=${reserved.size} " +
                    "error=${error::class.simpleName.orEmpty()}"
            )
            if (error is SharedThreadComposerDraftPersistenceFailure) throw error
            throw SharedThreadComposerDraftPersistenceFailure(
                operation = "temporary_file_retirement",
                key = key,
                code = "temporary_file_retirement_handler_failed",
                affectedFileRefs = reserved,
                cause = error
            )
        } finally {
            // Phase 3: release the fence only after the callback has returned.  Re-acquiring the
            // lock here also gives rollback/next transition a consistent view of the reservation
            // lifecycle, while never holding the lock across native code.
            lock.withLock { lockEntry.retiringRefs.removeAll(reserved) }
        }
    }

    /**
     * Atomically merges an External Share handoff into the canonical conversation or reply-thread
     * draft. The route contains only conversation identity; text and private file references enter
     * through this store-owned persistence boundary before navigation.
     */
    fun stageExternalShare(
        key: String,
        text: String,
        attachments: List<SharedThreadComposerAttachment>,
        source: SharedThreadComposerExternalShareSource
    ): ExternalShareComposerDraftStageResult = lock.withLock {
        lockEntry.activeTransition?.let { transaction ->
            if (transaction.owner !== this) {
                throw transitionConflict(key, lockEntry.activeOwner)
            }
            return@withLock transaction.stageExternalShare(
                key = key,
                text = text,
                attachments = attachments,
                source = source
            )
        }
        stageExternalShareUnlocked(key, text, attachments, source)
    }

    internal fun stageExternalShareInTransaction(
        transaction: SharedThreadComposerDraftPersistenceTransaction,
        key: String,
        text: String,
        attachments: List<SharedThreadComposerAttachment>,
        source: SharedThreadComposerExternalShareSource
    ): ExternalShareComposerDraftStageResult = lock.withLock {
        checkOwnsTransitionLocked(transaction)
        stageExternalShareUnlocked(key, text, attachments, source)
    }

    private fun stageExternalShareUnlocked(
        key: String,
        text: String,
        attachments: List<SharedThreadComposerAttachment>,
        source: SharedThreadComposerExternalShareSource
    ): ExternalShareComposerDraftStageResult {
        val record = key.toSharedThreadComposerDraftRecord()
            ?: return ExternalShareComposerDraftStageResult.Rejected(
                "external_share_composer_key_invalid"
            )
        val normalizedAttachments = attachments.persistableThreadComposerDraftAttachments()
        val claimedWhileRetiring =
            normalizedAttachments.claimedLocalFileRefs() intersect lockEntry.retiringRefs
        if (claimedWhileRetiring.isNotEmpty()) {
            throw SharedThreadComposerDraftPersistenceFailure(
                operation = "temporary_file_retirement",
                key = key,
                code = "temporary_file_retirement_in_progress",
                affectedFileRefs = claimedWhileRetiring
            )
        }
        if (listOf(source).validExternalShareComposerSources().size != 1) {
            return ExternalShareComposerDraftStageResult.Rejected(
                "external_share_source_invalid"
            )
        }
        if (
            normalizedAttachments.size != attachments.size ||
            normalizedAttachments.any { attachment -> !attachment.isValidExternalShareQueuedAttachment() }
        ) {
            return ExternalShareComposerDraftStageResult.Rejected(
                "external_share_attachment_invalid"
            )
        }
        val existing = readWithReplyFallbackUnlocked(key)
        val fallbackSourceKey = existing?.first?.takeIf { it != key }
        val siblingKeysToClear = (listOfNotNull(fallbackSourceKey) + matchingSiblingKeysUnlocked(key)).distinct()
        val current = existing?.second
        val nextText =
            listOf(current?.text.orEmpty(), text.trim())
                .filter(String::isNotBlank)
                .distinct()
                .joinToString("\n\n")
        val nextAttachments =
            (current?.uploadedAttachments.orEmpty() + normalizedAttachments)
                .distinctBy { attachment -> attachment.id }
                .persistableThreadComposerDraftAttachments()
        val nextSources =
            (current?.externalShareSources.orEmpty() + source)
                .validExternalShareComposerSources()
        val nextMentions =
            current?.structuredMentions.orEmpty().visibleStructuredMentionsIn(nextText)
        if (nextText.isBlank() && nextAttachments.isEmpty()) {
            return ExternalShareComposerDraftStageResult.Rejected(
                "external_share_composer_draft_empty"
            )
        }
        val before = captureTransitionSnapshotUnlocked(listOf(key) + siblingKeysToClear)
        try {
            store.putString(textKey(key), nextText)
            store.putString(asTaskKey(key), (record.isRootComposer && current?.asTask == true).toString())
            store.putString(
                attachmentsKey(key),
                nextAttachments.takeIf { it.isNotEmpty() }?.let { ComposerDraftJson.encodeToString(nextAttachments) }
            )
            store.putString(
                sourcesKey(key),
                ComposerDraftJson.encodeToString(nextSources)
            )
            store.putString(
                mentionsKey(key),
                nextMentions.takeIf { it.isNotEmpty() }?.let { ComposerDraftJson.encodeToString(it) }
            )
            store.putString(
                editedAtKey(key),
                if (current != null && current.text == nextText) {
                    store.getString(editedAtKey(fallbackSourceKey ?: key))
                } else {
                    nowEpochMillis().toString()
                }
            )
            store.putString(
                serverIdKey(key),
                source.serverId.trim().takeIf { it.isNotBlank() }
                    ?: store.getString(serverIdKey(fallbackSourceKey ?: key))?.trim()?.takeIf { it.isNotBlank() }
            )
            addActiveKey(key)
            siblingKeysToClear.forEach { siblingKey ->
                storageKeysForDraft(siblingKey).forEach { storageKey ->
                    store.putString(storageKey, null)
                }
                removeActiveKey(siblingKey)
            }
        } catch (error: Throwable) {
            runCatching { restoreTransitionSnapshotUnlocked(before) }
                .onFailure { rollback -> error.addSuppressed(rollback) }
            throw SharedThreadComposerDraftPersistenceFailure(
                operation = "external_share_stage",
                key = key,
                code = "storage_write_failed",
                cause = error
            )
        }
        safeDiagnostics(
            "thread_composer_external_share_staged key=$key textLen=${nextText.length} " +
                "attachments=${normalizedAttachments.size}"
        )
        return ExternalShareComposerDraftStageResult.Staged
    }

    fun clear(key: String) {
        var durableSnapshot: SharedThreadComposerDraftStorageSnapshot? = null
        var mutation: SharedThreadComposerDraftNonTransactionalMutation? = null
        var refsToRetire = emptySet<String>()
        var transactionOwned = false
        try {
            lock.withLock {
                val transaction = lockEntry.activeTransition
                if (transaction != null) {
                    if (transaction.owner !== this) {
                        throw transitionConflict(key, lockEntry.activeOwner)
                    }
                    refsToRetire = transaction.clear(key)
                    transactionOwned = true
                    return@withLock
                }

                // Keep the clear snapshot and all four row removals plus active-index update in
                // one lock section for the same reason as [save] above.
                durableSnapshot = captureTransitionSnapshotUnlocked(setOf(key))
                refsToRetire = clearUnlocked(key, previous = readUnlocked(key))
                mutation =
                    SharedThreadComposerDraftNonTransactionalMutation(
                        before = requireNotNull(durableSnapshot),
                        after = captureTransitionSnapshotUnlocked(setOf(key)),
                        key = key
                    )
            }
            if (transactionOwned) return
            retireTemporaryFileRefsSafely(key, refsToRetire)
        } catch (error: Throwable) {
            mutation?.let { changed ->
                runCatching {
                    restoreNonTransactionalMutation(
                        mutation = changed,
                        missingRefs = (error as? SharedThreadComposerDraftPersistenceFailure)
                            ?.affectedFileRefs
                            .orEmpty()
                    )
                }
                    .onFailure { rollback -> error.addSuppressed(rollback) }
            }
            throw error
        }
    }

    /**
     * Undo only the rows which this non-transactional operation still owns.  Native retirement
     * runs without the preference lock, so another facade may legitimately add an unrelated
     * draft while the callback is blocked.  Restoring the old active-key string wholesale would
     * erase that draft; compare-and-swap each changed row and merge this key's membership into the
     * current index instead.
     */
    private fun restoreNonTransactionalMutation(
        mutation: SharedThreadComposerDraftNonTransactionalMutation,
        missingRefs: Set<String>
    ) {
        lock.withLock {
            val image =
                if (missingRefs.isEmpty()) mutation.before
                else sanitizeSnapshotForMissingRefs(mutation.before, missingRefs)
            val current = captureTransitionSnapshotUnlocked(setOf(mutation.key))
            val ownedKeys = storageKeysForDraft(mutation.key)
            val ownsRows = ownedKeys.all { storageKey ->
                current.values[storageKey] == mutation.after.values[storageKey]
            }
            if (ownsRows) {
                ownedKeys.forEach { storageKey ->
                    store.putString(storageKey, image.values[storageKey])
                }
                val beforeIndex = parseActiveKeys(image.values[ActiveIndexKey])
                val currentIndex = parseActiveKeys(current.values[ActiveIndexKey]).toMutableSet()
                if (mutation.key in beforeIndex) {
                    currentIndex += mutation.key
                } else {
                    currentIndex -= mutation.key
                }
                store.putString(
                    ActiveIndexKey,
                    currentIndex.sorted().joinToString(separator = "\n").takeIf { it.isNotBlank() }
                )
            }
        }
    }

    fun activeDraftRecords(): Set<SharedThreadComposerDraftRecord> = lock.withLock {
        activeDraftRecordsUnlocked()
    }

    /** Every active draft with its text, last edit, and optional serverId, for the Drafts list. */
    fun draftListings(): List<SharedThreadComposerDraftListing> = lock.withLock {
        activeDraftRecordsUnlocked().mapNotNull { record ->
            val text = store.getString(textKey(record.key)) ?: return@mapNotNull null
            SharedThreadComposerDraftListing(
                record = record,
                text = text,
                editedAtEpochMillis = store.getString(editedAtKey(record.key))?.toLongOrNull(),
                serverId = store.getString(serverIdKey(record.key))?.trim()?.takeIf { it.isNotBlank() },
            )
        }
    }

    internal fun recordForKey(key: String): SharedThreadComposerDraftRecord? =
        key.toSharedThreadComposerDraftRecord()

    private fun readUnlocked(key: String): SharedThreadComposerPersistedDraft? {
        val text = store.getString(textKey(key)) ?: return null
        return SharedThreadComposerPersistedDraft(
            text = text,
            asTask = store.getString(asTaskKey(key)) == "true",
            uploadedAttachments = readUploadedAttachments(key),
            externalShareSources = readExternalShareSources(key),
            structuredMentions = readStructuredMentions(key),
        )
    }

    private fun clearUnlocked(
        key: String,
        previous: SharedThreadComposerPersistedDraft? = readUnlocked(key)
    ): Set<String> {
        val before = captureTransitionSnapshotUnlocked(setOf(key))
        safeDiagnostics(
            "thread_composer_draft_persist_clear key=$key activeBefore=${activeKeys().sorted().joinToString(separator = ",")}"
        )
        try {
            store.putString(textKey(key), null)
            store.putString(asTaskKey(key), null)
            store.putString(attachmentsKey(key), null)
            store.putString(sourcesKey(key), null)
            store.putString(mentionsKey(key), null)
            store.putString(editedAtKey(key), null)
            store.putString(serverIdKey(key), null)
            removeActiveKey(key)
        } catch (error: Throwable) {
            runCatching { restoreTransitionSnapshotUnlocked(before) }
                .onFailure { rollback -> error.addSuppressed(rollback) }
            throw SharedThreadComposerDraftPersistenceFailure(
                operation = "clear",
                key = key,
                code = "storage_write_failed",
                cause = error
            )
        }
        safeDiagnostics(
            "thread_composer_draft_persist_cleared key=$key activeAfter=${activeKeys().sorted().joinToString(separator = ",")}"
        )
        return temporaryRefsLeavingDraft(
            key = key,
            previous = previous?.uploadedAttachments.orEmpty(),
            next = emptyList()
        )
    }

    private fun activeDraftRecordsUnlocked(): Set<SharedThreadComposerDraftRecord> {
        val listed = activeKeys()
        val validKeys =
            listed
                .filter { key -> key.toSharedThreadComposerDraftRecord() != null }
                .filter { key -> hasDurableContentUnlocked(key) }
                .toSet()
        if (validKeys != listed) {
            // Repair malformed/stale index entries at the same lock boundary used for reads. This
            // keeps projections deterministic after process death without inventing content for
            // a key whose rows are missing or malformed.
            writeActiveKeys(validKeys)
        }
        return validKeys.mapNotNull { key -> key.toSharedThreadComposerDraftRecord() }.toSet()
    }

    private fun hasDurableContentUnlocked(key: String): Boolean =
        hasDurableContentInSnapshot(
            values = storageKeysForDraft(key).associateWith { storageKey -> store.getString(storageKey) },
            draftKey = key
        )

    private fun textKey(key: String): String = "$DraftStoragePrefix$key$TextSuffix"
    private fun asTaskKey(key: String): String = "$DraftStoragePrefix$key$AsTaskSuffix"
    private fun attachmentsKey(key: String): String = "$DraftStoragePrefix$key$AttachmentsSuffix"
    private fun sourcesKey(key: String): String = "$DraftStoragePrefix$key$SourcesSuffix"
    private fun editedAtKey(key: String): String = "$DraftStoragePrefix$key$EditedAtSuffix"
    private fun serverIdKey(key: String): String = "$DraftStoragePrefix$key$ServerIdSuffix"
    private fun mentionsKey(key: String): String = "$DraftStoragePrefix$key$MentionsSuffix"

    private fun readStructuredMentions(key: String): List<ThreadSendMessageMention> =
        store.getString(mentionsKey(key))
            ?.let { encoded ->
                runCatching { ComposerDraftJson.decodeFromString<List<ThreadSendMessageMention>>(encoded) }.getOrNull()
            }
            .orEmpty()

    private fun readExternalShareSources(key: String): List<SharedThreadComposerExternalShareSource> =
        store.getString(sourcesKey(key))
            ?.let { encoded ->
                runCatching {
                    ComposerDraftJson.decodeFromString<List<SharedThreadComposerExternalShareSource>>(encoded)
                }.getOrNull()
            }
            .orEmpty()
            .validExternalShareComposerSources()

    private fun readUploadedAttachments(key: String): List<SharedThreadComposerAttachment> =
        store.getString(attachmentsKey(key))
            ?.let { encoded ->
                runCatching {
                    ComposerDraftJson.decodeFromString<List<SharedThreadComposerAttachment>>(encoded)
                }.getOrNull()
            }
            .orEmpty()
            .persistableThreadComposerDraftAttachments()
            .map { attachment ->
                if (
                    (attachment.source == "external_share" ||
                        attachment.source in ThreadComposerOwnedTemporarySources) &&
                        attachment.status == "uploading"
                ) {
                    attachment.copy(
                        status = "queued",
                        errorCode = null,
                        uploadTransfer = null
                    )
                } else {
                    attachment
                }
            }

    private fun activeKeys(): Set<String> =
        readActiveKeysFromStore()

    private fun readActiveKeysFromStore(): Set<String> =
        parseActiveKeys(store.getString(ActiveIndexKey))

    private fun parseActiveKeys(encoded: String?): Set<String> =
        encoded
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.toSet()
            .orEmpty()

    private fun addActiveKey(key: String) {
        writeActiveKeys(activeKeys() + key)
    }

    private fun removeActiveKey(key: String) {
        writeActiveKeys(activeKeys() - key)
    }

    private fun writeActiveKeys(keys: Set<String>) {
        store.putString(ActiveIndexKey, keys.sorted().joinToString(separator = "\n").takeIf { it.isNotBlank() })
    }

    private fun String.toSharedThreadComposerDraftRecord(): SharedThreadComposerDraftRecord? {
        val values =
            split('|')
                .mapNotNull { part ->
                    val separator = part.indexOf('=')
                    if (separator <= 0) return@mapNotNull null
                    part.substring(0, separator) to part.substring(separator + 1).threadComposerDraftKeyDecodePart()
                }
                .toMap()
        val sendChannelId = values["send"]?.takeIf { it.isNotBlank() } ?: return null
        return SharedThreadComposerDraftRecord(
            key = this,
            sendChannelId = sendChannelId,
            parentMessageId = values["parent"]?.takeIf { it.isNotBlank() && it != "_" },
            mentionChannelId = values["mention"]?.takeIf { it.isNotBlank() && it != "_" },
            jointChannelId = values["joint"]?.takeIf { it.isNotBlank() && it != "_" }
        )
    }

    private fun String.threadComposerDraftKeyDecodePart(): String =
        replace("%3D", "=")
            .replace("%7C", "|")
            .replace("%25", "%")

    /**
     * The persistence facade's own key layout.  In production the facade wraps an
     * account-scoped view ([SharedThreadComposerDraftAccountStore]) which maps these keys onto
     * one account's rows; the layout itself never names an account.
     */
    internal companion object {
        const val ActiveIndexKey = "threadComposerDraft:v1:activeKeys"
        const val DraftStoragePrefix = "threadComposerDraft:v1:"
        const val TextSuffix = ":text"
        const val AsTaskSuffix = ":asTask"
        const val AttachmentsSuffix = ":attachments"
        const val SourcesSuffix = ":externalShareSources"
        /** Structured @ mentions picked in this draft (people, agents, Slack participants), as sent on `POST /v2/messages`. */
        const val MentionsSuffix = ":mentions"
        /** Epoch millis of the text's last edit (Drafts); absent on drafts saved before it existed. */
        const val EditedAtSuffix = ":editedAt"
        /** Server id where this draft was saved; absent on legacy drafts saved before it existed. */
        const val ServerIdSuffix = ":serverId"
        private val ComposerDraftJson = Json { ignoreUnknownKeys = true }

        /** Every row one draft key owns (the active index aside). */
        fun draftRowKeys(key: String): List<String> =
            listOf(TextSuffix, AsTaskSuffix, AttachmentsSuffix, SourcesSuffix, MentionsSuffix, EditedAtSuffix, ServerIdSuffix)
                .map { suffix -> "$DraftStoragePrefix$key$suffix" }
    }
}

internal fun interface SharedThreadComposerDraftPersistenceCancellation {
    fun cancel()
}

internal fun interface SharedThreadComposerDraftPersistenceScheduler {
    fun schedule(delayMillis: Long, block: () -> Unit): SharedThreadComposerDraftPersistenceCancellation
}

private fun defaultThreadComposerDraftMonotonicMillis(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}

/** Runs draft writes on [scope]'s dispatcher (Dispatchers.Default in production), never inline. */
internal class CoroutineThreadComposerDraftPersistenceScheduler(
    private val scope: CoroutineScope
) : SharedThreadComposerDraftPersistenceScheduler {
    override fun schedule(
        delayMillis: Long,
        block: () -> Unit
    ): SharedThreadComposerDraftPersistenceCancellation {
        val job: Job = scope.launch {
            delay(delayMillis)
            block()
        }
        return SharedThreadComposerDraftPersistenceCancellation(job::cancel)
    }
}

private object ImmediateThreadComposerDraftPersistenceScheduler : SharedThreadComposerDraftPersistenceScheduler {
    override fun schedule(
        delayMillis: Long,
        block: () -> Unit
    ): SharedThreadComposerDraftPersistenceCancellation {
        block()
        return SharedThreadComposerDraftPersistenceCancellation {}
    }
}

private data class PendingThreadComposerDraftWrite(
    val generation: Long,
    var state: SharedThreadComposerDraftState,
    var cancellation: SharedThreadComposerDraftPersistenceCancellation? = null,
    /** [RaftDraftTimingMarker] sequence of the change this write carries; 0 when no marker. */
    val timingSeq: Long = 0L,
)

/** Immutable copy used by a transition snapshot; cancellation handles are one-way and cannot be restored. */
private data class PendingThreadComposerDraftWriteSnapshot(
    val generation: Long,
    val state: SharedThreadComposerDraftState
)

internal class SharedThreadComposerDraftPersistSlice(
    private val persistence: SharedThreadComposerDraftPersistence,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
    private val scheduler: SharedThreadComposerDraftPersistenceScheduler = ImmediateThreadComposerDraftPersistenceScheduler,
    /**
     * Shortest spacing between two background writes of typed text for one draft (task #246).
     * The first change after a quiet period is written at once (off the main thread); changes
     * typed within this interval of the last write coalesce, latest wins, and are written when
     * it ends.  This is a throttle, not a debounce: continuous typing never postpones the write
     * past this bound, so a crash shortly after the last keystroke loses at most this much.
     */
    private val changeWriteIntervalMillis: Long = DefaultChangeWriteIntervalMillis,
    /** Monotonic clock for [changeWriteIntervalMillis]; injectable for tests. */
    private val monotonicMillis: () -> Long = defaultThreadComposerDraftMonotonicMillis(),
    /**
     * Whether [activeDraftRecordsState] is already this device's answer when the slice is built.
     * Production passes false: the drafts are account-scoped and read nothing until the account
     * binding is known (architecture review B, site 7).
     */
    recordsKnownAtStart: Boolean = true,
    /** QA timing lines (task #246); null unless a debuggable build installed [RaftDraftTimingMarker]. */
    private val timingSink: () -> ((String) -> Unit)? = { RaftDraftTimingMarker.installedSink },
) : MviPersistSlice<SharedThreadComposerDraftState, SharedThreadComposerDraftIntent> {
    /** Runtimes using this slice serialize their transitions on it; see [SharedThreadComposerDraftStore]. */
    internal val transitionAdmissionLock: ReentrantLock
        get() = persistence.transitionAdmissionLock

    val activeDraftRecordsState: StateFlow<Set<SharedThreadComposerDraftRecord>> =
        SharedActiveDraftRecordsState.asStateFlow()

    /**
     * False while [activeDraftRecordsState] is not this account's answer yet (the account binding is
     * not known): an empty set then means "not read", not "no drafts".
     */
    private val recordsKnown = MutableStateFlow(recordsKnownAtStart)
    val activeDraftRecordsKnown: StateFlow<Boolean> = recordsKnown.asStateFlow()

    /** The durable drafts with their text and last edit (the Drafts list); see [SharedThreadComposerDraftPersistence.draftListings]. */
    fun draftListings(): List<SharedThreadComposerDraftListing> = persistence.draftListings()
    private data class PendingFallbackDraftMigration(
        val sourceKeys: List<String>,
        val saveToCurrentKey: Boolean,
        val editedAtEpochMillis: Long?,
        val serverId: String?,
    )

    private val stagedUploadedAttachmentsByDraftKey =
        mutableMapOf<String, List<SharedThreadComposerAttachment>>()
    private val fallbackDraftMigrationByCurrentKey = mutableMapOf<String, PendingFallbackDraftMigration>()
    /** Single re-entrant lock for every slice-local map and the shared active-record projection. */
    private val stateLock = reentrantLock()
    /** Secondary write ordering lock; always acquired after [stateLock]. */
    private val persistenceWriteLock = reentrantLock()
    private val pendingWritesByDraftKey = mutableMapOf<String, PendingThreadComposerDraftWrite>()
    private val writeGenerationByDraftKey = mutableMapOf<String, Long>()
    /** When the last background change write of a key started; guarded by [stateLock]. */
    private val lastChangeWriteAtMillisByDraftKey = mutableMapOf<String, Long>()
    /** Typed-text write bursts being logged as one; guarded by [stateLock]. */
    private val changeWriteLogBurstByDraftKey = mutableMapOf<String, ChangeWriteLogBurst>()

    /**
     * Logging of throttled typed-text writes: the first write after a quiet period logs as before;
     * later writes of the burst are only counted and reported in one
     * `thread_composer_draft_change_writes` line when the burst ends (the next write after a quiet
     * period, a flush, a send, a draft switch or an account change).
     */
    private class ChangeWriteLogBurst(var lastWriteAtMillis: Long) {
        var unloggedWrites = 0
        var lastTextLength = 0
    }
    /** Advanced each time the signed-in account changes; guarded by [stateLock]. */
    private var accountEpoch = 0L
    /** Last [RaftDraftTimingMarker] sequence number; guarded by [stateLock]. */
    private var timingSeq = 0L

    /**
     * Slice-local undo record.  Keeping this type inside the slice is intentional: rollback must
     * restore the slice's private pending-write/staging maps and the shared active-record flow,
     * while the durable transaction restores the preference-store rows.
     */
    private inner class SharedThreadComposerDraftMutableSnapshot(
        val stagedUploadedAttachmentsByDraftKey: Map<String, List<SharedThreadComposerAttachment>>,
        val fallbackDraftMigrationByCurrentKey: Map<String, PendingFallbackDraftMigration>,
        val pendingWritesByDraftKey: Map<String, PendingThreadComposerDraftWriteSnapshot>,
        val writeGenerationByDraftKey: Map<String, Long>,
        val activeDraftRecords: Set<SharedThreadComposerDraftRecord>,
        val durableTransaction: SharedThreadComposerDraftPersistenceTransaction
    ) : MviPersistSliceTransitionSnapshot {
        private var restored = false

        override fun commit() {
            durableTransaction.commit()
        }

        override fun finalize() {
            durableTransaction.finalize()
        }

        override fun markFinalizeAttempted() {
            durableTransaction.markFinalizeAttempted()
        }

        override fun complete() {
            durableTransaction.complete()
        }

        override fun release() {
            durableTransaction.release()
        }

        override fun rollback() {
            if (restored) return
            try {
                restoreMutableSnapshot(this)
            } finally {
                // A failed durable restore is still a completed rollback attempt.  The owner
                // transaction has released its shared gate in a finally block; retrying here
                // would only re-run a potentially destructive platform restore.
                restored = true
            }
        }
    }

    init {
        refreshActiveDraftRecords(reason = "init")
    }

    override fun captureTransitionState(
        previous: SharedThreadComposerDraftState,
        intent: SharedThreadComposerDraftIntent,
        reduced: SharedThreadComposerDraftState
    ): MviPersistSliceTransitionSnapshot = stateLock.withLock {
        // Keep the local maps, active-record projection, and durable transaction admission in one
        // lock order: stateLock -> persistence lock.  No persistence method calls back into this
        // slice, so the inverse order cannot deadlock.  Staged keys are included even though they
        // have no durable row yet; a rollback must still fence a concurrent key migration.
        val pendingKeys = pendingWritesByDraftKey.keys.toSet()
        val stagedKeys = stagedUploadedAttachmentsByDraftKey.keys.toSet()
        val fallbackKeys =
            (fallbackDraftMigrationByCurrentKey.keys +
                fallbackDraftMigrationByCurrentKey.values.flatMap { it.sourceKeys }).toSet()
        val keys =
            buildSet {
                previous.draftKey?.let(::add)
                reduced.draftKey?.let(::add)
                addAll(pendingKeys)
                addAll(stagedKeys)
                addAll(fallbackKeys)
            }
        // Establish the durable transaction before asking the persistence facade for its active
        // projection.  `activeDraftRecords()` repairs malformed/stale active-index entries as a
        // read; doing that first would write the repair outside the rollback image and leave a
        // hidden mutation when a later slice rejects this transition (or when the transition is a
        // structural no-op).  `beginTransition` captures the raw active index and every raw row,
        // so the subsequent repair is fully reversible.
        val durableTransaction = persistence.beginTransition(keys)
        try {
            persistence.activeDraftRecords()
            val pendingSnapshot =
                pendingWritesByDraftKey.mapValues { (_, pending) ->
                    PendingThreadComposerDraftWriteSnapshot(
                        generation = pending.generation,
                        state = pending.state
                    )
                }
            SharedThreadComposerDraftMutableSnapshot(
                stagedUploadedAttachmentsByDraftKey = stagedUploadedAttachmentsByDraftKey.mapValues { (_, value) -> value.toList() },
                fallbackDraftMigrationByCurrentKey = fallbackDraftMigrationByCurrentKey.toMap(),
                pendingWritesByDraftKey = pendingSnapshot,
                writeGenerationByDraftKey = writeGenerationByDraftKey.toMap(),
                activeDraftRecords = SharedActiveDraftRecordsState.value,
                durableTransaction = durableTransaction
            )
        } catch (error: Throwable) {
            // This method is itself part of transition admission; if the projection read fails,
            // MviStoreRuntime has not received a snapshot and therefore cannot perform the normal
            // rollback pass. Release the transaction gate here while preserving the read failure
            // as the primary error.
            runCatching { durableTransaction.rollback() }
                .onFailure { rollback -> error.addSuppressed(rollback) }
            runCatching { durableTransaction.release() }
                .onFailure { release -> error.addSuppressed(release) }
            throw error
        }
    }

    private fun restoreMutableSnapshot(snapshot: SharedThreadComposerDraftMutableSnapshot) {
        var firstFailure: Throwable? = null
        val pendingToRearm = stateLock.withLock {
            try {
                // Match capture's lock order (stateLock -> persistence lock).  The durable image
                // is restored while local maps are frozen, so a callback cannot observe a mixed
                // pre/post-transition view.
                snapshot.durableTransaction.rollback()
            } catch (error: Throwable) {
                firstFailure = error
            }
            try {
                pendingWritesByDraftKey.values.forEach { pending -> pending.cancellation?.cancel() }
                stagedUploadedAttachmentsByDraftKey.clear()
                stagedUploadedAttachmentsByDraftKey.putAll(snapshot.stagedUploadedAttachmentsByDraftKey)
                fallbackDraftMigrationByCurrentKey.clear()
                fallbackDraftMigrationByCurrentKey.putAll(snapshot.fallbackDraftMigrationByCurrentKey)
                pendingWritesByDraftKey.clear()
                writeGenerationByDraftKey.clear()
                writeGenerationByDraftKey.putAll(snapshot.writeGenerationByDraftKey)
                // Never put the original pending objects back. Their canceled callback may still
                // run after rollback; a fresh identity and generation make that callback stale.
                snapshot.pendingWritesByDraftKey
                    .entries
                    .sortedBy { (key, _) -> key }
                    .forEach { (key, pending) ->
                        val restoredGeneration =
                            maxOf(
                                pending.generation,
                                writeGenerationByDraftKey[key] ?: 0L
                            ) + 1L
                        writeGenerationByDraftKey[key] = restoredGeneration
                        pendingWritesByDraftKey[key] =
                            PendingThreadComposerDraftWrite(
                                generation = restoredGeneration,
                                state = pending.state
                            )
                    }
                SharedActiveDraftRecordsState.value = snapshot.activeDraftRecords
            } catch (error: Throwable) {
                if (firstFailure == null) firstFailure = error
            }
            pendingWritesByDraftKey.toMap()
        }
        // Cancellation handles are one-way (a Job cannot be uncancelled), so arm only the fresh
        // entries installed above.  The identity check in schedulePendingCallback prevents a
        // synchronous scheduler from attaching a handle to an entry already consumed by itself.
        pendingToRearm.entries.sortedBy { (key, _) -> key }.forEach { (key, pending) ->
            schedulePendingCallback(key, pending)
        }
        firstFailure?.let { throw it }
    }

    override fun reduce(
        previous: SharedThreadComposerDraftState,
        intent: SharedThreadComposerDraftIntent,
        reduced: SharedThreadComposerDraftState
    ): SharedThreadComposerDraftState {
        return stateLock.withLock {
        when (intent) {
            is SharedThreadComposerDraftIntent.Start -> {
                val draftKey = intent.draftKey?.takeIf { it.isNotBlank() }
                val previousDraftKey = previous.draftKey?.takeIf { it.isNotBlank() }
                previousDraftKey?.takeIf { it != draftKey }?.let(::flushPendingWrite)
                draftKey?.let { key ->
                    flushPendingWrite(key)
                    persistence.recordForKey(key)?.let { targetRecord ->
                        pendingWritesByDraftKey.keys
                            .filter { pendingKey ->
                                pendingKey != key &&
                                    persistence.recordForKey(pendingKey)?.matchesSharedDraftIdentity(targetRecord) == true
                            }
                            .sorted()
                            .forEach(::flushPendingWrite)
                    }
                }
                val sameDraftKey = draftKey != null && previousDraftKey == draftKey
                val sameComposerInstanceRefiningDraft =
                    previous.instanceId.isNotBlank() &&
                        previous.instanceId == intent.composer.instanceId &&
                        previousDraftKey != null &&
                        draftKey != null &&
                        previousDraftKey != draftKey &&
                        run {
                            val previousRecord = persistence.recordForKey(previousDraftKey)
                            val targetRecord = persistence.recordForKey(draftKey)
                            previousRecord != null &&
                                targetRecord != null &&
                                (
                                    previousRecord.matchesSharedDraftIdentity(targetRecord) ||
                                        (
                                            previousRecord.sendChannelId == targetRecord.sendChannelId &&
                                                previousRecord.isRootComposer &&
                                                !targetRecord.isRootComposer
                                        )
                                )
                        }
                val stagedUploadedAttachments = consumeStagedUploadedAttachments(draftKey)
                val sessionAttachments =
                    if (sameDraftKey || sameComposerInstanceRefiningDraft) {
                        previous.visibleSessionThreadComposerDraftAttachments()
                    } else {
                        emptyList()
                    }
                val removedAttachmentIds =
                    if (sameDraftKey || sameComposerInstanceRefiningDraft) {
                        previous.removedAttachmentIds
                    } else {
                        emptySet()
                    }
                val restoredDraft =
                    draftKey
                        ?.let(persistence::readWithReplyFallback)
                        ?: if (sameComposerInstanceRefiningDraft && previousDraftKey != null) {
                            persistence.read(previousDraftKey)?.let { previousDraftKey to it }
                        } else {
                            null
                        }
                if (draftKey != null) {
                    val siblingKeys = persistence.matchingSiblingKeys(draftKey)
                    val fallbackSourceKey = restoredDraft?.first?.takeIf { it != draftKey }
                    val sourceKeysToClear = (listOfNotNull(fallbackSourceKey) + siblingKeys).distinct()
                    if (sourceKeysToClear.isNotEmpty()) {
                        fallbackDraftMigrationByCurrentKey[draftKey] =
                            PendingFallbackDraftMigration(
                                sourceKeys = sourceKeysToClear,
                                saveToCurrentKey = fallbackSourceKey != null,
                                editedAtEpochMillis = fallbackSourceKey?.let(persistence::readEditedAtEpochMillis),
                                serverId = fallbackSourceKey?.let(persistence::readServerId),
                            )
                    } else {
                        fallbackDraftMigrationByCurrentKey.remove(draftKey)
                    }
                }
                val restored =
                    restoredDraft
                        ?.second
                        ?.let { persistedDraft ->
                            reduced.copy(
                                seedText = persistedDraft.text,
                                seedAsTask = persistedDraft.asTask,
                                uploadedAttachments = persistedDraft.uploadedAttachments,
                                externalShareSources = persistedDraft.externalShareSources,
                                structuredMentions = persistedDraft.structuredMentions.visibleStructuredMentionsIn(persistedDraft.text),
                            )
                        }
                        ?: reduced
                val withStagedAttachments =
                    if (stagedUploadedAttachments.isEmpty() && sessionAttachments.isEmpty() && removedAttachmentIds.isEmpty()) {
                        restored
                    } else {
                        restored.copy(
                            removedAttachmentIds = removedAttachmentIds,
                            uploadedAttachments =
                                (restored.uploadedAttachments + sessionAttachments + stagedUploadedAttachments)
                                    .distinctBy { attachment -> attachment.id }
                                    .filterNot { attachment -> attachment.id in removedAttachmentIds }
                        )
                    }
                val synchronizedBase =
                    if (sameComposerInstanceRefiningDraft) {
                        withStagedAttachments.copy(
                            editorCommandNonce = maxOf(withStagedAttachments.editorCommandNonce, previous.editorCommandNonce),
                            editorCommand = previous.editorCommand,
                        )
                    } else {
                        withStagedAttachments
                    }
                val synchronized =
                    if (synchronizedBase.requiresComposerHostSync(reduced)) {
                        synchronizedBase.copy(syncNonce = reduced.syncNonce + 1)
                    } else {
                        synchronizedBase
                    }
                val editorAlreadyMatchesRestored =
                    sameComposerInstanceRefiningDraft &&
                        withStagedAttachments.seedText == previous.seedText &&
                        withStagedAttachments.seedAsTask == previous.seedAsTask
                (if (!editorAlreadyMatchesRestored && withStagedAttachments.requiresComposerEditorReplace(if (sameComposerInstanceRefiningDraft) previous else reduced)) {
                    synchronized.withThreadComposerEditorCommand(
                        kind = ThreadComposerEditorCommandKind.Replace,
                        text = withStagedAttachments.seedText,
                        asTask = withStagedAttachments.seedAsTask,
                        expectedText = if (sameComposerInstanceRefiningDraft) previous.seedText else reduced.seedText,
                        expectedAsTask = if (sameComposerInstanceRefiningDraft) previous.seedAsTask else reduced.seedAsTask,
                    )
                } else {
                    synchronized
                }).copy(accountEpoch = accountEpoch)
            }
            else -> reduced
        }
        }
    }

    override fun onTransition(
        previous: SharedThreadComposerDraftState,
        intent: SharedThreadComposerDraftIntent,
        next: SharedThreadComposerDraftState
    ) {
        stateLock.withLock {
        when (intent) {
            is SharedThreadComposerDraftIntent.Start ->
                next.draftKey?.let { key ->
                    val migration = stateLock.withLock {
                        fallbackDraftMigrationByCurrentKey.remove(key)
                    }
                    if (migration != null && isCurrentAccount(next)) {
                        persistenceWriteLock.withLock {
                            if (migration.saveToCurrentKey) {
                                persistence.save(
                                    key = key,
                                    text = next.seedText,
                                    asTask = next.seedAsTask,
                                    uploadedAttachments = next.visiblePersistableThreadComposerDraftAttachments(),
                                    externalShareSources = next.externalShareSources,
                                    structuredMentions = next.structuredMentions,
                                    preserveEditedAt = true,
                                    preservedEditedAtEpochMillis = migration.editedAtEpochMillis,
                                    serverId = next.serverId ?: migration.serverId,
                                )
                            }
                            migration.sourceKeys
                                .filter { sourceKey -> sourceKey != key }
                                .forEach { sourceKey ->
                                    cancelPendingWrite(sourceKey)
                                    persistence.clear(sourceKey)
                                }
                            refreshActiveDraftRecords(reason = "StartFallbackRestore")
                        }
                    }
                }
            is SharedThreadComposerDraftIntent.SetServerId ->
                next.draftKey?.let { key ->
                    pendingWritesByDraftKey[key]?.let { pending ->
                        if (pending.state.serverId != next.serverId) {
                            pending.state = pending.state.copy(serverId = next.serverId)
                        }
                    }
                }
            is SharedThreadComposerDraftIntent.Change,
            is SharedThreadComposerDraftIntent.SelectMention ->
                next.draftKey?.takeIf { isCurrentAccount(next) }?.let { key ->
                    schedulePendingWrite(key, next)
                }
            is SharedThreadComposerDraftIntent.InsertMention,
            is SharedThreadComposerDraftIntent.AppendQuote,
            is SharedThreadComposerDraftIntent.RestoreAfterFailure,
            is SharedThreadComposerDraftIntent.ReplaceDraftText,
            is SharedThreadComposerDraftIntent.AddUploadedAttachments,
            is SharedThreadComposerDraftIntent.MarkAttachmentsFailed,
            is SharedThreadComposerDraftIntent.MarkOrphanedAttachmentsInterrupted,
            is SharedThreadComposerDraftIntent.MarkAttachmentRemoving,
            is SharedThreadComposerDraftIntent.MarkAttachmentDiscardFailed,
            is SharedThreadComposerDraftIntent.MarkOrphanedDiscardsFailed,
            is SharedThreadComposerDraftIntent.ReorderAttachments,
            is SharedThreadComposerDraftIntent.SetSendOriginalVideo,
            is SharedThreadComposerDraftIntent.RemoveAttachment ->
                next.draftKey?.let { key ->
                    cancelPendingWrite(key)
                    persistState(key, next, intent.toThreadComposerDraftIntentDiagnosticsLabel())
                }
            SharedThreadComposerDraftIntent.Flush ->
                next.draftKey?.let(::flushPendingWrite)
            SharedThreadComposerDraftIntent.BeginSend ->
                previous.draftKey?.let { key ->
                    cancelPendingWrite(key)
                    persistState(key, previous, "BeginSend")
                }
            is SharedThreadComposerDraftIntent.CompleteSend ->
                if (previous.sending && isCurrentAccount(next)) {
                    next.draftKey?.let { key ->
                        cancelPendingWrite(key)
                        persistenceWriteLock.withLock {
                            persistence.clear(key)
                            clearMatchingSiblingDraftsLocked(key)
                            refreshActiveDraftRecords(reason = "CompleteSend")
                        }
                    }
                }
            else -> Unit
        }
        }
    }

    private fun schedulePendingWrite(
        key: String,
        state: SharedThreadComposerDraftState
    ) {
        val (pending, previous) = stateLock.withLock {
            val generation = advanceWriteGenerationLocked(key)
            // The device-clock marker: the moment the change arrived, before the draft write of it.
            val timingSeq = markChangeReceivedLocked(state.seedText.length)
            val next =
                PendingThreadComposerDraftWrite(
                    generation = generation,
                    state = state,
                    timingSeq = timingSeq,
                )
            next to pendingWritesByDraftKey.put(key, next)
        }
        previous?.cancellation?.cancel()
        refreshActiveDraftRecords(reason = "ChangeProjected", onlyLogWhenChanged = true)
        schedulePendingCallback(key, pending)
    }

    private fun schedulePendingCallback(
        key: String,
        pending: PendingThreadComposerDraftWrite
    ): SharedThreadComposerDraftPersistenceCancellation {
        // The immediate scheduler is used by a number of synchronous tests and can invoke the
        // callback before schedule() returns.  Do not recursively re-arm in that case; leave the
        // pending row available for an explicit Flush/next change.  Real delayed schedulers are
        // re-armed after a failed write.
        var scheduling = true
        val cancellation =
            scheduler.schedule(changeWriteDelayMillis(key)) {
                // The write's own time (draft_written costUs): from the moment it runs, lock waits included.
                val writeStarted = TimeSource.Monotonic.markNow()
                val claimed = stateLock.withLock {
                    if (pendingWritesByDraftKey[key] === pending) {
                        pendingWritesByDraftKey.remove(key)
                        pending.cancellation = null
                        lastChangeWriteAtMillisByDraftKey[key] = monotonicMillis()
                        pending
                    } else {
                        null
                    }
                }
                if (claimed != null) {
                    try {
                        persistStateIfGenerationCurrent(
                            key = key,
                            generation = claimed.generation,
                            state = claimed.state,
                            timingSeq = claimed.timingSeq,
                            writeStarted = writeStarted,
                        )
                    } catch (error: Throwable) {
                        restorePendingWriteAfterFailure(
                            key = key,
                            pending = claimed,
                            rearm = !scheduling,
                            error = error
                        )
                    }
                }
            }
        scheduling = false
        // A scheduler is allowed to run the block synchronously before returning.  Only retain
        // the returned cancellation handle when this exact pending object is still current;
        // otherwise cancel it immediately so a stale callback cannot be armed after rollback.
        val stillCurrent = stateLock.withLock {
            if (pendingWritesByDraftKey[key] === pending) {
                pending.cancellation = cancellation
                true
            } else {
                false
            }
        }
        if (!stillCurrent) cancellation.cancel()
        return cancellation
    }

    /**
     * Zero after a quiet period (write now); otherwise the rest of [changeWriteIntervalMillis]
     * since the last write began.  A newer change cancels and re-arms the callback with this
     * deadline, which does not move, so the latest text is written at most one interval later.
     */
    private fun changeWriteDelayMillis(key: String): Long {
        val lastWriteAt = stateLock.withLock { lastChangeWriteAtMillisByDraftKey[key] } ?: return 0L
        val elapsed = monotonicMillis() - lastWriteAt
        return (changeWriteIntervalMillis - elapsed).coerceIn(0L, changeWriteIntervalMillis)
    }

    /**
     * Persistence is deliberately fail-closed, but a debounced callback must not turn a durable
     * write error into silent data loss.  Put the exact generation back in the pending map only
     * when no newer Change has won the key; stale callbacks never overwrite a newer generation.
     */
    private fun restorePendingWriteAfterFailure(
        key: String,
        pending: PendingThreadComposerDraftWrite,
        rearm: Boolean,
        error: Throwable
    ) {
        val restored = stateLock.withLock {
            val currentGeneration = writeGenerationByDraftKey[key]
            if (
                currentGeneration == pending.generation &&
                pendingWritesByDraftKey[key] == null
            ) {
                pendingWritesByDraftKey[key] = pending
                true
            } else {
                false
            }
        }
        if (!restored) return
        refreshActiveDraftRecords(reason = "ChangeDebouncedPersistenceFailure")
        safeDiagnostics(
            "thread_composer_draft_pending_write_failed key=$key generation=${pending.generation} " +
                "error=${error::class.simpleName.orEmpty()}"
        )
        if (rearm) {
            schedulePendingCallback(key, pending)
        }
    }

    private fun flushPendingWrite(key: String) {
        stateLock.withLock {
            persistenceWriteLock.withLock {
                flushPendingWriteLocked(key)
            }
        }
    }

    /** Flush while [persistenceWriteLock] is held; used by compound stage operations. */
    private fun flushPendingWriteLocked(key: String) {
        endChangeWriteLogBurst(key)
        val pending = stateLock.withLock {
            pendingWritesByDraftKey.remove(key).also {
                advanceWriteGenerationLocked(key)
            }
        } ?: return
        pending.cancellation?.cancel()
        try {
            val started = TimeSource.Monotonic.markNow()
            if (persistStateLocked(key, pending.state, "ChangeFlush")) {
                markDraftWritten(pending.timingSeq, pending.state.seedText.length, "flush", started.elapsedNow())
            }
        } catch (error: Throwable) {
            // A synchronous Flush must report the primary persistence failure to the transition,
            // but it must also retain the latest draft for a later retry.  The generation is
            // advanced above to fence the canceled callback; restore the pending row under a new
            // generation so a stale callback can never replay it over newer input.
            val restored = stateLock.withLock {
                val nextGeneration = advanceWriteGenerationLocked(key)
                if (pendingWritesByDraftKey[key] == null) {
                    pendingWritesByDraftKey[key] =
                        PendingThreadComposerDraftWrite(
                            generation = nextGeneration,
                            state = pending.state,
                            timingSeq = pending.timingSeq,
                        )
                    true
                } else {
                    false
                }
            }
            if (restored) {
                refreshActiveDraftRecords(reason = "ChangeFlushPersistenceFailure")
                safeDiagnostics(
                    "thread_composer_draft_flush_failed key=$key generation=${pending.generation} " +
                        "error=${error::class.simpleName.orEmpty()}"
                )
            }
            throw error
        }
    }

    private fun cancelPendingWrite(key: String) {
        endChangeWriteLogBurst(key)
        stateLock.withLock {
            pendingWritesByDraftKey.remove(key).also {
                advanceWriteGenerationLocked(key)
            }
        }?.cancellation?.cancel()
    }

    private fun advanceWriteGenerationLocked(key: String): Long {
        val next = (writeGenerationByDraftKey[key] ?: 0L) + 1L
        writeGenerationByDraftKey[key] = next
        return next
    }

    private fun persistState(
        key: String,
        state: SharedThreadComposerDraftState,
        reason: String
    ) {
        stateLock.withLock {
            persistenceWriteLock.withLock {
                persistStateLocked(key, state, reason)
            }
        }
    }

    private fun persistStateLocked(
        key: String,
        state: SharedThreadComposerDraftState,
        reason: String,
        routineDiagnostics: Boolean = true,
        onlyLogRecordsWhenChanged: Boolean = false,
    ): Boolean {
        if (!isCurrentAccount(state)) {
            // Text typed for an account that has since signed out (or been replaced) is dropped,
            // never written into whoever is signed in now.
            safeDiagnostics("thread_composer_draft_persist_skipped key=$key reason=account_retired")
            return false
        }
        persistence.save(
            key = key,
            text = state.seedText,
            asTask = state.seedAsTask,
            uploadedAttachments = state.visiblePersistableThreadComposerDraftAttachments(),
            externalShareSources = state.externalShareSources,
            structuredMentions = state.structuredMentions,
            routineDiagnostics = routineDiagnostics,
            serverId = state.serverId,
        )
        if (!state.hasPersistableThreadComposerDraft()) {
            clearMatchingSiblingDraftsLocked(key)
        }
        refreshActiveDraftRecords(reason = reason, onlyLogWhenChanged = onlyLogRecordsWhenChanged)
        return true
    }

    private fun clearMatchingSiblingDraftsLocked(key: String) {
        val targetRecord = persistence.recordForKey(key) ?: return
        pendingWritesByDraftKey.keys
            .filter { pendingKey ->
                pendingKey != key &&
                    persistence.recordForKey(pendingKey)?.matchesSharedDraftIdentity(targetRecord) == true
            }
            .sorted()
            .forEach(::cancelPendingWrite)
        persistence.matchingSiblingKeys(key).forEach { siblingKey ->
            persistence.clear(siblingKey)
        }
    }

    private fun persistStateIfGenerationCurrent(
        key: String,
        generation: Long,
        state: SharedThreadComposerDraftState,
        timingSeq: Long = 0L,
        writeStarted: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
    ) {
        stateLock.withLock {
            persistenceWriteLock.withLock {
                val isCurrent = writeGenerationByDraftKey[key] == generation
                if (!isCurrent) return@withLock
                val firstOfBurst = admitChangeWriteToLogBurst(key, state.seedText.length)
                val written =
                    persistStateLocked(
                        key,
                        state,
                        "ChangeDebounced",
                        routineDiagnostics = firstOfBurst,
                        onlyLogRecordsWhenChanged = true,
                    )
                if (written) markDraftWritten(timingSeq, state.seedText.length, "background", writeStarted.elapsedNow())
            }
        }
    }

    /** `change_received` for a typed-text change ([RaftDraftTimingMarker]); 0 when no sink. */
    private fun markChangeReceivedLocked(textLength: Int): Long {
        val sink = timingSink() ?: return 0L
        timingSeq += 1L
        runCatching { sink("change_received seq=$timingSeq len=$textLength") }
        return timingSeq
    }

    /**
     * `draft_written` once the change [seq] carried is in the durable draft; [path] says which write did
     * it and [cost] how long that write took on its thread (see [raftDraftWrittenLine]).
     */
    private fun markDraftWritten(seq: Long, textLength: Int, path: String, cost: kotlin.time.Duration) {
        if (seq <= 0L) return
        val sink = timingSink() ?: return
        runCatching { sink(raftDraftWrittenLine(seq, textLength, path, cost)) }
    }

    /** True when this typed-text write starts a burst and logs; false when it is only counted. */
    private fun admitChangeWriteToLogBurst(key: String, textLength: Int): Boolean {
        val now = monotonicMillis()
        val burst = stateLock.withLock { changeWriteLogBurstByDraftKey[key] }
        if (burst != null && now - burst.lastWriteAtMillis < ChangeWriteLogQuietMillis) {
            stateLock.withLock {
                burst.lastWriteAtMillis = now
                burst.unloggedWrites += 1
                burst.lastTextLength = textLength
            }
            return false
        }
        endChangeWriteLogBurst(key)
        stateLock.withLock { changeWriteLogBurstByDraftKey[key] = ChangeWriteLogBurst(lastWriteAtMillis = now) }
        return true
    }

    private fun endChangeWriteLogBurst(key: String) {
        val burst = stateLock.withLock { changeWriteLogBurstByDraftKey.remove(key) } ?: return
        if (burst.unloggedWrites == 0) return
        safeDiagnostics(
            "thread_composer_draft_change_writes key=$key coalescedWrites=${burst.unloggedWrites} " +
                "lastTextLen=${burst.lastTextLength}"
        )
    }

    private fun safeDiagnostics(message: String) {
        runCatching { diagnosticsLogger?.invoke(message) }
    }

    private fun refreshActiveDraftRecords(reason: String, onlyLogWhenChanged: Boolean = false) {
        stateLock.withLock {
            val before = SharedActiveDraftRecordsState.value
            val projected = persistence.activeDraftRecords().associateBy { it.key }.toMutableMap()
            pendingWritesByDraftKey.mapValues { (_, pending) -> pending.state }
                .forEach { (key, state) ->
                    val record = persistence.recordForKey(key)
                    if (state.hasPersistableThreadComposerDraft() && record != null) {
                        projected[key] = record
                    } else {
                        projected.remove(key)
                    }
                }
            SharedActiveDraftRecordsState.value = projected.values.toSet()
            val current = SharedActiveDraftRecordsState.value
            if (onlyLogWhenChanged && current == before) return@withLock
            safeDiagnostics(
                "thread_composer_draft_active_records reason=$reason count=${current.size} " +
                    "records=${current.toThreadComposerDraftDiagnosticsSummary()}"
            )
        }
    }

    fun deleteDraftByKey(key: String): Boolean {
        val cleanKey = key.trim().takeIf { it.isNotEmpty() } ?: return false
        return transitionAdmissionLock.withLock {
            stateLock.withLock {
                persistenceWriteLock.withLock {
                    val targetRecord = persistence.recordForKey(cleanKey)
                    val siblingKeys = persistence.matchingSiblingKeys(cleanKey)
                    val pendingSiblingKeys =
                        if (targetRecord != null) {
                            pendingWritesByDraftKey.keys.filter { pendingKey ->
                                pendingKey != cleanKey &&
                                    persistence.recordForKey(pendingKey)?.matchesSharedDraftIdentity(targetRecord) == true
                            }
                        } else {
                            emptyList()
                        }
                    val hadDraft =
                        persistence.read(cleanKey) != null ||
                            cleanKey in pendingWritesByDraftKey ||
                            cleanKey in stagedUploadedAttachmentsByDraftKey ||
                            siblingKeys.isNotEmpty() ||
                            pendingSiblingKeys.isNotEmpty() ||
                            SharedActiveDraftRecordsState.value.any { record ->
                                record.key == cleanKey ||
                                    (targetRecord != null && record.matchesSharedDraftIdentity(targetRecord))
                            }
                    if (!hadDraft) return@withLock false
                    cancelPendingWrite(cleanKey)
                    endChangeWriteLogBurst(cleanKey)
                    val allClearedKeys = (listOf(cleanKey) + siblingKeys + pendingSiblingKeys).distinct()
                    allClearedKeys.forEach { clearedKey ->
                        stagedUploadedAttachmentsByDraftKey.remove(clearedKey)
                        fallbackDraftMigrationByCurrentKey.remove(clearedKey)
                    }
                    fallbackDraftMigrationByCurrentKey.entries.removeAll { (_, migration) ->
                        migration.sourceKeys.any { it in allClearedKeys }
                    }
                    clearMatchingSiblingDraftsLocked(cleanKey)
                    persistence.clear(cleanKey)
                    refreshActiveDraftRecords(reason = "drafts_page_delete")
                    true
                }
            }
        }
    }

    fun stageUploadedAttachments(
        draftKey: String?,
        attachments: List<SharedThreadComposerAttachment>
    ) {
        val key = draftKey?.takeIf { it.isNotBlank() } ?: return
        if (attachments.isEmpty()) return
        stateLock.withLock {
            stagedUploadedAttachmentsByDraftKey[key] =
                (stagedUploadedAttachmentsByDraftKey[key].orEmpty() + attachments)
                    .distinctBy { attachment -> attachment.id }
        }
    }

    fun stageExternalShareDraft(
        draftKey: String?,
        text: String,
        attachments: List<SharedThreadComposerAttachment>,
        source: SharedThreadComposerExternalShareSource
    ): ExternalShareComposerDraftStageResult {
        val key = draftKey?.takeIf(String::isNotBlank)
            ?: return ExternalShareComposerDraftStageResult.Rejected(
                "external_share_composer_key_missing"
            )
        val result = stateLock.withLock {
            persistenceWriteLock.withLock {
                // External-share staging is a compound write: flush the latest ordinary draft first
                // (including any reply-thread fallback key sharing the same parent identity), then
                // merge the handoff without allowing a debounced save to overwrite it in between.
                flushPendingWriteLocked(key)
                persistence.recordForKey(key)
                    ?.let { targetRecord ->
                        pendingWritesByDraftKey.keys
                            .filter { pendingKey ->
                                pendingKey != key &&
                                    persistence.recordForKey(pendingKey)?.matchesSharedDraftIdentity(targetRecord) == true
                            }
                            .sorted()
                            .forEach(::flushPendingWriteLocked)
                    }
                persistence.stageExternalShare(key, text, attachments, source)
            }.also { result ->
                if (result is ExternalShareComposerDraftStageResult.Staged) {
                    refreshActiveDraftRecords(reason = "external_share_stage")
                }
            }
        }
        return result
    }

    /**
     * A link's draft preset (`?intent=dm&draft=hello`, web `AgentDmLinkIntent.tsx`): writes [text]
     * as [draftKey]'s draft only when that draft has no text yet, keeping its attachments; a draft
     * the person already typed is left as it is. True when it was written.
     */
    fun fillEmptyDraftText(draftKey: String?, text: String, serverId: String?): Boolean {
        val key = draftKey?.takeIf(String::isNotBlank) ?: return false
        val preset = text.trim().takeIf(String::isNotEmpty) ?: return false
        val written = stateLock.withLock {
            persistenceWriteLock.withLock {
                // Flush a pending typed-text write first so a draft typed a moment ago counts.
                flushPendingWriteLocked(key)
                val current = persistence.readWithReplyFallback(key)?.second
                if (current != null && current.text.isNotBlank()) {
                    false
                } else {
                    persistence.save(
                        key = key,
                        text = preset,
                        asTask = current?.asTask ?: false,
                        uploadedAttachments = current?.uploadedAttachments.orEmpty(),
                        externalShareSources = current?.externalShareSources.orEmpty(),
                        serverId = serverId?.trim()?.takeIf(String::isNotEmpty),
                    )
                    true
                }
            }.also { filled ->
                if (filled) refreshActiveDraftRecords(reason = "link_draft_preset")
            }
        }
        safeDiagnostics("thread_composer_link_draft_preset key=$key written=$written")
        return written
    }

    private fun isCurrentAccount(state: SharedThreadComposerDraftState): Boolean =
        stateLock.withLock { state.accountEpoch == accountEpoch }

    /**
     * The signed-in account changed (sign-out, session expiry, account or environment switch).
     * Every in-memory draft of the previous account is dropped, never flushed: pending debounced
     * writes, staged attachments, reply fallbacks.  Composers started before this call can no
     * longer write.  [rebind] switches the durable view to the successor while the slice is
     * frozen, and the shared active-draft projection is then re-read for the successor.
     */
    fun retireAccountSession(rebind: () -> Unit) {
        stateLock.withLock { changeWriteLogBurstByDraftKey.keys.toList() }.forEach(::endChangeWriteLogBurst)
        val cancelled = stateLock.withLock {
            accountEpoch += 1L
            val pending = pendingWritesByDraftKey.toMap()
            pending.keys.forEach(::advanceWriteGenerationLocked)
            pendingWritesByDraftKey.clear()
            lastChangeWriteAtMillisByDraftKey.clear()
            stagedUploadedAttachmentsByDraftKey.clear()
            fallbackDraftMigrationByCurrentKey.clear()
            persistenceWriteLock.withLock { rebind() }
            pending.values
        }
        cancelled.forEach { pending -> pending.cancellation?.cancel() }
        refreshActiveDraftRecords(reason = "account_changed")
        recordsKnown.value = true
        safeDiagnostics("thread_composer_draft_account_retired droppedPending=${cancelled.size}")
    }

    /**
     * The account binding is known (the first account of this process is bound, or nobody is signed
     * in): re-read the Drafts projection for it; from now on it is this device's answer.
     */
    fun refreshForAccountBinding() {
        refreshActiveDraftRecords(reason = "account_bound")
        recordsKnown.value = true
    }

    private fun consumeStagedUploadedAttachments(draftKey: String?): List<SharedThreadComposerAttachment> {
        val key = draftKey?.takeIf { it.isNotBlank() } ?: return emptyList()
        return stateLock.withLock { stagedUploadedAttachmentsByDraftKey.remove(key).orEmpty() }
    }

    private companion object {
        /**
         * Was a 250 ms trailing debounce, re-armed by every keystroke: a crash within 250 ms of
         * the last keystroke (or at any time during continuous typing) lost the newest text.
         */
        const val DefaultChangeWriteIntervalMillis = 40L
        /** Typed-text writes closer than this to the previous one log as one burst. */
        const val ChangeWriteLogQuietMillis = 2_000L
        val SharedActiveDraftRecordsState = MutableStateFlow(emptySet<SharedThreadComposerDraftRecord>())
    }
}

private fun SharedThreadComposerDraftState.hasPersistableThreadComposerDraft(): Boolean =
    seedText.isNotBlank() ||
        seedAsTask ||
        visiblePersistableThreadComposerDraftAttachments().isNotEmpty() ||
        externalShareSources.isNotEmpty()

private fun SharedThreadComposerDraftState.requiresComposerHostSync(
    previous: SharedThreadComposerDraftState
): Boolean =
    seedText != previous.seedText ||
        seedAsTask != previous.seedAsTask ||
        removedAttachmentIds != previous.removedAttachmentIds ||
        uploadedAttachments != previous.uploadedAttachments

private fun SharedThreadComposerDraftState.visibleSessionThreadComposerDraftAttachments(): List<SharedThreadComposerAttachment> =
    uploadedAttachments
        .filterNot { attachment -> attachment.id in removedAttachmentIds }
        .distinctBy { attachment -> attachment.id }

private fun normalizeThreadComposerAttachmentIdentityPart(value: String?): String? =
    value?.trim()?.takeIf { it.isNotBlank() }

private fun SharedThreadComposerAttachmentAdmission.normalized(): SharedThreadComposerAttachmentAdmission =
    copy(
        localAttachmentId = localAttachmentId.trim(),
        fileRef = normalizeThreadComposerAttachmentIdentityPart(fileRef),
        source = normalizeThreadComposerAttachmentIdentityPart(source),
        replacementAttachmentId =
            replacementAttachmentId.trim().ifBlank { localAttachmentId.trim() }
    )

private fun SharedThreadComposerAttachment.admissionIdentity(): SharedThreadComposerAttachmentAdmission =
    SharedThreadComposerAttachmentAdmission(
        localAttachmentId = id.trim(),
        generation = 0L,
        fileRef = normalizeThreadComposerAttachmentIdentityPart(fileRef),
        source = normalizeThreadComposerAttachmentIdentityPart(source),
        replacementAttachmentId = id.trim()
    )

private fun List<SharedThreadComposerAttachment>.areValidLocalAttachmentAdmissionInputs(): Boolean {
    if (isEmpty()) return false
    val ids = map { attachment -> attachment.id.trim() }
    return ids.all(String::isNotBlank) && ids.toSet().size == ids.size
}

private fun SharedThreadComposerDraftState.matchesAttachmentAdmission(
    admission: SharedThreadComposerAttachmentAdmission,
    requireUploading: Boolean = true
): Boolean {
    val normalized = admission.normalized()
    val id = normalized.localAttachmentId
    if (id.isBlank() || normalized.generation <= 0L) return false
    if (id in removedAttachmentIds) return false
    if (attachmentAdmissionsByLocalId[id]?.normalized() != normalized) return false
    val rows = uploadedAttachments.filter { attachment -> attachment.id == id }
    if (rows.size != 1) return false
    val row = rows.single()
    if (requireUploading && row.status != "uploading") return false
    return normalizeThreadComposerAttachmentIdentityPart(row.fileRef) == normalized.fileRef &&
        normalizeThreadComposerAttachmentIdentityPart(row.source) == normalized.source
}

/**
 * Validate the complete Gallery aggregate before deriving any visible/server projection.  This
 * intentionally returns false for a partially supplied witness: callers must either use the
 * legacy unbound intent (kept for old persisted/test fixtures) or provide every field of the
 * strict aggregate contract.
 */
private fun SharedThreadComposerDraftState.isAdmissibleUploadedAttachmentProjection(
    intent: SharedThreadComposerDraftIntent.AddUploadedAttachments
): Boolean {
    // Supplying any draft/ownership witness opts the callback into the strict aggregate
    // contract.  In particular, an expected draft key by itself must not silently fall back to
    // the legacy unbound reducer path: a caller which claims to fence a callback must provide the
    // complete admission, replacement-slot, and server-id maps or be rejected unchanged.
    val strict =
        intent.expectedDraftKey != null ||
            intent.expectedAdmissions.isNotEmpty() ||
            intent.expectedServerAttachmentIdsByLocalId.isNotEmpty() ||
            intent.expectedReplacementAttachmentIdsByLocalId.isNotEmpty()
    if (!strict) return true

    val expectedKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey) ?: return false
    if (normalizeThreadAttachmentUploadDraftKey(draftKey) != expectedKey) return false

    val expectedAdmissions =
        intent.expectedAdmissions
            .mapKeys { (id, _) -> id.trim() }
            .mapValues { (_, admission) -> admission.normalized() }
    if (
        expectedAdmissions.isEmpty() ||
            expectedAdmissions.keys.any(String::isBlank) ||
            expectedAdmissions.keys.size != intent.expectedAdmissions.size
    ) {
        return false
    }
    val replacedAttachmentIds = intent.replacedAttachmentIds.map(String::trim).filter(String::isNotBlank).toSet()
    if (
        replacedAttachmentIds != expectedAdmissions.keys ||
            replacedAttachmentIds.size != intent.replacedAttachmentIds.size
    ) {
        return false
    }
    if (
        expectedAdmissions.any { (id, admission) ->
            admission.localAttachmentId != id || !matchesAttachmentAdmission(admission)
        } ||
            expectedAdmissions.values.map { admission -> admission.generation }.toSet().size !=
                expectedAdmissions.size
    ) {
        return false
    }

    val expectedServerByLocal =
        intent.expectedServerAttachmentIdsByLocalId
            .mapKeys { (id, _) -> id.trim() }
            .mapValues { (_, ids) -> ids.map(String::trim).toSet() }
    if (
        expectedServerByLocal.keys != expectedAdmissions.keys ||
            expectedServerByLocal.size != intent.expectedServerAttachmentIdsByLocalId.size ||
            expectedServerByLocal.values.any { ids -> ids.isEmpty() || ids.any(String::isBlank) } ||
            intent.expectedServerAttachmentIdsByLocalId.any { (id, ids) ->
                expectedServerByLocal[id.trim()]?.size != ids.size
            }
    ) return false

    // The replacement slot is a separate identity from the admitted local id.  Ordinary picker
    // uploads replace their local placeholder; editor uploads replace the pre-existing remote
    // row which opened the editor.  Carry the exact slot in the witness instead of deriving it
    // from the local id, otherwise a valid editor completion is indistinguishable from a stale
    // callback (and an incorrect remote slot could silently overwrite a sibling).
    val expectedReplacementByLocal =
        intent.expectedReplacementAttachmentIdsByLocalId
            .mapKeys { (id, _) -> id.trim() }
            .mapValues { (_, slot) -> slot.trim() }
    if (
        expectedReplacementByLocal.keys != expectedAdmissions.keys ||
            expectedReplacementByLocal.size != intent.expectedReplacementAttachmentIdsByLocalId.size ||
            expectedReplacementByLocal.values.any(String::isBlank) ||
            expectedReplacementByLocal.values.toSet().size != expectedReplacementByLocal.size
    ) {
        return false
    }
    if (
        expectedAdmissions.any { (localId, admission) ->
            admission.normalized().let { normalized ->
                normalized.replacementAttachmentId != expectedReplacementByLocal.getValue(localId)
            }
        }
    ) {
        return false
    }

    val outputIds = intent.attachments.map { attachment -> attachment.id.trim() }
    if (outputIds.any(String::isBlank) || outputIds.toSet().size != outputIds.size) return false
    if (outputIds.toSet().intersect(expectedAdmissions.keys).isNotEmpty()) return false
    val expectedOutputIds = expectedServerByLocal.values.flatten()
    if (expectedOutputIds.toSet().size != expectedOutputIds.size || expectedOutputIds.toSet() != outputIds.toSet()) {
        return false
    }
    if (
        intent.attachments.any { attachment ->
            attachment.status != "ready" || attachment.errorCode != null
        }
    ) {
        return false
    }

    val replacementMap =
        intent.replacedAttachmentIdsByUploadedId
            .mapKeys { (id, _) -> id.trim() }
            .mapValues { (_, slot) -> slot.trim() }
    if (
        replacementMap.keys != outputIds.toSet() ||
            replacementMap.size != intent.replacedAttachmentIdsByUploadedId.size ||
            replacementMap.values.any(String::isBlank)
    ) {
        return false
    }

    val currentIds = uploadedAttachments.map { attachment -> attachment.id.trim() }
    if (
        currentIds.any(String::isBlank) ||
            currentIds.toSet().size != currentIds.size ||
            outputIds.toSet().intersect(currentIds.toSet()).isNotEmpty()
    ) {
        return false
    }
    val currentIdSet = currentIds.toSet()
    val removedIds = removedAttachmentIds.map(String::trim).toSet()
    val expectedReplacementSlots = expectedReplacementByLocal.values.toSet()
    // The mapping must describe exactly one target slot per admitted local row.  This rejects a
    // stale/forged extra slot while still allowing several server receipts to replace one local
    // row (the legitimate multi-result case).
    if (replacementMap.values.toSet() != expectedReplacementSlots) return false
    expectedAdmissions.keys.forEach { localId ->
        val expectedReplacementSlot = expectedReplacementByLocal.getValue(localId)
        val slotIsOwnLocal = expectedReplacementSlot == localId
        // A remote editor slot must be a current row.  A local slot is the exact admitted row;
        // another admitted local row is never a valid target for this one.
        if (
            expectedReplacementSlot in removedIds ||
                (!slotIsOwnLocal && expectedReplacementSlot in expectedAdmissions.keys) ||
                (slotIsOwnLocal && expectedReplacementSlot !in expectedAdmissions.keys) ||
                (!slotIsOwnLocal && expectedReplacementSlot !in currentIdSet) ||
                (!slotIsOwnLocal && currentIdSet.count { it == expectedReplacementSlot } != 1)
        ) {
            return false
        }
        val mappedOutputIds =
            replacementMap
                .filterValues { slot -> slot == expectedReplacementSlot }
                .keys
                .toSet()
        if (mappedOutputIds != expectedServerByLocal.getValue(localId)) return false
    }
    return true
}

internal const val ThreadComposerUploadInterruptedErrorCode = "upload_interrupted"
internal const val ThreadComposerAttachmentStatusRemoving = "removing"
internal const val ThreadComposerAttachmentStatusDiscardFailed = "discard_failed"
internal const val ThreadComposerAttachmentDiscardFailedErrorCode = "discard_attachment_failed"

/**
 * Whether [this] row represents a completed server draft attachment reservation
 * (`DELETE /api/attachments/:id/draft`, botiverse/slock #17244) rather than an in-flight or failed
 * local upload placeholder (`picked-...`, `queued`, `uploading`, `failed`).
 */
internal fun SharedThreadComposerAttachment.isCompletedServerDraftAttachment(): Boolean {
    val normalizedId = id.trim()
    if (normalizedId.isBlank() || normalizedId.startsWith("picked-")) return false
    return status == "ready" ||
        status == ThreadComposerAttachmentStatusRemoving ||
        status == ThreadComposerAttachmentStatusDiscardFailed
}

/**
 * Local rows still shown as uploading that nothing can finish any more.  Every upload attempt
 * publishes progress, success and failure against the admission minted by `AddLocalAttachments`
 * in this store; a row without one (restored from the durable draft after the page was
 * recreated, or kept across a remount with another composer instance) can never leave
 * "uploading"/"queued", and it blocks sending.  A queued External Share row is excluded: it is
 * uploaded on Send, by design.
 */
internal fun SharedThreadComposerDraftState.orphanedThreadComposerUploadIds(): Set<String> =
    uploadedAttachments
        .asSequence()
        .filter { attachment -> attachment.id.isNotBlank() && attachment.id !in removedAttachmentIds }
        .filter { attachment -> attachment.status == "uploading" || attachment.status == "queued" }
        .filterNot { attachment -> attachment.source == "external_share" && attachment.status == "queued" }
        .filter { attachment -> attachment.id !in attachmentAdmissionsByLocalId }
        .map { attachment -> attachment.id }
        .toSet()

/** Completed draft rows restored as `removing` whose process-owned discard is no longer running. */
internal fun SharedThreadComposerDraftState.orphanedThreadComposerDiscardIds(): Set<String> =
    uploadedAttachments
        .asSequence()
        .filter { attachment -> attachment.id.isNotBlank() && attachment.id !in removedAttachmentIds }
        .filter { attachment -> attachment.status == ThreadComposerAttachmentStatusRemoving }
        .map { attachment -> attachment.id }
        .toSet()

private fun SharedThreadComposerDraftState.isAdmissibleAttachmentFailure(
    intent: SharedThreadComposerDraftIntent.MarkAttachmentsFailed
): Boolean {
    val strict = intent.expectedDraftKey != null || intent.expectedAdmissions.isNotEmpty()
    if (!strict) return true
    val expectedKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey) ?: return false
    if (normalizeThreadAttachmentUploadDraftKey(draftKey) != expectedKey) return false
    val admissions = intent.expectedAdmissions.mapKeys { (id, _) -> id.trim() }
    val ids = intent.attachmentIds.map(String::trim).filter(String::isNotBlank).toSet()
    if (ids.isEmpty() || ids != admissions.keys || admissions.keys.size != intent.expectedAdmissions.size) return false
    return admissions.all { (id, admission) ->
        admission.localAttachmentId.trim() == id && matchesAttachmentAdmission(admission)
    }
}

private fun SharedThreadComposerDraftState.isAdmissibleAttachmentProgress(
    intent: SharedThreadComposerDraftIntent.UpdateAttachmentUploadProgress
): Boolean {
    val strict = intent.expectedDraftKey != null || intent.expectedAdmission != null
    if (!strict) return true
    val expectedKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey) ?: return false
    if (normalizeThreadAttachmentUploadDraftKey(draftKey) != expectedKey) return false
    val admission = intent.expectedAdmission ?: return false
    return admission.localAttachmentId.trim() == intent.attachmentId.trim() &&
        matchesAttachmentAdmission(admission)
}

private fun SharedThreadComposerDraftState.isAdmissibleAttachmentCompressionProgress(
    intent: SharedThreadComposerDraftIntent.UpdateAttachmentCompressionProgress
): Boolean {
    val strict = intent.expectedDraftKey != null || intent.expectedAdmission != null
    if (!strict) return true
    val expectedKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey) ?: return false
    if (normalizeThreadAttachmentUploadDraftKey(draftKey) != expectedKey) return false
    val admission = intent.expectedAdmission ?: return false
    return admission.localAttachmentId.trim() == intent.attachmentId.trim() &&
        matchesAttachmentAdmission(admission)
}

private fun SharedThreadComposerDraftIntent.toThreadComposerDraftIntentDiagnosticsLabel(): String =
    when (this) {
        is SharedThreadComposerDraftIntent.Start -> "Start"
        is SharedThreadComposerDraftIntent.SetServerId -> "SetServerId"
        is SharedThreadComposerDraftIntent.Change -> "Change"
        is SharedThreadComposerDraftIntent.SetOriginalImage -> "SetOriginalImage"
        is SharedThreadComposerDraftIntent.InsertMention -> "InsertMention"
        is SharedThreadComposerDraftIntent.SelectMention -> "SelectMention"
        is SharedThreadComposerDraftIntent.SyncWrittenMentions -> "SyncWrittenMentions"
        is SharedThreadComposerDraftIntent.AppendQuote -> "AppendQuote"
        SharedThreadComposerDraftIntent.RequestFocus -> "RequestFocus"
        is SharedThreadComposerDraftIntent.RequestDeferredFocus -> "RequestDeferredFocus"
        SharedThreadComposerDraftIntent.Flush -> "Flush"
        is SharedThreadComposerDraftIntent.BeginSend -> "BeginSend"
        is SharedThreadComposerDraftIntent.RestoreAfterFailure -> "RestoreAfterFailure"
        is SharedThreadComposerDraftIntent.ReplaceDraftText -> "ReplaceDraftText"
        is SharedThreadComposerDraftIntent.CompleteInlineSendFailure -> "CompleteInlineSendFailure"
        is SharedThreadComposerDraftIntent.CompleteSend -> "CompleteSend"
        is SharedThreadComposerDraftIntent.ApplyPendingMentionActions -> "ApplyPendingMentionActions"
        is SharedThreadComposerDraftIntent.DismissMentionAction -> "DismissMentionAction"
        is SharedThreadComposerDraftIntent.BeginMentionAction -> "BeginMentionAction"
        is SharedThreadComposerDraftIntent.BeginMentionActionBatch -> "BeginMentionActionBatch"
        is SharedThreadComposerDraftIntent.FinishMentionAction -> "FinishMentionAction"
        is SharedThreadComposerDraftIntent.FinishMentionActionBatch -> "FinishMentionActionBatch"
        SharedThreadComposerDraftIntent.ClearMentionActionNotice -> "ClearMentionActionNotice"
        SharedThreadComposerDraftIntent.DismissUnresolvedMentions -> "DismissUnresolvedMentions"
        SharedThreadComposerDraftIntent.DismissDeliveryWarnings -> "DismissDeliveryWarnings"
        is SharedThreadComposerDraftIntent.MarkMentionActionRemoving -> "MarkMentionActionRemoving"
        is SharedThreadComposerDraftIntent.RemoveMentionAction -> "RemoveMentionAction"
        is SharedThreadComposerDraftIntent.AddUploadedAttachments -> "AddUploadedAttachments"
        is SharedThreadComposerDraftIntent.AddLocalAttachments -> "AddLocalAttachments"
        is SharedThreadComposerDraftIntent.MarkAttachmentsFailed -> "MarkAttachmentsFailed"
        is SharedThreadComposerDraftIntent.MarkOrphanedAttachmentsInterrupted -> "MarkOrphanedAttachmentsInterrupted"
        is SharedThreadComposerDraftIntent.MarkAttachmentRemoving -> "MarkAttachmentRemoving"
        is SharedThreadComposerDraftIntent.MarkAttachmentDiscardFailed -> "MarkAttachmentDiscardFailed"
        is SharedThreadComposerDraftIntent.MarkOrphanedDiscardsFailed -> "MarkOrphanedDiscardsFailed"
        is SharedThreadComposerDraftIntent.UpdateAttachmentUploadProgress -> "UpdateAttachmentUploadProgress"
        is SharedThreadComposerDraftIntent.UpdateAttachmentCompressionProgress -> "UpdateAttachmentCompressionProgress"
        is SharedThreadComposerDraftIntent.RemoveAttachment -> "RemoveAttachment"
        is SharedThreadComposerDraftIntent.RetryAttachment -> "RetryAttachment"
        is SharedThreadComposerDraftIntent.ReorderAttachments -> "ReorderAttachments"
        is SharedThreadComposerDraftIntent.SetSendOriginalVideo -> "SetSendOriginalVideo"
    }

internal fun Set<SharedThreadComposerDraftRecord>.toThreadComposerDraftDiagnosticsSummary(): String =
    sortedWith(
        compareBy<SharedThreadComposerDraftRecord> { it.sendChannelId }
            .thenBy { it.parentMessageId.orEmpty() }
            .thenBy { it.mentionChannelId.orEmpty() }
            .thenBy { it.key }
    ).joinToString(separator = ",") { record ->
        "send=${record.sendChannelId};parent=${record.parentMessageId ?: "_"};mention=${record.mentionChannelId ?: "_"}"
    }

internal sealed interface SharedThreadComposerDraftIntent {
    data class Start(
        val composer: RaftThreadComposerPayload,
        val draftKey: String? = null,
        val serverId: String? = null,
    ) : SharedThreadComposerDraftIntent
    data class SetServerId(val serverId: String) : SharedThreadComposerDraftIntent
    data class Change(
        val seedText: String? = null,
        val seedAsTask: Boolean? = null,
        val composingRange: TextRange? = null,
    ) : SharedThreadComposerDraftIntent
    data class SetOriginalImage(val enabled: Boolean) : SharedThreadComposerDraftIntent
    data class InsertMention(val handle: String) : SharedThreadComposerDraftIntent
    /** A person, agent or Slack participant picked for an `@handle` that is already in the text. */
    data class SelectMention(val mention: ThreadSendMessageMention) : SharedThreadComposerDraftIntent
    /** Reconciles typed/pasted/restored mentions and prunes prefix-overlapped handles under `mention_nicknames_v0`. */
    data class SyncWrittenMentions(
        val add: List<ThreadSendMessageMention> = emptyList(),
        val allHandles: Set<String> = emptySet(),
        val composingRange: TextRange? = null,
    ) : SharedThreadComposerDraftIntent
    /** Appends a Markdown quote after the current draft (Reply on a partial text selection). */
    data class AppendQuote(val quote: String) : SharedThreadComposerDraftIntent
    /** Put the caret in the composer and raise the IME (explicit user action or keyboard handoff return). */
    data object RequestFocus : SharedThreadComposerDraftIntent
    /** Deferred post-async focus request (e.g. after image edit compress+upload) gated by a pre-captured coordinator ticket. */
    data class RequestDeferredFocus(val ticket: RaftFocusTicket) : SharedThreadComposerDraftIntent
    data object Flush : SharedThreadComposerDraftIntent
    data object BeginSend : SharedThreadComposerDraftIntent
    data class RestoreAfterFailure(
        val seedText: String,
        val seedAsTask: Boolean,
        val failureLabel: String,
        /** The failed send's own mention list, restored as-is (never re-resolved by name). */
        val structuredMentions: List<ThreadSendMessageMention> = emptyList(),
    ) : SharedThreadComposerDraftIntent
    data object CompleteInlineSendFailure : SharedThreadComposerDraftIntent
    /**
     * Replaces the whole draft text (message edit, `#proj-mobile:#523`: the message's text goes in
     * when an edit starts, the earlier draft comes back when it ends) and puts the caret in the
     * composer. Dropped by the editor if the person typed since [SharedThreadComposerDraftState.seedText].
     */
    data class ReplaceDraftText(val text: String, val focus: Boolean = true) : SharedThreadComposerDraftIntent
    data class CompleteSend(
        val pendingMentionActions: List<RaftPendingMentionActionItem> = emptyList(),
        val unresolvedMentionHandles: List<String> = emptyList(),
        val deliveryWarnings: List<RaftMessageDeliveryWarning> = emptyList(),
    ) : SharedThreadComposerDraftIntent
    data class ApplyPendingMentionActions(
        val pendingMentionActions: List<RaftPendingMentionActionItem> = emptyList(),
        val unresolvedMentionHandles: List<String> = emptyList(),
        val deliveryWarnings: List<RaftMessageDeliveryWarning> = emptyList(),
    ) : SharedThreadComposerDraftIntent
    /** The × of the "Not notified" banner (web `dismissUnresolvedMentionWarning`). */
    data object DismissUnresolvedMentions : SharedThreadComposerDraftIntent
    /** The × of the DM delivery-warning banner (web `dismissDeliveryWarning`). */
    data object DismissDeliveryWarnings : SharedThreadComposerDraftIntent
    data class DismissMentionAction(val resolutionId: String) : SharedThreadComposerDraftIntent
    data class BeginMentionAction(
        val resolutionId: String,
        val state: String
    ) : SharedThreadComposerDraftIntent
    data class BeginMentionActionBatch(
        val resolutionIds: List<String>
    ) : SharedThreadComposerDraftIntent
    data class FinishMentionAction(
        val resolutionId: String,
        val notice: String,
        val delivered: Boolean,
        val state: String
    ) : SharedThreadComposerDraftIntent
    data class FinishMentionActionBatch(
        val requestedIds: List<String>,
        val deliveredIds: Set<String>,
        val noticeTitle: String?,
        val notice: String?
    ) : SharedThreadComposerDraftIntent
    data object ClearMentionActionNotice : SharedThreadComposerDraftIntent
    data class MarkMentionActionRemoving(val resolutionId: String) : SharedThreadComposerDraftIntent
    data class RemoveMentionAction(val resolutionId: String) : SharedThreadComposerDraftIntent
    data class AddUploadedAttachments(
        val attachments: List<SharedThreadComposerAttachment>,
        val replacedAttachmentIds: Set<String> = emptySet(),
        val replacedAttachmentIdsByUploadedId: Map<String, String> = emptyMap(),
        /** Reject a late upload callback after the mounted composer moved to another draft. */
        val expectedDraftKey: String? = null,
        /**
         * Optional serialized ownership witness.  When present, the reducer treats this as a
         * strict aggregate commit: every expected local row, generation, fileRef/source pair and
         * local -> server mapping must still match, or the whole intent is rejected unchanged.
        */
        val expectedAdmissions: Map<String, SharedThreadComposerAttachmentAdmission> = emptyMap(),
        val expectedServerAttachmentIdsByLocalId: Map<String, Set<String>> = emptyMap(),
        /** Exact target slot for each admitted local row (local placeholder or remote editor row). */
        val expectedReplacementAttachmentIdsByLocalId: Map<String, String> = emptyMap()
    ) : SharedThreadComposerDraftIntent
    data class AddLocalAttachments(
        val attachments: List<SharedThreadComposerAttachment>,
        /** Reject a picker result which arrived after the mounted composer changed drafts. */
        val expectedDraftKey: String? = null,
        /** Exact local/remote replacement slot for every admitted local row. */
        val replacementAttachmentIdsByLocalId: Map<String, String> = emptyMap()
    ) : SharedThreadComposerDraftIntent
    data class MarkAttachmentsFailed(
        val attachmentIds: Set<String>,
        val errorCode: String,
        /** Scope failure marking to the draft which owned the upload attempt. */
        val expectedDraftKey: String? = null,
        /** Scope failure marking to the exact local-row generations that failed. */
        val expectedAdmissions: Map<String, SharedThreadComposerAttachmentAdmission> = emptyMap()
    ) : SharedThreadComposerDraftIntent
    /**
     * Fail rows of [expectedDraftKey] that no upload attempt can ever finish (see
     * [orphanedThreadComposerUploadIds]): the reducer re-checks each id, so a row admitted by a
     * new attempt in the meantime is left alone.
     */
    data class MarkOrphanedAttachmentsInterrupted(
        val attachmentIds: Set<String>,
        val expectedDraftKey: String
    ) : SharedThreadComposerDraftIntent
    /** Mark a completed draft attachment as `removing` while `DELETE /api/attachments/:id/draft` is in flight. */
    data class MarkAttachmentRemoving(
        val id: String,
        val expectedDraftKey: String? = null,
    ) : SharedThreadComposerDraftIntent
    /** Retain a completed draft attachment in `discard_failed` (blocking Send) when discard fails so Remove retries it. */
    data class MarkAttachmentDiscardFailed(
        val id: String,
        val errorCode: String = ThreadComposerAttachmentDiscardFailedErrorCode,
        val expectedDraftKey: String? = null,
    ) : SharedThreadComposerDraftIntent
    /** Recover persisted `removing` rows that have no live discard attempt into `discard_failed`. */
    data class MarkOrphanedDiscardsFailed(
        val attachmentIds: Set<String>,
        val expectedDraftKey: String,
    ) : SharedThreadComposerDraftIntent
    /** The upload attempt's meter state ([transfer]), published by the attempt that owns the meter. */
    data class UpdateAttachmentUploadProgress(
        val attachmentId: String,
        val transfer: RaftTransferProgress,
        /** Scope progress to the draft and local-row generation which emitted it. */
        val expectedDraftKey: String? = null,
        val expectedAdmission: SharedThreadComposerAttachmentAdmission? = null
    ) : SharedThreadComposerDraftIntent
    /** Client-side video compression state before upload starts; null clears the compression phase. */
    data class UpdateAttachmentCompressionProgress(
        val attachmentId: String,
        val compressionProgress: build.raft.app.data.VideoCompressionUiProgress?,
        val expectedDraftKey: String? = null,
        val expectedAdmission: SharedThreadComposerAttachmentAdmission? = null,
    ) : SharedThreadComposerDraftIntent
    data class RemoveAttachment(
        val id: String,
        val expectedDraftKey: String? = null,
    ) : SharedThreadComposerDraftIntent
    data class RetryAttachment(val id: String) : SharedThreadComposerDraftIntent
    /**
     * The tray's tiles dragged (or moved by a screen reader) into [orderedIds] (web MessageInput
     * `handleAttachmentDragEnd`: `arrayMove` of `pendingFiles`, whose order is the send's
     * `attachmentIds`). Uploading and failed tiles move too.
     */
    data class ReorderAttachments(val orderedIds: List<String>) : SharedThreadComposerDraftIntent
    /** "Send original" flipped for every draft video (see [withSendOriginalVideo]). */
    data class SetSendOriginalVideo(
        val enabled: Boolean,
        /** Row id -> the new local id its upload restarts under ([originalVideoRestarts]). */
        val restartIdsByAttachmentId: Map<String, String>,
        val expectedDraftKey: String,
    ) : SharedThreadComposerDraftIntent
}

internal class SharedThreadComposerDraftStore(
    persistSlices: List<MviPersistSlice<SharedThreadComposerDraftState, SharedThreadComposerDraftIntent>> = emptyList(),
    scope: CoroutineScope = CoroutineScope(EmptyCoroutineContext)
) {
    private val runtime =
        MviStoreRuntime(
            initialState = SharedThreadComposerDraftState(),
            scope = scope,
            reduce = ::reduce,
            persistSlices = persistSlices,
            reducerLock =
                persistSlices
                    .firstNotNullOfOrNull { slice ->
                        (slice as? SharedThreadComposerDraftPersistSlice)?.transitionAdmissionLock
                    }
                    ?: reentrantLock()
        )
    val state: StateFlow<SharedThreadComposerDraftState> = runtime.state

    fun dispatch(intent: SharedThreadComposerDraftIntent) {
        runtime.accept(intent)
    }

    /**
     * Synchronous serialized admission used by callbacks which already run on an upload
     * publication lane.  Unlike [dispatch], this returns the reducer's acceptance bit so an
     * external-resource owner can retire its local handle only after the projection was accepted.
     */
    fun accept(intent: SharedThreadComposerDraftIntent): Boolean = runtime.accept(intent)

    /** Exact post-transition snapshot for synchronous upload publication callbacks. */
    fun acceptWithState(
        intent: SharedThreadComposerDraftIntent
    ): MviDispatchReceipt<SharedThreadComposerDraftState> = runtime.acceptWithState(intent)

    /**
     * Admit an intent through the serialized reducer lane and return the post-transition
     * snapshot.  External-resource owners (Gallery direct-upload sessions in particular) must
     * use this receipt instead of treating [dispatch] as proof that a projection was accepted.
     */
    suspend fun acceptQueued(
        intent: SharedThreadComposerDraftIntent
    ): MviDispatchReceipt<SharedThreadComposerDraftState> =
        runtime.acceptQueuedWithState(intent)

    private fun reduce(
        current: SharedThreadComposerDraftState,
        intent: SharedThreadComposerDraftIntent
    ): SharedThreadComposerDraftState =
        when (intent) {
            is SharedThreadComposerDraftIntent.Start -> {
                val nextDraftKey = intent.draftKey?.takeIf { it.isNotBlank() }
                val sameSession =
                    current.instanceId == intent.composer.instanceId &&
                        current.draftKey == nextDraftKey
                val nextServerId =
                    intent.serverId?.trim()?.takeIf { it.isNotBlank() }
                        ?: if (sameSession) current.serverId else null
                val replaceMountedEditor =
                    sameSession &&
                        (current.seedText != intent.composer.seedText || current.seedAsTask != intent.composer.seedAsTask)
                val commandId =
                    when {
                        replaceMountedEditor -> current.editorCommandNonce + 1
                        sameSession -> current.editorCommandNonce
                        else -> 0
                    }
                SharedThreadComposerDraftState(
                    instanceId = intent.composer.instanceId,
                    draftKey = nextDraftKey,
                    serverId = nextServerId,
                    seedText = intent.composer.seedText,
                    seedAsTask = intent.composer.seedAsTask,
                    // This preference belongs to the mounted composer session. A remount of the
                    // same instance keeps the user's choice; a new instance starts compressed.
                    originalImage = if (sameSession) current.originalImage else false,
                    // Keep the monotonic counter across a remount so a reused draft key cannot
                    // recreate an old admission generation.  The active witness map belongs to
                    // the mounted session and is retained only for the exact same instance/key.
                    nextAttachmentAdmissionGeneration = current.nextAttachmentAdmissionGeneration,
                    attachmentAdmissionsByLocalId =
                        if (sameSession) current.attachmentAdmissionsByLocalId else emptyMap(),
                    syncNonce = intent.composer.syncNonce,
                    editorCommandNonce = commandId,
                    editorCommand =
                        if (replaceMountedEditor) {
                            ThreadComposerEditorCommand(
                                id = commandId,
                                kind = ThreadComposerEditorCommandKind.Replace,
                                text = intent.composer.seedText,
                                asTask = intent.composer.seedAsTask,
                                expectedText = current.seedText,
                                expectedAsTask = current.seedAsTask,
                            )
                        } else if (sameSession) {
                            current.editorCommand
                        } else {
                            null
                        },
                    focusRequestNonce = intent.composer.focusRequestNonce,
                    focusRequestMeta = intent.composer.focusRequestMeta,
                )
            }
            is SharedThreadComposerDraftIntent.SetServerId -> {
                val normalized = intent.serverId.trim().takeIf { it.isNotBlank() }
                if (normalized == null || current.serverId == normalized) {
                    current
                } else {
                    current.copy(serverId = normalized)
                }
            }
            is SharedThreadComposerDraftIntent.Change ->
                (intent.seedText ?: current.seedText).let { nextText ->
                    current.copy(
                        seedText = nextText,
                        seedAsTask = intent.seedAsTask ?: current.seedAsTask,
                        // Deleting a picked `@handle` drops its structured mention (web
                        // `setSelectedMentions(prev.filter(mentionStillAppears))`), while an active
                        // IME composing span immediately after `@handle` preserves it until commit.
                        structuredMentions =
                            current.structuredMentions.visibleStructuredMentionsIn(nextText, intent.composingRange),
                        sending = false,
                        failureLabel = null,
                        externalShareSources =
                            if (
                                nextText.isBlank() &&
                                current.visibleSessionThreadComposerDraftAttachments().none { attachment ->
                                    attachment.source == "external_share"
                                }
                            ) {
                                emptyList()
                            } else {
                                current.externalShareSources
                            }
                    )
                }
            is SharedThreadComposerDraftIntent.SetOriginalImage ->
                current.copy(originalImage = intent.enabled)
            is SharedThreadComposerDraftIntent.SelectMention ->
                if (
                    intent.mention in current.structuredMentions ||
                    !composerStructuredMentionStillAppears(current.seedText, intent.mention.name)
                ) {
                    current
                } else {
                    // web `setSelectedMentions(prev => [...prev.filter(m => m.name !== picked.name), picked])`:
                    // the latest pick for a handle wins (a person, then the same-named agent).
                    current.copy(
                        structuredMentions =
                            current.structuredMentions.filterNot { it.name == intent.mention.name } + intent.mention
                    )
                }
            is SharedThreadComposerDraftIntent.SyncWrittenMentions -> {
                val merged =
                    if (intent.add.isEmpty()) {
                        current.structuredMentions
                    } else {
                        val existingNames = current.structuredMentions.mapTo(HashSet()) { it.name }
                        val toAdd = intent.add.filter { it.name !in existingNames }
                        if (toAdd.isEmpty()) current.structuredMentions else current.structuredMentions + toAdd
                    }
                val visible =
                    if (intent.allHandles.isNotEmpty()) {
                        merged.filter { mention ->
                            composerMentionPlaces(
                                current.seedText,
                                listOf(mention.name),
                                intent.allHandles,
                                intent.composingRange,
                            ).isNotEmpty()
                        }
                    } else {
                        merged.visibleStructuredMentionsIn(current.seedText, intent.composingRange)
                    }
                if (visible == current.structuredMentions) current else current.copy(structuredMentions = visible)
            }
            is SharedThreadComposerDraftIntent.InsertMention ->
                current.copy(
                    seedText = current.seedText.withInsertedThreadMention(intent.handle),
                    syncNonce = current.syncNonce + 1,
                    editorCommandNonce = current.editorCommandNonce + 1,
                    editorCommand =
                        ThreadComposerEditorCommand(
                            id = current.editorCommandNonce + 1,
                            kind = ThreadComposerEditorCommandKind.Replace,
                            text = current.seedText.withInsertedThreadMention(intent.handle),
                            asTask = current.seedAsTask,
                            expectedText = current.seedText,
                            expectedAsTask = current.seedAsTask,
                            edit = ThreadComposerDraftEdit.InsertMention(intent.handle),
                        ),
                    focusRequestNonce = current.focusRequestNonce + 1,
                    focusRequestMeta =
                        ThreadComposerFocusRequestMeta(
                            source = RaftFocusRequestSource.User("select_mention"),
                            keyboardMode = ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard,
                        ),
                    sending = false,
                    failureLabel = null
                )
            is SharedThreadComposerDraftIntent.AppendQuote -> {
                val nextText = appendThreadQuoteToComposer(current.seedText, intent.quote)
                if (nextText == current.seedText) {
                    current
                } else {
                    current.copy(
                        seedText = nextText,
                        syncNonce = current.syncNonce + 1,
                        editorCommandNonce = current.editorCommandNonce + 1,
                        editorCommand =
                            ThreadComposerEditorCommand(
                                id = current.editorCommandNonce + 1,
                                kind = ThreadComposerEditorCommandKind.Replace,
                                text = nextText,
                                asTask = current.seedAsTask,
                                expectedText = current.seedText,
                                expectedAsTask = current.seedAsTask,
                                edit = ThreadComposerDraftEdit.AppendQuote(intent.quote),
                            ),
                        // Select Text > Quote: the reader goes on typing under the quote.
                        focusRequestNonce = current.focusRequestNonce + 1,
                        focusRequestMeta =
                            ThreadComposerFocusRequestMeta(
                                source = RaftFocusRequestSource.User("append_quote"),
                                keyboardMode = ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard,
                            ),
                        sending = false,
                        failureLabel = null
                    )
                }
            }
            SharedThreadComposerDraftIntent.RequestFocus ->
                current.copy(
                    focusRequestNonce = current.focusRequestNonce + 1,
                    focusRequestMeta =
                        ThreadComposerFocusRequestMeta(
                            source = RaftFocusRequestSource.User("request_focus"),
                            keyboardMode = ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard,
                        ),
                )
            is SharedThreadComposerDraftIntent.RequestDeferredFocus ->
                current.copy(
                    focusRequestNonce = current.focusRequestNonce + 1,
                    focusRequestMeta =
                        ThreadComposerFocusRequestMeta(
                            source = intent.ticket.source,
                            keyboardMode = ThreadComposerFocusRequestKeyboardMode.FocusOnly,
                            deferredTicket = intent.ticket,
                        ),
                )
            SharedThreadComposerDraftIntent.Flush ->
                current.copy(persistBoundaryNonce = current.persistBoundaryNonce + 1)
            SharedThreadComposerDraftIntent.BeginSend ->
                current.copy(
                    seedText = "",
                    seedAsTask = false,
                    syncNonce = current.syncNonce + 1,
                    editorCommandNonce = current.editorCommandNonce + 1,
                    editorCommand =
                        ThreadComposerEditorCommand(
                            id = current.editorCommandNonce + 1,
                            kind = ThreadComposerEditorCommandKind.Clear,
                            expectedText = current.seedText,
                            expectedAsTask = current.seedAsTask,
                        ),
                    // Sending clears the current value, but it remains an active composer
                    // interaction. Reassert focus at the same synchronous boundary so a send
                    // click cannot turn the host clear into an editor blur/IME dismissal. Do not
                    // defer this to CompleteSend: that callback may arrive after the user has
                    // deliberately tapped outside the composer.
                    focusRequestNonce = current.focusRequestNonce + 1,
                    focusRequestMeta =
                        ThreadComposerFocusRequestMeta(
                            source = RaftFocusRequestSource.User("begin_send"),
                            keyboardMode = ThreadComposerFocusRequestKeyboardMode.KeepOpenKeyboardOnly,
                        ),
                    sending = true,
                    failureLabel = null,
                    structuredMentions = emptyList(),
                    // Keep the choice until the send attempt reaches a terminal completion.
                    originalImage = current.originalImage,
                    removedAttachmentIds = emptySet(),
                    uploadedAttachments = emptyList(),
                    attachmentAdmissionsByLocalId = emptyMap(),
                    externalShareSources = emptyList(),
                    // web MessageInput: `setUnresolvedMentionHandles([])` and `setDeliveryWarnings([])` as a send starts.
                    unresolvedMentionHandles = emptyList(),
                    deliveryWarnings = emptyList(),
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = null,
                    mentionActionStates = emptyMap(),
                    removingMentionActionIds = emptySet(),
                    executingMentionActionIds = emptySet(),
                    executingMentionActionStates = emptyMap()
                )
            is SharedThreadComposerDraftIntent.RestoreAfterFailure ->
                current.copy(
                    seedText = intent.seedText,
                    seedAsTask = intent.seedAsTask,
                    structuredMentions = intent.structuredMentions.visibleStructuredMentionsIn(intent.seedText),
                    syncNonce = current.syncNonce + 1,
                    editorCommandNonce = current.editorCommandNonce + 1,
                    editorCommand =
                        ThreadComposerEditorCommand(
                            id = current.editorCommandNonce + 1,
                            kind = ThreadComposerEditorCommandKind.Replace,
                            text = intent.seedText,
                            asTask = intent.seedAsTask,
                            expectedText = current.seedText,
                            expectedAsTask = current.seedAsTask,
                        ),
                    sending = false,
                    failureLabel = intent.failureLabel
                )
            is SharedThreadComposerDraftIntent.ReplaceDraftText ->
                if (intent.text == current.seedText && !intent.focus) {
                    current
                } else {
                    current.copy(
                        seedText = intent.text,
                        structuredMentions = current.structuredMentions.visibleStructuredMentionsIn(intent.text),
                        syncNonce = current.syncNonce + 1,
                        editorCommandNonce = current.editorCommandNonce + 1,
                        editorCommand =
                            ThreadComposerEditorCommand(
                                id = current.editorCommandNonce + 1,
                                kind = ThreadComposerEditorCommandKind.Replace,
                                text = intent.text,
                                asTask = current.seedAsTask,
                                expectedText = current.seedText,
                                expectedAsTask = current.seedAsTask,
                            ),
                        focusRequestNonce = if (intent.focus) current.focusRequestNonce + 1 else current.focusRequestNonce,
                        focusRequestMeta =
                            if (intent.focus) {
                                ThreadComposerFocusRequestMeta(
                                    source = RaftFocusRequestSource.User("message_edit"),
                                    keyboardMode = ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard,
                                )
                            } else {
                                current.focusRequestMeta
                            },
                        sending = false,
                        failureLabel = null,
                    )
                }
            SharedThreadComposerDraftIntent.CompleteInlineSendFailure -> {
                val shouldClearComposer = current.sending
                current.copy(
                    seedText = if (shouldClearComposer) "" else current.seedText,
                    seedAsTask = if (shouldClearComposer) false else current.seedAsTask,
                    structuredMentions = if (shouldClearComposer) emptyList() else current.structuredMentions,
                    syncNonce = current.syncNonce + 1,
                    sending = false,
                    failureLabel = null,
                    removedAttachmentIds = if (shouldClearComposer) emptySet() else current.removedAttachmentIds,
                    uploadedAttachments = if (shouldClearComposer) emptyList() else current.uploadedAttachments,
                    attachmentAdmissionsByLocalId =
                        if (shouldClearComposer) emptyMap() else current.attachmentAdmissionsByLocalId,
                    externalShareSources = if (shouldClearComposer) emptyList() else current.externalShareSources,
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = null,
                    mentionActionStates = emptyMap(),
                    removingMentionActionIds = emptySet(),
                    executingMentionActionIds = emptySet(),
                    executingMentionActionStates = emptyMap()
                )
            }
            is SharedThreadComposerDraftIntent.CompleteSend -> {
                val shouldClearComposer = current.sending
                current.copy(
                    seedText = if (shouldClearComposer) "" else current.seedText,
                    seedAsTask = if (shouldClearComposer) false else current.seedAsTask,
                    structuredMentions = if (shouldClearComposer) emptyList() else current.structuredMentions,
                    syncNonce = current.syncNonce + 1,
                    sending = false,
                    failureLabel = null,
                    removedAttachmentIds = if (shouldClearComposer) emptySet() else current.removedAttachmentIds,
                    uploadedAttachments = if (shouldClearComposer) emptyList() else current.uploadedAttachments,
                    attachmentAdmissionsByLocalId =
                        if (shouldClearComposer) emptyMap() else current.attachmentAdmissionsByLocalId,
                    externalShareSources = if (shouldClearComposer) emptyList() else current.externalShareSources,
                    pendingMentionActions = intent.pendingMentionActions,
                    unresolvedMentionHandles = intent.unresolvedMentionHandles,
                    deliveryWarnings = intent.deliveryWarnings,
                    originalImage = if (shouldClearComposer) false else current.originalImage,
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = null,
                    mentionActionStates = emptyMap(),
                    removingMentionActionIds = emptySet(),
                    executingMentionActionIds = emptySet(),
                    executingMentionActionStates = emptyMap()
                )
            }
            is SharedThreadComposerDraftIntent.ApplyPendingMentionActions ->
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    pendingMentionActions = intent.pendingMentionActions,
                    unresolvedMentionHandles = intent.unresolvedMentionHandles,
                    deliveryWarnings = intent.deliveryWarnings,
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = null,
                    mentionActionStates = emptyMap(),
                    removingMentionActionIds = emptySet(),
                    executingMentionActionIds = emptySet(),
                    executingMentionActionStates = emptyMap()
                )
            is SharedThreadComposerDraftIntent.DismissMentionAction ->
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    pendingMentionActions = current.pendingMentionActions.filterNot { it.resolutionId == intent.resolutionId },
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = null,
                    mentionActionStates = current.mentionActionStates - intent.resolutionId,
                    removingMentionActionIds = current.removingMentionActionIds - intent.resolutionId,
                    executingMentionActionIds = current.executingMentionActionIds - intent.resolutionId,
                    executingMentionActionStates = current.executingMentionActionStates - intent.resolutionId
                )
            is SharedThreadComposerDraftIntent.BeginMentionAction ->
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = null,
                    executingMentionActionIds = current.executingMentionActionIds + intent.resolutionId,
                    executingMentionActionStates = current.executingMentionActionStates + (intent.resolutionId to intent.state)
                )
            is SharedThreadComposerDraftIntent.BeginMentionActionBatch -> {
                val resolutionIds = intent.resolutionIds.map(String::trim).filter(String::isNotEmpty).distinct()
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = null,
                    executingMentionActionIds = current.executingMentionActionIds + resolutionIds,
                    executingMentionActionStates =
                        current.executingMentionActionStates + resolutionIds.associateWith { "added" }
                )
            }
            is SharedThreadComposerDraftIntent.FinishMentionAction ->
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    pendingMentionActions = current.pendingMentionActions,
                    mentionActionNoticeTitle = null,
                    mentionActionNotice = if (intent.delivered) null else intent.notice,
                    mentionActionStates =
                        if (intent.delivered) {
                            current.mentionActionStates + (intent.resolutionId to intent.state)
                        } else {
                            current.mentionActionStates - intent.resolutionId
                        },
                    removingMentionActionIds = current.removingMentionActionIds - intent.resolutionId,
                    executingMentionActionIds = current.executingMentionActionIds - intent.resolutionId,
                    executingMentionActionStates = current.executingMentionActionStates - intent.resolutionId
                )
            is SharedThreadComposerDraftIntent.FinishMentionActionBatch -> {
                val requestedIds = intent.requestedIds.map(String::trim).filter(String::isNotEmpty).toSet()
                val deliveredIds = intent.deliveredIds.intersect(requestedIds)
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    pendingMentionActions =
                        current.pendingMentionActions.filterNot { it.resolutionId.trim() in deliveredIds },
                    mentionActionNoticeTitle = intent.noticeTitle,
                    mentionActionNotice = intent.notice,
                    mentionActionStates = current.mentionActionStates - deliveredIds,
                    removingMentionActionIds = current.removingMentionActionIds - requestedIds,
                    executingMentionActionIds = current.executingMentionActionIds - requestedIds,
                    executingMentionActionStates = current.executingMentionActionStates - requestedIds
                )
            }
            SharedThreadComposerDraftIntent.ClearMentionActionNotice ->
                current.copy(mentionActionNoticeTitle = null, mentionActionNotice = null)
            SharedThreadComposerDraftIntent.DismissUnresolvedMentions ->
                current.copy(syncNonce = current.syncNonce + 1, unresolvedMentionHandles = emptyList())
            SharedThreadComposerDraftIntent.DismissDeliveryWarnings ->
                current.copy(syncNonce = current.syncNonce + 1, deliveryWarnings = emptyList())
            is SharedThreadComposerDraftIntent.MarkMentionActionRemoving ->
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    removingMentionActionIds = current.removingMentionActionIds + intent.resolutionId
                )
            is SharedThreadComposerDraftIntent.RemoveMentionAction ->
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    pendingMentionActions = current.pendingMentionActions.filterNot { it.resolutionId == intent.resolutionId },
                    mentionActionStates = current.mentionActionStates - intent.resolutionId,
                    removingMentionActionIds = current.removingMentionActionIds - intent.resolutionId,
                    executingMentionActionIds = current.executingMentionActionIds - intent.resolutionId,
                    executingMentionActionStates = current.executingMentionActionStates - intent.resolutionId
                )
            is SharedThreadComposerDraftIntent.AddUploadedAttachments -> {
                val expectedDraftKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey)
                if (expectedDraftKey != null && normalizeThreadAttachmentUploadDraftKey(current.draftKey) != expectedDraftKey) {
                    current
                } else if (!current.isAdmissibleUploadedAttachmentProjection(intent)) {
                    // A strict aggregate carries a complete ownership witness.  Validate every
                    // member before deriving a visible list; filtering removed ids here would
                    // otherwise let one stale sibling publish the rest of the server receipts.
                    current
                } else {
                    val visibleAttachments =
                        intent.attachments
                            .filterNot { attachment ->
                                attachment.id in current.removedAttachmentIds ||
                                    intent.replacedAttachmentIdsByUploadedId[attachment.id] in current.removedAttachmentIds
                            }
                    val replacedVisibleAttachmentIds =
                        visibleAttachments
                            .mapNotNull { attachment -> intent.replacedAttachmentIdsByUploadedId[attachment.id] }
                            .toSet()
                    val nextUploadedAttachments =
                        if (intent.replacedAttachmentIdsByUploadedId.isEmpty()) {
                            current.uploadedAttachments + visibleAttachments
                        } else {
                            val replacementsBySourceId =
                                visibleAttachments
                                    .mapNotNull { attachment ->
                                        intent.replacedAttachmentIdsByUploadedId[attachment.id]
                                            ?.let { sourceId -> sourceId to attachment }
                                    }
                                    .groupBy(
                                        keySelector = { (sourceId, _) -> sourceId },
                                        valueTransform = { (_, attachment) -> attachment }
                                    )
                            val unmappedAttachments =
                                visibleAttachments.filter { attachment ->
                                    attachment.id !in intent.replacedAttachmentIdsByUploadedId
                                }
                            current.uploadedAttachments.flatMap { attachment ->
                                replacementsBySourceId[attachment.id] ?: listOf(attachment)
                            } + unmappedAttachments
                        }
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        failureLabel = null,
                        removedAttachmentIds =
                            current.removedAttachmentIds +
                                intent.replacedAttachmentIds +
                                replacedVisibleAttachmentIds,
                        uploadedAttachments =
                            nextUploadedAttachments
                                .distinctBy { attachment -> attachment.id },
                        attachmentAdmissionsByLocalId =
                            if (intent.expectedAdmissions.isEmpty()) {
                                current.attachmentAdmissionsByLocalId -
                                    intent.replacedAttachmentIds
                            } else {
                                current.attachmentAdmissionsByLocalId -
                                    intent.expectedAdmissions.keys
                            },
                    )
                }
            }
            is SharedThreadComposerDraftIntent.AddLocalAttachments -> {
                val expectedDraftKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey)
                if (expectedDraftKey != null && normalizeThreadAttachmentUploadDraftKey(current.draftKey) != expectedDraftKey) {
                    current
                } else if (!intent.attachments.areValidLocalAttachmentAdmissionInputs()) {
                    current
                } else {
                    val localAttachmentIds = intent.attachments.map { attachment -> attachment.id }.toSet()
                    if (
                        current.nextAttachmentAdmissionGeneration < 0L ||
                        intent.attachments.size.toLong() >
                            Long.MAX_VALUE - current.nextAttachmentAdmissionGeneration
                    ) {
                        current
                    } else {
                        val replacementSlots =
                            if (intent.replacementAttachmentIdsByLocalId.isEmpty()) {
                                localAttachmentIds.associateWith { localId -> localId }
                            } else {
                                intent.replacementAttachmentIdsByLocalId
                                    .mapKeys { (id, _) -> id.trim() }
                                    .mapValues { (_, slot) -> slot.trim() }
                            }
                        val currentIds = current.uploadedAttachments.map { attachment -> attachment.id.trim() }.toSet()
                        val replacementInputsValid =
                            replacementSlots.keys == localAttachmentIds &&
                                (
                                    intent.replacementAttachmentIdsByLocalId.isEmpty() ||
                                        replacementSlots.size == intent.replacementAttachmentIdsByLocalId.size
                                )
                        val replacementTargetsValid =
                            replacementSlots.values.all(String::isNotBlank) &&
                                replacementSlots.values.toSet().size == replacementSlots.size &&
                                replacementSlots.all { (localId, slot) ->
                                    slot == localId ||
                                        (slot in currentIds &&
                                            slot !in current.removedAttachmentIds &&
                                            slot !in localAttachmentIds)
                                }
                        if (!replacementInputsValid || !replacementTargetsValid) {
                            current
                        } else {
                            var nextGeneration = current.nextAttachmentAdmissionGeneration
                            val nextAdmissions = current.attachmentAdmissionsByLocalId.toMutableMap()
                            intent.attachments.forEach { attachment ->
                                // A monotonically increasing process-local generation is the ABA fence
                                // for remove -> re-add of the same id. Overflow is rejected above rather
                                // than wrapping to an old witness.
                                nextGeneration += 1L
                                nextAdmissions[attachment.id] =
                                    SharedThreadComposerAttachmentAdmission(
                                        localAttachmentId = attachment.id,
                                        generation = nextGeneration,
                                        fileRef = attachment.fileRef,
                                        source = attachment.source,
                                        replacementAttachmentId = replacementSlots.getValue(attachment.id)
                                    )
                            }
                            current.copy(
                                syncNonce = current.syncNonce + 1,
                                sending = false,
                                failureLabel = null,
                                removedAttachmentIds = current.removedAttachmentIds - localAttachmentIds,
                                uploadedAttachments =
                                    (current.uploadedAttachments.map { attachment ->
                                        intent.attachments.firstOrNull { replacement -> replacement.id == attachment.id }
                                            ?: attachment
                                    } + intent.attachments.filter { attachment ->
                                        current.uploadedAttachments.none { existing -> existing.id == attachment.id }
                                    })
                                        .distinctBy { attachment -> attachment.id },
                                nextAttachmentAdmissionGeneration = nextGeneration,
                                attachmentAdmissionsByLocalId = nextAdmissions
                            )
                        }
                    }
                }
            }
            is SharedThreadComposerDraftIntent.MarkAttachmentsFailed -> {
                if (!current.isAdmissibleAttachmentFailure(intent)) {
                    current
                } else {
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        sending = false,
                        failureLabel = null,
                        uploadedAttachments =
                            current.uploadedAttachments.map { attachment ->
                                if (attachment.id in intent.attachmentIds) {
                                    attachment.copy(status = "failed", errorCode = intent.errorCode)
                                } else {
                                    attachment
                                }
                            }
                    )
                }
            }
            is SharedThreadComposerDraftIntent.MarkOrphanedAttachmentsInterrupted -> {
                val expectedKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey)
                val orphanedIds =
                    if (expectedKey == null || normalizeThreadAttachmentUploadDraftKey(current.draftKey) != expectedKey) {
                        emptySet()
                    } else {
                        current.orphanedThreadComposerUploadIds().intersect(intent.attachmentIds)
                    }
                if (orphanedIds.isEmpty()) {
                    current
                } else {
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        sending = false,
                        uploadedAttachments =
                            current.uploadedAttachments.map { attachment ->
                                if (attachment.id in orphanedIds) {
                                    attachment.copy(
                                        status = "failed",
                                        errorCode = ThreadComposerUploadInterruptedErrorCode,
                                        uploadTransfer = null
                                    )
                                } else {
                                    attachment
                                }
                            }
                    )
                }
            }
            is SharedThreadComposerDraftIntent.UpdateAttachmentUploadProgress -> {
                if (!current.isAdmissibleAttachmentProgress(intent)) {
                    current
                } else {
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        uploadedAttachments =
                            current.uploadedAttachments.map { attachment ->
                                if (
                                    attachment.id == intent.attachmentId &&
                                    attachment.status == "uploading"
                                ) {
                                    // Samples hop dispatchers on their way here: never rewind.
                                    attachment.copy(
                                        uploadTransfer = attachment.uploadTransfer?.followedBy(intent.transfer) ?: intent.transfer,
                                        compressionProgress = null,
                                    )
                                } else {
                                    attachment
                                }
                            }
                    )
                }
            }
            is SharedThreadComposerDraftIntent.UpdateAttachmentCompressionProgress -> {
                if (!current.isAdmissibleAttachmentCompressionProgress(intent)) {
                    current
                } else {
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        uploadedAttachments =
                            current.uploadedAttachments.map { attachment ->
                                if (
                                    attachment.id == intent.attachmentId &&
                                    attachment.status == "uploading"
                                ) {
                                    attachment.copy(compressionProgress = intent.compressionProgress)
                                } else {
                                    attachment
                                }
                            }
                    )
                }
            }
            is SharedThreadComposerDraftIntent.MarkAttachmentRemoving -> {
                val expectedKey = intent.expectedDraftKey?.let(::normalizeThreadAttachmentUploadDraftKey)
                val draftMatches =
                    intent.expectedDraftKey == null ||
                        (expectedKey != null && normalizeThreadAttachmentUploadDraftKey(current.draftKey) == expectedKey)
                val targetId = intent.id.trim()
                val canMark =
                    draftMatches &&
                        targetId.isNotBlank() &&
                        targetId !in current.removedAttachmentIds &&
                        current.uploadedAttachments.any { attachment ->
                            attachment.id == targetId &&
                                attachment.isCompletedServerDraftAttachment() &&
                                attachment.status != ThreadComposerAttachmentStatusRemoving
                        }
                if (!canMark) {
                    current
                } else {
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        sending = false,
                        uploadedAttachments =
                            current.uploadedAttachments.map { attachment ->
                                if (attachment.id == targetId) {
                                    attachment.copy(
                                        status = ThreadComposerAttachmentStatusRemoving,
                                        errorCode = null,
                                        uploadTransfer = null,
                                    )
                                } else {
                                    attachment
                                }
                            }
                    )
                }
            }
            is SharedThreadComposerDraftIntent.MarkAttachmentDiscardFailed -> {
                val expectedKey = intent.expectedDraftKey?.let(::normalizeThreadAttachmentUploadDraftKey)
                val draftMatches =
                    intent.expectedDraftKey == null ||
                        (expectedKey != null && normalizeThreadAttachmentUploadDraftKey(current.draftKey) == expectedKey)
                val targetId = intent.id.trim()
                val canMark =
                    draftMatches &&
                        targetId.isNotBlank() &&
                        targetId !in current.removedAttachmentIds &&
                        current.uploadedAttachments.any { attachment ->
                            attachment.id == targetId &&
                                attachment.isCompletedServerDraftAttachment() &&
                                (
                                    attachment.status != ThreadComposerAttachmentStatusDiscardFailed ||
                                        attachment.errorCode != intent.errorCode
                                    )
                        }
                if (!canMark) {
                    current
                } else {
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        sending = false,
                        uploadedAttachments =
                            current.uploadedAttachments.map { attachment ->
                                if (attachment.id == targetId) {
                                    attachment.copy(
                                        status = ThreadComposerAttachmentStatusDiscardFailed,
                                        errorCode = intent.errorCode,
                                        uploadTransfer = null,
                                    )
                                } else {
                                    attachment
                                }
                            }
                    )
                }
            }
            is SharedThreadComposerDraftIntent.MarkOrphanedDiscardsFailed -> {
                val expectedKey = normalizeThreadAttachmentUploadDraftKey(intent.expectedDraftKey)
                val orphanedIds =
                    if (expectedKey == null || normalizeThreadAttachmentUploadDraftKey(current.draftKey) != expectedKey) {
                        emptySet()
                    } else {
                        current.orphanedThreadComposerDiscardIds().intersect(intent.attachmentIds)
                    }
                if (orphanedIds.isEmpty()) {
                    current
                } else {
                    current.copy(
                        syncNonce = current.syncNonce + 1,
                        sending = false,
                        uploadedAttachments =
                            current.uploadedAttachments.map { attachment ->
                                if (attachment.id in orphanedIds) {
                                    attachment.copy(
                                        status = ThreadComposerAttachmentStatusDiscardFailed,
                                        errorCode = ThreadComposerAttachmentDiscardFailedErrorCode,
                                        uploadTransfer = null,
                                    )
                                } else {
                                    attachment
                                }
                            }
                    )
                }
            }
            is SharedThreadComposerDraftIntent.RemoveAttachment -> {
                val expectedKey = intent.expectedDraftKey?.let(::normalizeThreadAttachmentUploadDraftKey)
                val draftMatches =
                    intent.expectedDraftKey == null ||
                        (expectedKey != null && normalizeThreadAttachmentUploadDraftKey(current.draftKey) == expectedKey)
                if (!draftMatches) {
                    current
                } else {
                    (current.removedAttachmentIds + intent.id).let { removedIds ->
                        current.copy(
                            syncNonce = current.syncNonce + 1,
                            sending = false,
                            removedAttachmentIds = removedIds,
                            attachmentAdmissionsByLocalId =
                                current.attachmentAdmissionsByLocalId - intent.id,
                            externalShareSources =
                                if (
                                    current.seedText.isBlank() &&
                                    current.uploadedAttachments.none { attachment ->
                                        attachment.source == "external_share" && attachment.id !in removedIds
                                    }
                                ) {
                                    emptyList()
                                } else {
                                    current.externalShareSources
                                }
                        )
                    }
                }
            }
            is SharedThreadComposerDraftIntent.ReorderAttachments -> {
                val reordered = current.uploadedAttachments.reorderedThreadComposerAttachments(
                    orderedIds = intent.orderedIds,
                    removedAttachmentIds = current.removedAttachmentIds,
                )
                if (reordered == current.uploadedAttachments) {
                    current
                } else {
                    current.copy(syncNonce = current.syncNonce + 1, uploadedAttachments = reordered)
                }
            }
            is SharedThreadComposerDraftIntent.SetSendOriginalVideo -> current.withSendOriginalVideo(intent)
            is SharedThreadComposerDraftIntent.RetryAttachment ->
                current.copy(
                    syncNonce = current.syncNonce + 1,
                    sending = false,
                    removedAttachmentIds = current.removedAttachmentIds - intent.id,
                    // Retry starts a new local admission.  The subsequent AddLocal intent mints
                    // the next generation; retaining this witness would let a late callback from
                    // the failed attempt pass an identity check before that happens.
                    attachmentAdmissionsByLocalId =
                        current.attachmentAdmissionsByLocalId - intent.id
                )
        }
}

/**
 * The rows in the order the tray asked for: the visible rows named in [orderedIds] take, in that
 * order, the slots those rows hold now; every other row (removed, not named, unknown to the tray)
 * keeps its slot. An id the list doesn't hold is ignored, so a tray a frame behind the store can
 * neither drop nor duplicate a row.
 */
internal fun List<SharedThreadComposerAttachment>.reorderedThreadComposerAttachments(
    orderedIds: List<String>,
    removedAttachmentIds: Set<String>,
): List<SharedThreadComposerAttachment> {
    val movable = filter { it.id.isNotBlank() && it.id !in removedAttachmentIds }.associateBy { it.id }
    val wanted = orderedIds.distinct().filter { it in movable }
    if (wanted.size < 2) return this
    val wantedSet = wanted.toSet()
    val slots = indices.filter { index -> this[index].id in wantedSet }
    // A duplicated id holds more than one slot: leave such a list as it is.
    if (slots.size != wanted.size) return this
    val next = toMutableList()
    slots.forEachIndexed { k, slot -> next[slot] = movable.getValue(wanted[k]) }
    return next
}

private fun SharedThreadComposerDraftState.withThreadComposerEditorCommand(
    kind: ThreadComposerEditorCommandKind,
    text: String,
    asTask: Boolean,
    expectedText: String,
    expectedAsTask: Boolean,
): SharedThreadComposerDraftState {
    val nextId = editorCommandNonce + 1
    return copy(
        editorCommandNonce = nextId,
        editorCommand =
            ThreadComposerEditorCommand(
                id = nextId,
                kind = kind,
                text = text,
                asTask = asTask,
                expectedText = expectedText,
                expectedAsTask = expectedAsTask,
            ),
    )
}

private fun SharedThreadComposerDraftState.requiresComposerEditorReplace(
    previous: SharedThreadComposerDraftState,
): Boolean = seedText != previous.seedText || seedAsTask != previous.seedAsTask

private fun SharedThreadComposerDraftState.visiblePersistableThreadComposerDraftAttachments(): List<SharedThreadComposerAttachment> =
    uploadedAttachments
        .filterNot { attachment -> attachment.id in removedAttachmentIds }
        .persistableThreadComposerDraftAttachments()

private fun List<SharedThreadComposerAttachment>.persistableThreadComposerDraftAttachments(): List<SharedThreadComposerAttachment> =
    asSequence()
        .filter { attachment -> attachment.id.isNotBlank() }
        .filter { attachment ->
            when {
                attachment.source in ThreadComposerOwnedTemporarySources ->
                    attachment.status in setOf(
                        "ready",
                        "queued",
                        "uploading",
                        "failed",
                        ThreadComposerAttachmentStatusRemoving,
                        ThreadComposerAttachmentStatusDiscardFailed,
                    ) &&
                        attachment.hasOwnedTemporaryFileRef()
                attachment.status in setOf(
                    "ready",
                    ThreadComposerAttachmentStatusRemoving,
                    ThreadComposerAttachmentStatusDiscardFailed,
                ) -> true
                attachment.isValidExternalShareQueuedAttachment() -> true
                else -> false
            }
        }
        .distinctBy { attachment -> attachment.id }
        .toList()

/** A local retry row is durable only while its platform upload handle remains non-blank. */
private fun SharedThreadComposerAttachment.hasOwnedTemporaryFileRef(): Boolean =
    !fileRef?.trim().isNullOrBlank()

/**
 * Generic process-local ownership predicate used by draft replacement/clear cleanup.  The
 * callback retires temporary bytes of every admitted local attachment, including videos and
 * ordinary files; image/video classification is intentionally kept in the image-compression
 * admission path and must not strand non-image picker handles here.
 */
private fun SharedThreadComposerAttachment.isOwnedTemporaryFileRef(): Boolean =
    source in ThreadComposerOwnedTemporarySources && hasOwnedTemporaryFileRef()

private fun List<SharedThreadComposerAttachment>.temporaryFileRefs(): Set<String> =
    asSequence()
        .filter(SharedThreadComposerAttachment::isOwnedTemporaryFileRef)
        .mapNotNull { attachment -> attachment.fileRef?.trim()?.takeIf(String::isNotBlank) }
        .toSet()

/**
 * Every durable local handle participates in the in-flight retirement fence, even when another
 * subsystem (for example External Share) owns its eventual cleanup.  Retirement itself remains
 * restricted to [temporaryFileRefs], but allowing an External Share row to claim the same path
 * while native code is quarantining it would persist a reference to bytes which are about to
 * disappear.
 */
private fun List<SharedThreadComposerAttachment>.claimedLocalFileRefs(): Set<String> =
    asSequence()
        .mapNotNull { attachment -> attachment.fileRef?.trim()?.takeIf(String::isNotBlank) }
        .toSet()

private fun SharedThreadComposerAttachment.isValidExternalShareQueuedAttachment(): Boolean =
    source == "external_share" &&
        status in setOf("queued", "uploading", "failed") &&
        !fileRef.isNullOrBlank() &&
        !externalShareToken.isNullOrBlank() &&
        !externalShareAccountId.isNullOrBlank() &&
        !externalShareServerId.isNullOrBlank()

private fun List<SharedThreadComposerExternalShareSource>.validExternalShareComposerSources(): List<SharedThreadComposerExternalShareSource> =
    asSequence()
        .map { source ->
            source.copy(
                token = source.token.trim(),
                accountId = source.accountId.trim(),
                serverId = source.serverId.trim()
            )
        }
        .filter { source ->
            source.token.isNotBlank() && source.accountId.isNotBlank() && source.serverId.isNotBlank()
        }
        .distinctBy { source -> source.token }
        .toList()

internal fun String.withInsertedThreadMention(handle: String): String {
    val token = handle.toThreadMentionToken() ?: return this
    val mention = "@$token "
    if (isBlank()) return mention
    return if (last().isWhitespace()) {
        this + mention
    } else {
        "$this $mention"
    }
}

internal fun String.toThreadMentionToken(): String? =
    trim()
        .removePrefix("@")
        .takeIf { it.isNotBlank() }
        ?.let { raw ->
            raw.takeIf { value -> value.none { char -> char.isWhitespace() } }
                ?: raw.lowercase()
                    .replace(Regex("""\s+"""), "-")
                    .filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
        }
        ?.takeIf { it.isNotBlank() }

internal class SharedThreadComposerDraftViewModel(
    persistSlices: List<MviPersistSlice<SharedThreadComposerDraftState, SharedThreadComposerDraftIntent>> = emptyList()
) : ViewModel() {
    private val storeDelegate =
        lazy {
            SharedThreadComposerDraftStore(persistSlices = persistSlices, scope = viewModelScope)
        }
    private val store: SharedThreadComposerDraftStore by storeDelegate
    val state: StateFlow<SharedThreadComposerDraftState>
        get() = store.state

    fun dispatch(intent: SharedThreadComposerDraftIntent) {
        store.dispatch(intent)
    }

    /** Synchronous serialized admission for an already-running upload publication callback. */
    fun accept(intent: SharedThreadComposerDraftIntent): Boolean = store.accept(intent)

    /** Exact post-transition snapshot for an already-running upload publication callback. */
    fun acceptWithState(
        intent: SharedThreadComposerDraftIntent
    ): MviDispatchReceipt<SharedThreadComposerDraftState> = store.acceptWithState(intent)

    /** Serialized draft transition receipt for callers that own external resources. */
    suspend fun acceptQueued(
        intent: SharedThreadComposerDraftIntent
    ): MviDispatchReceipt<SharedThreadComposerDraftState> =
        store.acceptQueued(intent)
}
