package build.raft.app.thread

import build.raft.app.get
import build.raft.app.messages
import build.raft.app.model.Message

// RFC 077 PR 2b (botiverse/slock `assistantSendAsOwnerService.ts` `retractDelegatedMessage`): the
// owner retracts a message their assistant sent for them. The server keeps the row (seq, thread
// anchor, replies), replaces `content` with a fixed English placeholder, sets `deletedAt`,
// revokes the attachments and deletes the reactions, then emits the full row as
// `message:updated`. A retraction cannot be undone, so once any copy of a message is known to be
// retracted, an older copy of it (a cached page, a stale catch-up frame, the durable last-known
// frame) never brings its words, attachments or reactions back.
//
// Web source of truth: `packages/web/src/components/message/delegatedMessage.ts`
// `isRetractedMessage` and `MessageItem.tsx` (`content: "", attachments: [], reactions: []`).

/**
 * The `deletedAt` of a copy known to be retracted only from a boolean flag (Activity
 * `latestRetracted`); never shown, it only makes [isRetracted] true until a full row replaces it.
 */
internal const val RetractedAtUnknown = "retracted"

/** Web `isRetractedMessage`: `deletedAt` alone is the signal (only delegated messages retract). */
internal val RaftThreadMessageItem.isRetracted: Boolean
    get() = !deletedAt.isNullOrBlank()

internal val Message.isRetracted: Boolean
    get() = !deletedAt.isNullOrBlank()

/**
 * Delete for me (slock #18123): turns a thread root into its server-matching single-line
 * placeholder (`hiddenForMe = true`, blank body, no attachments/reactions/delegation/cards),
 * keeping its thread identity and reply summary clickable below it.
 */
internal fun RaftThreadMessageItem.asHiddenForMePlaceholder(): RaftThreadMessageItem =
    copy(
        hiddenForMe = true,
        body = "",
        delegatedBy = null,
        attachments = emptyList(),
        reactions = emptyList(),
        forwardBundle = null,
        externalMentionSpans = emptyList(),
        metadata = emptyMap(),
        commentRef = null,
        resolvedQuotes = emptyMap(),
        quoteStatuses = emptyMap(),
    )

/** Whether [this] message is a hidden thread root that keeps a placeholder row in the list. */
internal fun RaftThreadMessageItem.keepsHiddenForMePlaceholder(serverHint: Boolean = false): Boolean =
    serverHint || hiddenForMe || replyCount > 0 || (inlineReplies?.replyCount ?: 0) > 0

/**
 * This message without anything its owner took back: no attachments, reactions or forwarded
 * bundle. The body stays the server's placeholder (previews and copies read it); the message row
 * renders its own localized words instead. Returns this item itself when nothing changes.
 */
internal fun RaftThreadMessageItem.withoutRetractedContent(): RaftThreadMessageItem =
    when {
        hiddenForMe ->
            if (body.isEmpty() && delegatedBy == null && attachments.isEmpty() && reactions.isEmpty() && forwardBundle == null && externalMentionSpans.isEmpty() && metadata.isEmpty() && commentRef == null) {
                this
            } else {
                asHiddenForMePlaceholder()
            }
        !isRetracted || (attachments.isEmpty() && reactions.isEmpty() && forwardBundle == null && externalMentionSpans.isEmpty()) ->
            this
        else ->
            copy(attachments = emptyList(), reactions = emptyList(), forwardBundle = null, externalMentionSpans = emptyList())
    }

/** Whether this payload's timeline or origin message [messageId] is retracted or hidden for me. */
internal fun RaftThreadScreenPayload.isRetractedMessage(messageId: String): Boolean =
    messages.any { it.id == messageId && (it.isRetracted || it.hiddenForMe) } ||
        originMessage?.let { it.id == messageId && (it.isRetracted || it.hiddenForMe) } == true

/** The domain-message form of [withoutRetractedContent] (shared thread message cache). */
internal fun Message.withoutRetractedContent(): Message =
    when {
        hiddenForMe ->
            if (body.isEmpty() && delegatedBy == null && attachments.isEmpty() && reactions.isNullOrEmpty() && forwardBundle == null && externalMentionSpans.isEmpty() && metadata.isEmpty() && commentRef == null) {
                this
            } else {
                copy(
                    body = "",
                    delegatedBy = null,
                    attachments = emptyList(),
                    reactions = emptyList(),
                    forwardBundle = null,
                    externalMentionSpans = emptyList(),
                    metadata = emptyMap(),
                    commentRef = null,
                )
            }
        !isRetracted || (attachments.isEmpty() && reactions.isNullOrEmpty() && forwardBundle == null && externalMentionSpans.isEmpty()) ->
            this
        else ->
            copy(attachments = emptyList(), reactions = emptyList(), forwardBundle = null, externalMentionSpans = emptyList())
    }

/** [incoming] as retracted/hidden when [known] (the same message) already is; otherwise [incoming]. */
internal fun RaftThreadMessageItem.withKnownRetractionFrom(known: RaftThreadMessageItem?): RaftThreadMessageItem =
    when {
        known == null || known.id != id -> this
        !hiddenForMe && known.hiddenForMe -> asHiddenForMePlaceholder()
        !isRetracted && known.isRetracted ->
            copy(deletedAt = known.deletedAt, deletedBy = known.deletedBy ?: deletedBy, body = known.body).withoutRetractedContent()
        else -> this
    }

/** The domain-message form of [withKnownRetractionFrom] (shared thread message cache). */
internal fun Message.withKnownRetractionFrom(known: Message?): Message =
    when {
        known == null || known.id != id -> withoutRetractedContent()
        !hiddenForMe && known.hiddenForMe -> copy(hiddenForMe = true).withoutRetractedContent()
        !isRetracted && known.isRetracted ->
            copy(deletedAt = known.deletedAt, deletedBy = known.deletedBy ?: deletedBy, body = known.body).withoutRetractedContent()
        else -> withoutRetractedContent()
    }

/**
 * [withKnownRetractionFrom] by id over a list (a refreshed / restored copy never un-retracts a
 * message); returns this list itself when nothing changes.
 */
internal fun List<RaftThreadMessageItem>.withKnownRetractionsFrom(
    known: List<RaftThreadMessageItem>
): List<RaftThreadMessageItem> {
    if (isEmpty()) return this
    val retracted = known.filter { it.isRetracted || it.hiddenForMe }.associateBy { it.id }
    if (retracted.isEmpty()) return this
    var changed = false
    val merged =
        map { message ->
            val next = message.withKnownRetractionFrom(retracted[message.id])
            if (next !== message) changed = true
            next
        }
    return if (changed) merged else this
}

/**
 * Attachment IDs currently held on [messageId] (in [RaftThreadScreenPayload.originMessage] or
 * [RaftThreadScreenPayload.messages]), used to evict immutable Coil image caches when a message
 * is deleted/retracted, hidden, or has attachments revoked (#raft-architecture:#56).
 */
internal fun RaftThreadScreenPayload.attachmentIdsForMessage(messageId: String): List<String> {
    val cleanId = messageId.trim()
    if (cleanId.isEmpty()) return emptyList()
    val ids = LinkedHashSet<String>()
    originMessage?.takeIf { it.id == cleanId }?.attachments?.forEach { att ->
        att.id.trim().takeIf(String::isNotEmpty)?.let(ids::add)
    }
    messages.forEach { message ->
        if (message.id == cleanId) {
            message.attachments.forEach { att ->
                att.id.trim().takeIf(String::isNotEmpty)?.let(ids::add)
            }
        }
    }
    return ids.toList()
}


