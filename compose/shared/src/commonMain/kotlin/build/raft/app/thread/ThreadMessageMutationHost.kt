package build.raft.app.thread

import build.raft.app.data.MESSAGE_HIDE_FOR_ME_ROUTE_READY
import build.raft.app.data.MessageDeleteResult
import build.raft.app.data.MessageEditResult
import build.raft.app.data.MessageEditSourceResult
import build.raft.app.data.MessageHideResult
import build.raft.app.data.MessageMutationRefusal
import build.raft.app.data.RaftMessageMutationApi
import build.raft.app.data.ScreenError
import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/*
 * Message edit & delete, the page's state (`#proj-mobile:#523`, flag `message_edit_delete_v0`).
 * One per conversation page, only while the flag is on (off: no host, every surface unchanged).
 * The rules are in ThreadMessageMutation.kt; the Compose side in ThreadMessageMutationViews.kt.
 */

/** The composer, as the edit sees it: what it holds now, and putting text into it. */
internal interface ThreadMessageEditComposerPort {
    fun currentText(): String

    fun replaceText(text: String, focus: Boolean)
}

/** A toast the host asks for; the Compose side words it ([showThreadMessageMutationToast]). */
internal sealed interface ThreadMessageMutationToast {
    data class EditReceipt(val agents: Int) : ThreadMessageMutationToast

    data class DeleteReceipt(val agents: Int) : ThreadMessageMutationToast

    data class Edit(val toast: ThreadMessageEditToast, val error: ScreenError? = null) : ThreadMessageMutationToast

    /** 403 `channel_read_only` while saving changed text (design b, web #17893 `readOnlyUnsaved`): offers to copy [editedText]. */
    data class ReadOnly(val editedText: String) : ThreadMessageMutationToast

    data class DeleteExpired(val minutes: Int) : ThreadMessageMutationToast

    data class DeleteFailed(val error: ScreenError?) : ThreadMessageMutationToast

    data object Hidden : ThreadMessageMutationToast
}

@OptIn(ExperimentalUuidApi::class)
internal class ThreadMessageMutationHost(
    val serverId: String,
    private val api: RaftMessageMutationApi,
    private val composer: ThreadMessageEditComposerPort,
    private val applyLocal: (ThreadLocalMessageMutation) -> Unit,
    private val toast: (ThreadMessageMutationToast) -> Unit,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val nowIso: () -> String = { Clock.System.now().toString() },
    private val newRequestId: () -> String = { Uuid.random().toString() },
    /** Delete → just for me needs the server's hide route (unpublished): off until it ships. */
    val hideForMeAvailable: Boolean = MESSAGE_HIDE_FOR_ME_ROUTE_READY,
) {
    private val _editSession = MutableStateFlow<ThreadMessageEditSession?>(null)
    val editSession: StateFlow<ThreadMessageEditSession?> = _editSession.asStateFlow()

    private val _composerNotice = MutableStateFlow<ThreadMessageComposerNotice?>(null)
    val composerNotice: StateFlow<ThreadMessageComposerNotice?> = _composerNotice.asStateFlow()

    private val _deleteRequest = MutableStateFlow<ThreadMessageDeleteRequest?>(null)
    val deleteRequest: StateFlow<ThreadMessageDeleteRequest?> = _deleteRequest.asStateFlow()

    fun abilityFor(message: RaftThreadMessageItem, canPost: Boolean): ThreadMessageMutationAbility =
        threadMessageMutationAbility(message, nowMillis(), canPost, hideForMeAvailable)

    // ---- Edit ------------------------------------------------------------------------------

    /**
     * Edit (design a/b): asks the server for the current text and version first
     * (`GET /api/messages/:id/edit`; lists and realtime don't carry the version), showing the
     * editing bar in its loading state meanwhile, then puts the text in the composer and saves
     * against that version. The composer is not touched until the answer: if the edit can't start,
     * the page is left as it was (an earlier open edit stays open) and a toast says why, with the
     * trace ID when the request failed. Whatever the composer held comes back when the edit ends.
     */
    fun startEdit(message: RaftThreadMessageItem) {
        val previous = _editSession.value
        // Same message, or a save still in flight (its answer decides what the composer holds).
        if (previous?.messageId == message.id || previous?.saving == true) return
        val draftBefore = previous?.draftBeforeEdit ?: composer.currentText()
        val session =
            ThreadMessageEditSession(
                messageId = message.id,
                originalBody = message.body,
                draftBeforeEdit = draftBefore,
                windowMinutes = message.mutationWindowMinutes(),
            )
        _editSession.value = session
        scope.launch {
            val result = api.editSource(ServerId(serverId), message.id)
            // Cancelled, or another Edit tapped meanwhile: this answer is stale.
            if (_editSession.value !== session) return@launch
            when (val start = threadMessageEditStart(result, session.windowMinutes)) {
                is ThreadMessageEditStart.Begin -> {
                    _composerNotice.value = null
                    _editSession.value =
                        session.copy(
                            loading = false,
                            originalBody = start.source.content,
                            expectedRevision = start.source.bodyRevision,
                            // The composer stays typeable while the version loads: what was typed
                            // meanwhile is the draft that comes back when the edit ends, never lost.
                            draftBeforeEdit = if (previous == null) composer.currentText() else session.draftBeforeEdit,
                        )
                    composer.replaceText(start.source.content, focus = true)
                }
                is ThreadMessageEditStart.Refuse -> {
                    // An earlier edit that was open (not one still loading: its answer was dropped) stays open.
                    // The composer is not touched, so nothing typed is ever discarded.
                    _editSession.value = previous?.takeUnless { it.loading }
                    val error = ((result as? MessageEditSourceResult.Refused)?.refusal as? MessageMutationRefusal.Failed)?.error
                    val typed = composer.currentText()
                    if (start.toast == ThreadMessageEditToast.ReadOnly && typed != draftBefore && typed.isNotBlank()) {
                        // Kirby: text changed while the box was open → "…so your edit wasn't saved." + copy.
                        toast(ThreadMessageMutationToast.ReadOnly(typed))
                    } else {
                        toast(ThreadMessageMutationToast.Edit(start.toast, error))
                    }
                }
            }
        }
    }

    /** × on the editing bar: the original stays, the composer gets its old draft back. */
    fun cancelEdit() {
        val session = _editSession.value ?: return
        _editSession.value = null
        composer.replaceText(session.draftBeforeEdit, focus = false)
    }

    /**
     * The composer's send while an edit is open: saves [text] (PATCH). True: the send was the edit's
     * (handled, or ignored while loading / saving); false: no edit, send as usual.
     */
    fun submitEdit(text: String): Boolean {
        val session = _editSession.value ?: return false
        if (session.loading || session.saving) return true
        val expected = session.expectedRevision ?: return true
        if (text.isBlank()) return true
        if (text == session.originalBody && session.conflict == null) {
            cancelEdit()
            return true
        }
        val (withId, requestId) = session.requestIdFor(text, expected, newRequestId)
        val saving = withId.copy(saving = true, rateLimitedSeconds = null)
        _editSession.value = saving
        val boxAtSubmit = composer.currentText()
        scope.launch {
            val result = api.edit(ServerId(serverId), session.messageId, text, expected, requestId)
            val stillOpen = _editSession.value?.messageId == session.messageId
            // The box stays typeable while the save is in flight (web #17893, Cody): an edit that
            // ends here hands over / offers to copy what the box holds NOW if the user kept typing,
            // falling back to the submitted text when unchanged or cleared. A saved edit is still
            // the submitted text.
            val boxNow = if (stillOpen) composer.currentText() else ""
            val latest =
                if (stillOpen && boxNow != boxAtSubmit) {
                    boxNow.takeIf(String::isNotBlank) ?: text
                } else {
                    text
                }
            when (val outcome = threadMessageEditOutcome(saving, latest, result)) {
                is ThreadMessageEditOutcome.Saved -> {
                    applyLocal(ThreadLocalMessageMutation.Edited(session.messageId, text, outcome.bodyRevision, outcome.editedAt))
                    if (stillOpen) {
                        _editSession.value = null
                        composer.replaceText(outcome.draftBeforeEdit, focus = false)
                    }
                    outcome.receiptAgents?.let { toast(ThreadMessageMutationToast.EditReceipt(it)) }
                }
                is ThreadMessageEditOutcome.KeepEditing -> {
                    if (stillOpen) _editSession.value = outcome.session
                    val error = ((result as? MessageEditResult.Refused)?.refusal as? MessageMutationRefusal.Failed)?.error
                    outcome.toast?.let { toast(ThreadMessageMutationToast.Edit(it, error)) }
                }
                is ThreadMessageEditOutcome.HandOff -> {
                    if (stillOpen) {
                        _editSession.value = null
                        composer.replaceText(outcome.composerText, focus = true)
                        _composerNotice.value = outcome.notice
                    }
                }
                is ThreadMessageEditOutcome.ReadOnly -> {
                    if (stillOpen) {
                        _editSession.value = null
                        composer.replaceText(outcome.draftBeforeEdit, focus = false)
                    }
                    // Like web #17893: the copy action only when the text was changed.
                    if (outcome.editedText == saving.originalBody) {
                        toast(ThreadMessageMutationToast.Edit(ThreadMessageEditToast.ReadOnly))
                    } else {
                        toast(ThreadMessageMutationToast.ReadOnly(outcome.editedText))
                    }
                }
                is ThreadMessageEditOutcome.Unavailable -> {
                    if (stillOpen) {
                        _editSession.value = null
                        composer.replaceText(outcome.draftBeforeEdit, focus = false)
                    }
                    toast(ThreadMessageMutationToast.Edit(ThreadMessageEditToast.Unavailable))
                }
            }
        }
        return true
    }

    /** 「看看现在的版本」: the current text replaces the box; the edit goes on from that version. */
    fun viewCurrentVersion() {
        val (next, content) = _editSession.value?.acceptCurrentVersion() ?: return
        _editSession.value = next.copy(originalBody = content)
        composer.replaceText(content, focus = true)
    }

    /** 「用我的覆盖」: saves the box's text again over the current version. */
    fun overwriteWithMine(text: String = composer.currentText()) {
        val next = _editSession.value?.overwriteWithMine() ?: return
        _editSession.value = next
        submitEdit(text)
    }

    fun dismissComposerNotice() {
        _composerNotice.value = null
    }

    /** A plain message went out: the hint line about an earlier hand-off has done its job. */
    fun onComposerSent() {
        _composerNotice.value = null
    }

    /**
     * The page's messages changed (realtime, refresh): the message under an open edit was deleted
     * elsewhere (the edit ends), or the late echo of this edit's own failed save arrived (the edit
     * stays open on the box's text, from the confirmed version).
     */
    fun onMessagesChanged(find: (String) -> RaftThreadMessageItem?) {
        val session = _editSession.value ?: return
        val current = find(session.messageId)
        threadMessageEditAdoptOwnEcho(session, current)?.let {
            _editSession.value = it
            return
        }
        val handOff = threadMessageEditRealtimeHandOff(session, current, composer.currentText()) ?: return
        _editSession.value = null
        composer.replaceText(handOff.composerText, focus = true)
        _composerNotice.value = handOff.notice
    }

    // ---- Delete ----------------------------------------------------------------------------

    /** Delete in a message's menu (design c): opens the confirm with the choices it has now. */
    fun requestDelete(message: RaftThreadMessageItem, canPost: Boolean) {
        val choices = threadMessageDeleteChoices(abilityFor(message, canPost))
        if (choices.isEmpty()) {
            val until = message.mutableUntilEpochMillis()
            if (message.isViewerOwnHumanMessage() && until != null && nowMillis() >= until) {
                toast(ThreadMessageMutationToast.DeleteExpired(message.mutationWindowMinutes()))
            }
            return
        }
        _deleteRequest.value =
            ThreadMessageDeleteRequest(
                messageId = message.id,
                authorName = message.authorName,
                choices = choices,
                windowMinutes = message.mutationWindowMinutes(),
            )
    }

    fun selectDeleteChoice(choice: ThreadMessageDeleteChoice) {
        _deleteRequest.value = _deleteRequest.value?.takeIf { !it.working && choice in it.choices }?.copy(selected = choice)
            ?: _deleteRequest.value
    }

    fun dismissDelete() {
        if (_deleteRequest.value?.working == true) return
        _deleteRequest.value = null
    }

    fun confirmDelete() {
        val request = _deleteRequest.value?.takeIf { !it.working } ?: return
        _deleteRequest.value = request.copy(working = true)
        scope.launch {
            when (request.selected) {
                ThreadMessageDeleteChoice.ForEveryone -> finishDeleteForEveryone(request)
                ThreadMessageDeleteChoice.ForMe -> finishHideForMe(request)
            }
        }
    }

    private suspend fun finishDeleteForEveryone(request: ThreadMessageDeleteRequest) {
        when (val result = api.deleteForEveryone(ServerId(serverId), request.messageId)) {
            is MessageDeleteResult.Deleted -> {
                _deleteRequest.value = null
                applyLocal(
                    ThreadLocalMessageMutation.Deleted(
                        messageId = request.messageId,
                        deletedAt = result.deletedAt ?: nowIso(),
                        deletedBy = result.deletedBy ?: ThreadMessageDeletedByAuthor,
                    )
                )
                endEditOf(request.messageId)
                threadMessageMutationReceiptAgents(result.readByAgents)?.let { toast(ThreadMessageMutationToast.DeleteReceipt(it)) }
            }
            is MessageDeleteResult.Refused ->
                when (val refusal = result.refusal) {
                    MessageMutationRefusal.WindowExpired -> {
                        _deleteRequest.value = null
                        toast(ThreadMessageMutationToast.DeleteExpired(request.windowMinutes))
                    }
                    // Already gone: `message:updated` brings the placeholder; nothing to say.
                    MessageMutationRefusal.AlreadyDeleted, MessageMutationRefusal.NotFound -> {
                        _deleteRequest.value = null
                        endEditOf(request.messageId)
                    }
                    else -> {
                        // The dialog stays open to try again.
                        _deleteRequest.value = request.copy(working = false)
                        toast(ThreadMessageMutationToast.DeleteFailed((refusal as? MessageMutationRefusal.Failed)?.error))
                    }
                }
        }
    }

    private suspend fun finishHideForMe(request: ThreadMessageDeleteRequest) {
        when (val result = api.hideForMe(ServerId(serverId), request.messageId)) {
            MessageHideResult.Done -> {
                _deleteRequest.value = null
                applyLocal(ThreadLocalMessageMutation.Hidden(request.messageId))
                endEditOf(request.messageId)
                toast(ThreadMessageMutationToast.Hidden)
            }
            is MessageHideResult.Refused -> {
                _deleteRequest.value = request.copy(working = false)
                toast(ThreadMessageMutationToast.DeleteFailed((result.refusal as? MessageMutationRefusal.Failed)?.error))
            }
        }
    }

    /** The message under an open edit is gone from here: the edit ends, the old draft comes back. */
    private fun endEditOf(messageId: String) {
        val session = _editSession.value?.takeIf { it.messageId == messageId } ?: return
        _editSession.value = null
        composer.replaceText(session.draftBeforeEdit, focus = false)
    }
}
