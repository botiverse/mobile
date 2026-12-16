package build.raft.app.thread

import build.raft.app.data.MESSAGE_CARD_KIND
import build.raft.app.data.MESSAGE_EDIT_MAX_EDITS
import build.raft.app.data.MessageEditResult
import build.raft.app.data.MessageEditSource
import build.raft.app.data.MessageEditSourceResult
import build.raft.app.data.MessageMutationRefusal
import build.raft.app.data.hasVoiceCallRecordMetadata
import build.raft.app.matchesBodySlice
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull

/*
 * Message edit & delete, the pure rules (`#proj-mobile:#523`, flag `message_edit_delete_v0`).
 * Sources: Kirby's design "编辑与删除消息" v18 (sections a–d, h), Tenny's Architecture #46, server
 * botiverse/slock #17863. The server is the authority on every rule here; the client only decides
 * what to offer and how to show a refusal. The Compose side is ThreadMessageMutationHost.kt.
 */

/** Wire `deletedBy` for a message its sender deleted (`deleteMessage`), as opposed to RFC 077's `owner`. */
internal const val ThreadMessageDeletedByAuthor = "author"

/** The window when a message carries none (minutes, only for the copy): the server's 120 s. */
internal const val ThreadMessageMutationDefaultWindowMinutes = 2

/** How long the pre-submit Undo toast stays before the delete request is sent (web `MESSAGE_DELETE_UNDO_MS`). */
internal const val ThreadMessageDeleteUndoMillis: Long = 5_000L

/**
 * Room for the request to reach the server after the Undo wait (web `MESSAGE_DELETE_SEND_MARGIN_MS`):
 * a delete for everyone whose window closes within Undo + margin sends immediately without Undo.
 */
internal const val ThreadMessageDeleteSendMarginMillis: Long = 3_000L

/** What a message's menu offers: Edit, and a Delete that asks for whom. */
internal data class ThreadMessageMutationAbility(
    /** Edit (design a): the author's own text message, inside the window, not edited 10 times yet. */
    val edit: Boolean = false,
    /** Delete → for everyone: the author's own message inside the window. */
    val deleteForEveryone: Boolean = false,
    /** Delete → just for me: any visible message (needs the hide-for-me route). */
    val hideForMe: Boolean = false,
) {
    /** One Delete item in the menu whenever either choice exists. */
    val delete: Boolean get() = deleteForEveryone || hideForMe

    companion object {
        val None = ThreadMessageMutationAbility()
    }
}

/** The end of [this] message's author window (server clock), from `mutableUntil`; null when unknown. */
internal fun RaftThreadMessageItem.mutableUntilEpochMillis(): Long? = parseRaftTimestampEpochMillisOrNull(mutableUntil)

/**
 * The window length in whole minutes for the copy ("sent more than 2 minutes ago"), from the
 * message's own `mutableUntil - createdAt` (the server's one configured value); 2 when unknown.
 */
internal fun RaftThreadMessageItem.mutationWindowMinutes(): Int {
    val until = mutableUntilEpochMillis() ?: return ThreadMessageMutationDefaultWindowMinutes
    val created = createdAtEpochMillis ?: parseRaftTimestampEpochMillisOrNull(timestampLabel)
        ?: return ThreadMessageMutationDefaultWindowMinutes
    val minutes = ((until - created) / 60_000L).toInt()
    return if (minutes > 0) minutes else ThreadMessageMutationDefaultWindowMinutes
}

/** A card message (RFC 082 message card or an action card): never edited or deleted here (server: 409 `edit_unavailable`). */
internal fun RaftThreadMessageItem.isThreadCardMessage(): Boolean =
    metadata["kind"] == MESSAGE_CARD_KIND || isThreadActionCardMessage()

/** A server-assembled Codex Realtime DM voice call record (`#wg-live:#80`): never editable, always breaks grouping. */
internal fun RaftThreadMessageItem.isVoiceCallRecordMessage(): Boolean =
    hasVoiceCallRecordMetadata(metadata) || !voiceCallId.isNullOrBlank()

/** The viewer's own message as a person (not an agent's, an external sender's or a system line). */
internal fun RaftThreadMessageItem.isViewerOwnHumanMessage(): Boolean =
    isOwn && authorKind.equals("human", ignoreCase = true) && externalAuthor == null

/**
 * What [message]'s menu offers (design a, Architecture §3). The menu is a hint read when it opens
 * ([nowMillis]); the server decides at the moment it receives the request.
 *
 * - Nothing on a local send, a system line, a deleted message, or a cut Activity stand-in.
 * - Edit: own human chat text, before `mutableUntil`, not an assistant-sent message (RFC 077) nor a
 *   card nor a forwarded bundle (v0 cannot edit those: `edit_unavailable`), and while the person can
 *   post here ([canPost]). The edit limit and pilot encrypted servers are not visible here (lists
 *   don't carry `bodyRevision`): `GET /api/messages/:id/edit` answers those when Edit is tapped.
 * - Delete for everyone: own human chat message before `mutableUntil`, not a card (the server's
 *   `authorize` refuses cards and non-chat rows for delete too); posting is not required. Not on a
 *   message an assistant sent for its owner (RFC 077): that one keeps its own Retract (the assistant
 *   DM receipt card, no time limit), never a second delete entry (design v18 §a, web #17893).
 *   Encrypted / pilot-server messages are deletable as usual.
 * - Delete just for me: every visible message once the server has the route ([hideForMeAvailable]).
 */
internal fun threadMessageMutationAbility(
    message: RaftThreadMessageItem,
    nowMillis: Long,
    canPost: Boolean,
    hideForMeAvailable: Boolean,
): ThreadMessageMutationAbility {
    if (message.hasLocalSendState() || message.isSystemMessage() || message.isRetracted || message.hiddenForMe || message.hasActivityCutBody()) {
        return ThreadMessageMutationAbility.None
    }
    val until = message.mutableUntilEpochMillis()
    val ownInWindow = message.isViewerOwnHumanMessage() && until != null && nowMillis < until
    val ownChatInWindow = ownInWindow && message.messageType.equals("Chat", ignoreCase = true) && !message.isThreadCardMessage()
    val edit =
        ownChatInWindow &&
            canPost &&
            message.delegatedBy == null &&
            message.forwardBundle == null &&
            !message.isVoiceCallRecordMessage()
    return ThreadMessageMutationAbility(
        edit = edit,
        deleteForEveryone = ownChatInWindow && message.delegatedBy == null,
        hideForMe = hideForMeAvailable,
    )
}

/** The two radio choices of the delete confirm (design c). */
internal enum class ThreadMessageDeleteChoice { ForEveryone, ForMe }

/**
 * The confirm dialog for [ability] (design c): own message in the window → both choices, "for
 * everyone" preselected; otherwise only "just for me" (no radio). Empty: nothing to confirm.
 */
internal fun threadMessageDeleteChoices(ability: ThreadMessageMutationAbility): List<ThreadMessageDeleteChoice> =
    buildList {
        if (ability.deleteForEveryone) add(ThreadMessageDeleteChoice.ForEveryone)
        if (ability.hideForMe) add(ThreadMessageDeleteChoice.ForMe)
    }

/**
 * Whether a confirmed delete at [nowMillis] skips the 5s Undo wait and sends immediately (web
 * `sendsDeleteAtOnce`): only Delete for everyone when the 2-minute window ends within Undo + margin.
 */
internal fun sendsMessageDeleteAtOnce(
    mutableUntilMillis: Long?,
    choice: ThreadMessageDeleteChoice,
    nowMillis: Long,
): Boolean {
    if (choice != ThreadMessageDeleteChoice.ForEveryone) return false
    val until = mutableUntilMillis ?: return false
    return until - nowMillis <= ThreadMessageDeleteUndoMillis + ThreadMessageDeleteSendMarginMillis
}

/** The placeholder line's name for a message its author deleted; null: show the RFC 077 line. */
internal fun threadMessageDeletedByAuthorLine(message: RaftThreadMessageItem, enabled: Boolean): Boolean =
    enabled && message.isRetracted && message.deletedBy == ThreadMessageDeletedByAuthor

/** Whether to show "(edited)" on [message] (flag on, edited, not deleted or hidden since). */
internal fun threadMessageShowsEditedMarker(message: RaftThreadMessageItem, enabled: Boolean): Boolean =
    enabled && !message.editedAt.isNullOrBlank() && !message.isRetracted && !message.hiddenForMe && !message.hasLocalSendState()

/**
 * Realtime / refresh merge of the edit fields (Architecture §6). [this] is the merged row, [held]
 * the copy before, [update] the incoming one.
 *
 * Only the `message:updated` echo of an author edit or delete carries `bodyRevision` (a decimal
 * string); other sources (reactions, Slack sync, action cards) and list rows don't. As on the web
 * (Kirby, slock #17893), revisions are compared only when BOTH the held copy and the incoming row
 * carry one, and a missing one is never read as 1:
 * - both known and the incoming one older → the held text stays (the row's other fields apply);
 * - either side without a revision → the incoming text applies as usual.
 * A delete always wins.
 */
internal fun RaftThreadMessageItem.withMessageMutationFieldsMerged(
    held: RaftThreadMessageItem,
    update: RaftThreadMessageItem,
): RaftThreadMessageItem {
    val heldRevision = held.bodyRevision
    val incomingRevision = update.bodyRevision
    val keepHeldBody =
        !update.isRetracted && heldRevision != null && incomingRevision != null && incomingRevision < heldRevision
    if (keepHeldBody) {
        return copy(
            body = held.body,
            editedAt = held.editedAt,
            bodyRevision = heldRevision,
            mentions = held.mentions,
            externalMentionSpans = held.externalMentionSpans,
            resolvedQuotes = held.resolvedQuotes,
            quoteStatuses = held.quoteStatuses,
            deletedBy = update.deletedBy ?: held.deletedBy,
            mutableUntil = update.mutableUntil ?: held.mutableUntil,
            voiceCallId = update.voiceCallId ?: held.voiceCallId,
        )
    }
    return copy(
        deletedBy = update.deletedBy ?: held.deletedBy,
        editedAt = update.editedAt ?: held.editedAt,
        bodyRevision = incomingRevision ?: heldRevision,
        mutableUntil = update.mutableUntil ?: held.mutableUntil,
        voiceCallId = update.voiceCallId ?: held.voiceCallId,
    )
}

/** [message] with a saved edit applied at once (the `message:updated` echo brings the same). */
internal fun RaftThreadMessageItem.withLocalEdit(text: String, bodyRevision: Long?, editedAt: String?): RaftThreadMessageItem =
    if (this.bodyRevision != null && bodyRevision != null && bodyRevision < this.bodyRevision) {
        this
    } else {
        copy(
            body = text,
            bodyRevision = bodyRevision ?: this.bodyRevision,
            editedAt = editedAt ?: this.editedAt,
            externalMentionSpans = externalMentionSpans.filter { span -> span.matchesBodySlice(text) },
            resolvedQuotes = null,
            quoteStatuses = null,
        )
    }

// ---- The edit session (design b) ----------------------------------------------------------------

/** "This message was just changed on another device" (design b, two devices): the current version. */
internal data class ThreadMessageEditConflict(val currentRevision: Long, val currentContent: String)

/**
 * One edit in the composer (mobile: the bottom box, an "Editing" bar with the original, ×).
 * [draftBeforeEdit] is what the composer held before; it comes back after a save or a cancel.
 */
internal data class ThreadMessageEditSession(
    val messageId: String,
    val originalBody: String,
    val draftBeforeEdit: String,
    /** The version the edit started from, or the current one after "Replace with mine"; null while loading. */
    val expectedRevision: Long? = null,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val conflict: ThreadMessageEditConflict? = null,
    /** 429: "Save again in N seconds"; the box stays open. */
    val rateLimitedSeconds: Int? = null,
    /** The last attempt's key and request id: a retry of the same text and version reuses the id. */
    val lastAttemptKey: String? = null,
    val lastRequestId: String? = null,
    /** The window, in minutes, for the copy. */
    val windowMinutes: Int = ThreadMessageMutationDefaultWindowMinutes,
)

/** A request id for saving [text] over [expectedRevision]; the same pair keeps the same id (server dedupe). */
internal fun ThreadMessageEditSession.requestIdFor(
    text: String,
    expectedRevision: Long,
    newId: () -> String,
): Pair<ThreadMessageEditSession, String> {
    val key = "$expectedRevision\u0000$text"
    val existing = lastRequestId?.takeIf { lastAttemptKey == key }
    val id = existing ?: newId()
    return copy(lastAttemptKey = key, lastRequestId = id) to id
}

/** The line above the composer once an edit ended without saving (design b). */
internal sealed interface ThreadMessageComposerNotice {
    data class EditExpired(val minutes: Int) : ThreadMessageComposerNotice
    data object EditLimitReached : ThreadMessageComposerNotice
    data object DeletedElsewhere : ThreadMessageComposerNotice
    data object NotSaved : ThreadMessageComposerNotice
}

/** What the composer holds after an edit ended without saving: the edited text first, then the old draft. */
internal fun threadMessageEditHandOffText(editedText: String, draftBeforeEdit: String): String =
    if (draftBeforeEdit.isBlank()) editedText else editedText.trimEnd() + "\n\n" + draftBeforeEdit

/** What to do once the edit source (`GET /api/messages/:id/edit`) answered. */
internal sealed interface ThreadMessageEditStart {
    /** Fill the composer with [source] and keep editing. */
    data class Begin(val source: MessageEditSource) : ThreadMessageEditStart

    /** No edit: end the session and say [toast]. */
    data class Refuse(val toast: ThreadMessageEditToast) : ThreadMessageEditStart
}

/** A short toast when an edit can't start or can't be kept. */
internal sealed interface ThreadMessageEditToast {
    data class Expired(val minutes: Int) : ThreadMessageEditToast
    data object LimitReached : ThreadMessageEditToast
    data object Unavailable : ThreadMessageEditToast

    /** 403 `channel_read_only` with nothing changed (edit start): "You can't post here now.", no copy action. */
    data object ReadOnly : ThreadMessageEditToast
    data object StartFailed : ThreadMessageEditToast
    data object SaveFailed : ThreadMessageEditToast
}

internal fun threadMessageEditStart(result: MessageEditSourceResult, windowMinutes: Int): ThreadMessageEditStart =
    when (result) {
        is MessageEditSourceResult.Ready ->
            if (result.source.bodyRevision > MESSAGE_EDIT_MAX_EDITS) {
                ThreadMessageEditStart.Refuse(ThreadMessageEditToast.LimitReached)
            } else {
                ThreadMessageEditStart.Begin(result.source)
            }
        is MessageEditSourceResult.Refused ->
            ThreadMessageEditStart.Refuse(
                when (result.refusal) {
                    MessageMutationRefusal.WindowExpired -> ThreadMessageEditToast.Expired(windowMinutes)
                    MessageMutationRefusal.EditLimitReached -> ThreadMessageEditToast.LimitReached
                    MessageMutationRefusal.ChannelReadOnly -> ThreadMessageEditToast.ReadOnly
                    MessageMutationRefusal.EditUnavailable,
                    MessageMutationRefusal.AlreadyDeleted,
                    MessageMutationRefusal.NotFound -> ThreadMessageEditToast.Unavailable
                    else -> ThreadMessageEditToast.StartFailed
                }
            )
    }

/** What one save's answer does to the edit (design a "过了期限", b). */
internal sealed interface ThreadMessageEditOutcome {
    /** Saved: the composer gets [draftBeforeEdit] back (no agent read-count toast, slock #18119). */
    data class Saved(
        val text: String,
        val bodyRevision: Long?,
        val editedAt: String?,
        val draftBeforeEdit: String,
    ) : ThreadMessageEditOutcome

    /** The box stays open (conflict, too fast, a failure to retry). */
    data class KeepEditing(val session: ThreadMessageEditSession, val toast: ThreadMessageEditToast? = null) : ThreadMessageEditOutcome

    /** The edit ends; the edited text becomes a new-message draft with [notice] above the composer. */
    data class HandOff(val composerText: String, val notice: ThreadMessageComposerNotice) : ThreadMessageEditOutcome

    /** The edit ends (can't post here): the old draft comes back; a toast offers to copy [editedText]. */
    data class ReadOnly(val draftBeforeEdit: String, val editedText: String) : ThreadMessageEditOutcome

    /** "This message can't be edited": the edit ends; the old draft comes back. */
    data class Unavailable(val draftBeforeEdit: String) : ThreadMessageEditOutcome
}

internal fun threadMessageEditOutcome(
    session: ThreadMessageEditSession,
    editedText: String,
    result: MessageEditResult,
): ThreadMessageEditOutcome {
    val handOff = { notice: ThreadMessageComposerNotice ->
        ThreadMessageEditOutcome.HandOff(threadMessageEditHandOffText(editedText, session.draftBeforeEdit), notice)
    }
    val idle = session.copy(saving = false)
    return when (result) {
        is MessageEditResult.Saved ->
            ThreadMessageEditOutcome.Saved(
                text = editedText,
                bodyRevision = result.bodyRevision,
                editedAt = result.editedAt,
                draftBeforeEdit = session.draftBeforeEdit,
            )
        is MessageEditResult.Refused ->
            when (val refusal = result.refusal) {
                is MessageMutationRefusal.RevisionConflict ->
                    ThreadMessageEditOutcome.KeepEditing(
                        idle.copy(
                            conflict = ThreadMessageEditConflict(refusal.currentRevision, refusal.currentContent),
                            rateLimitedSeconds = null,
                        )
                    )
                is MessageMutationRefusal.RateLimited ->
                    ThreadMessageEditOutcome.KeepEditing(idle.copy(rateLimitedSeconds = refusal.retryAfterSeconds))
                MessageMutationRefusal.WindowExpired -> handOff(ThreadMessageComposerNotice.EditExpired(session.windowMinutes))
                MessageMutationRefusal.EditLimitReached -> handOff(ThreadMessageComposerNotice.EditLimitReached)
                MessageMutationRefusal.AlreadyDeleted -> handOff(ThreadMessageComposerNotice.DeletedElsewhere)
                MessageMutationRefusal.NotFound -> handOff(ThreadMessageComposerNotice.NotSaved)
                MessageMutationRefusal.ChannelReadOnly -> ThreadMessageEditOutcome.ReadOnly(session.draftBeforeEdit, editedText)
                MessageMutationRefusal.EditUnavailable -> ThreadMessageEditOutcome.Unavailable(session.draftBeforeEdit)
                is MessageMutationRefusal.Failed ->
                    ThreadMessageEditOutcome.KeepEditing(idle, toast = ThreadMessageEditToast.SaveFailed)
            }
    }
}

/** "See current version": the current text replaces the box, and the edit continues from that version. */
internal fun ThreadMessageEditSession.acceptCurrentVersion(): Pair<ThreadMessageEditSession, String>? {
    val conflict = conflict ?: return null
    return copy(expectedRevision = conflict.currentRevision, conflict = null, rateLimitedSeconds = null) to conflict.currentContent
}

/** "Replace with mine": save the box's text again over the current version. */
internal fun ThreadMessageEditSession.overwriteWithMine(): ThreadMessageEditSession? {
    val conflict = conflict ?: return null
    return copy(expectedRevision = conflict.currentRevision, conflict = null, rateLimitedSeconds = null)
}

/**
 * The message under an open edit changed in realtime (design a, several devices): deleted elsewhere
 * → the edit ends and its text goes to the composer; anything else keeps the box (a conflict, if
 * any, surfaces when saving).
 */
internal fun threadMessageEditRealtimeHandOff(
    session: ThreadMessageEditSession,
    current: RaftThreadMessageItem?,
    editedText: String,
): ThreadMessageEditOutcome.HandOff? {
    if (current == null || (!current.isRetracted && !current.hiddenForMe) || session.loading) return null
    return ThreadMessageEditOutcome.HandOff(
        threadMessageEditHandOffText(editedText, session.draftBeforeEdit),
        ThreadMessageComposerNotice.DeletedElsewhere,
    )
}

/**
 * Kirby (Cody's edge case, web #17893): a save of B failed (say, offline) but reached the server, the
 * person typed on to C, then B's `message:updated` (B's text with its revision) arrives. That is
 * not "saved": the edit stays open with C in the box, and B's confirmed revision becomes the base,
 * so saving C doesn't hit a conflict with itself. The row shows B (the realtime merge). Only an echo
 * of this edit's own last attempt is adopted; another device's edit surfaces as a conflict on save.
 */
internal fun threadMessageEditAdoptOwnEcho(
    session: ThreadMessageEditSession,
    current: RaftThreadMessageItem?,
): ThreadMessageEditSession? {
    if (current == null || current.isRetracted || session.loading || session.saving) return null
    val confirmed = current.bodyRevision ?: return null
    val base = session.expectedRevision ?: return null
    if (confirmed <= base) return null
    val lastText = session.lastAttemptKey?.substringAfter('\u0000', missingDelimiterValue = "") ?: return null
    if (lastText.isEmpty() || current.body != lastText) return null
    return session.copy(expectedRevision = confirmed, originalBody = current.body, conflict = null, rateLimitedSeconds = null)
}

// ---- Delete (design c, slock #18121) -------------------------------------------------------------

/** One open delete confirm dialog. */
internal data class ThreadMessageDeleteRequest(
    val messageId: String,
    val authorName: String,
    val choices: List<ThreadMessageDeleteChoice>,
    val selected: ThreadMessageDeleteChoice = choices.firstOrNull() ?: ThreadMessageDeleteChoice.ForMe,
    val mutableUntilMillis: Long? = null,
    val windowClosed: Boolean = false,
    val windowMinutes: Int = ThreadMessageMutationDefaultWindowMinutes,
) {
    /** Whether the 2-option modal is shown (own message inside its window when opened). */
    val offersForEveryoneOption: Boolean
        get() = ThreadMessageDeleteChoice.ForEveryone in choices

    /** Effective scope: once the 2-minute window closes, only Delete for me remains. */
    val effectiveSelected: ThreadMessageDeleteChoice
        get() = if (windowClosed || !offersForEveryoneOption) ThreadMessageDeleteChoice.ForMe else selected
}

/**
 * Optimistic local deletes on this device while the 5s Undo toast is open or the request is in
 * flight (web `localMessageDeletes.ts`). Kept outside the sticky store state so Undo or a refusal
 * restores the original row verbatim.
 */
internal data class ThreadPendingLocalDeletes(
    /** Message id -> local deletedAt ISO while Delete for everyone waits for Undo or is in flight. */
    val forEveryone: Map<String, String> = emptyMap(),
    /** Message ids hidden for me while waiting for Undo or while PUT .../hidden is in flight. */
    val hiddenForMe: Set<String> = emptySet(),
) {
    val isEmpty: Boolean get() = forEveryone.isEmpty() && hiddenForMe.isEmpty()
}

/** Projects [pending] optimistic deletes onto [this] timeline slice (zero work when empty). */
internal fun ThreadTimelineSlice.withPendingLocalDeletes(
    pending: ThreadPendingLocalDeletes,
    replyMetadataByParentId: Map<String, ThreadReplyMetadata> = emptyMap(),
): ThreadTimelineSlice {
    if (pending.isEmpty) return this
    var changed = false
    val projectedMessages =
        buildList(messages.size) {
            for (message in messages) {
                if (message.id in pending.hiddenForMe && !message.hiddenForMe) {
                    changed = true
                    val replyMeta = replyMetadataByParentId[message.id]
                    val hasRepliesHint =
                        (replyMeta?.replyCount ?: 0) > 0 ||
                            (replyMeta?.inlineReplies?.replyCount ?: 0) > 0
                    if (message.keepsHiddenForMePlaceholder(serverHint = hasRepliesHint)) {
                        add(message.asHiddenForMePlaceholder())
                    }
                    continue
                }
                val localDeletedAt = pending.forEveryone[message.id]
                if (localDeletedAt != null && !message.isRetracted) {
                    changed = true
                    add(
                        message.copy(
                            deletedAt = localDeletedAt,
                            deletedBy = ThreadMessageDeletedByAuthor,
                        ).withoutRetractedContent()
                    )
                    continue
                }
                add(message)
            }
        }
    val projectedOrigin =
        originMessage?.let { origin ->
            when {
                origin.id in pending.hiddenForMe && !origin.hiddenForMe -> {
                    changed = true
                    origin.asHiddenForMePlaceholder()
                }
                pending.forEveryone[origin.id] != null && !origin.isRetracted -> {
                    changed = true
                    origin.copy(
                        deletedAt = pending.forEveryone[origin.id],
                        deletedBy = ThreadMessageDeletedByAuthor,
                    ).withoutRetractedContent()
                }
                else -> origin
            }
        }
    if (!changed) return this
    return copy(
        status = if (projectedMessages.isEmpty() && projectedOrigin == null && status == "content") "empty" else status,
        messages = projectedMessages,
        originMessage = projectedOrigin,
    )
}

// ---- Shown at once, before `message:updated` / `message:hidden` ----------------------------------

/** A mutation this device made, applied to the page before the server's echo arrives. */
internal sealed interface ThreadLocalMessageMutation {
    val messageId: String

    data class Edited(
        override val messageId: String,
        val text: String,
        val bodyRevision: Long?,
        val editedAt: String?,
    ) : ThreadLocalMessageMutation

    data class Deleted(
        override val messageId: String,
        val deletedAt: String,
        val deletedBy: String,
    ) : ThreadLocalMessageMutation

    /** Delete just for me: plain rows leave the list; a thread root with replies keeps its muted placeholder. */
    data class Hidden(
        override val messageId: String,
        val keepPlaceholder: Boolean = false,
    ) : ThreadLocalMessageMutation
}

internal fun RaftThreadMessageItem.withLocalMessageMutation(mutation: ThreadLocalMessageMutation): RaftThreadMessageItem =
    when (mutation) {
        is ThreadLocalMessageMutation.Edited ->
            if (isRetracted || hiddenForMe) this else withLocalEdit(mutation.text, mutation.bodyRevision, mutation.editedAt)
        is ThreadLocalMessageMutation.Deleted ->
            copy(deletedAt = deletedAt ?: mutation.deletedAt, deletedBy = deletedBy ?: mutation.deletedBy).withoutRetractedContent()
        is ThreadLocalMessageMutation.Hidden -> this
    }

internal fun RaftThreadScreenPayload.withLocalMessageMutation(mutation: ThreadLocalMessageMutation): RaftThreadScreenPayload {
    val id = mutation.messageId.trim()
    if (id.isBlank()) return this
    if (mutation is ThreadLocalMessageMutation.Hidden) {
        return withMessageHidden(id, mutation.keepPlaceholder)
    }
    return copy(
        messages = messages.map { message -> if (message.id == id) message.withLocalMessageMutation(mutation) else message },
        originMessage = originMessage?.let { message -> if (message.id == id) message.withLocalMessageMutation(mutation) else message },
    )
}
