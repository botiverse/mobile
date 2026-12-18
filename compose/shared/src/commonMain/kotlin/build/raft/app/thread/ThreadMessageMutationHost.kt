package build.raft.app.thread

import build.raft.app.data.MESSAGE_HIDE_FOR_ME_ROUTE_READY
import build.raft.app.data.MessageDeleteResult
import build.raft.app.data.MessageEditResult
import build.raft.app.data.MessageEditSourceResult
import build.raft.app.data.MessageHideResult
import build.raft.app.data.MessageMutationRefusal
import build.raft.app.data.RaftLocalMessageDeleteOverlay
import build.raft.app.data.RaftMessageMutationApi
import build.raft.app.data.RaftPendingMessageDeleteLogoutFlusher
import build.raft.app.data.ScreenError
import build.raft.app.model.ServerId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/*
 * Message edit & delete, the page's state (`#proj-mobile:#523`, `#proj-chat:#65`, flag
 * `message_edit_delete_v0`). One per conversation page, only while the flag is on (off: no host,
 * every surface unchanged). The rules are in ThreadMessageMutation.kt; the Compose side in
 * ThreadMessageMutationViews.kt.
 *
 * Delete with pre-submit 5s Undo (`slock#18121`, Tenny eefc2a74):
 * - Confirming closes the dialog immediately, applies an optimistic local delete overlay
 *   ([pendingLocalDeletes]) and shows a 5-second Undo toast without sending any network request.
 * - Tapping Undo restores the row verbatim and never hits the network.
 * - When the 5s window closes, or when a second delete replaces the Undo toast, or when the app
 *   backgrounds / leaves the screen ([flushAllPendingDeletes]), the HTTP request (`PUT .../hidden`
 *   or `DELETE /api/messages/:id`) is flushed on [flushScope] (application-lived so leaving the
 *   screen never cancels the delete).
 * - A Delete for everyone confirmed within `5s + 3s` of its 2-minute window end skips the Undo
 *   wait, shows a plain "Deleted" toast and sends immediately.
 * - No verbose "N agents may have seen it" receipt toast after edit or delete (`slock#18119`).
 */

/** The composer, as the edit sees it: what it holds now, and putting text into it. */
internal interface ThreadMessageEditComposerPort {
    fun currentText(): String

    fun replaceText(text: String, focus: Boolean)
}

/** A toast the host asks for; the Compose side words it ([showThreadMessageMutationToast]). */
internal sealed interface ThreadMessageMutationToast {
    data class Edit(val toast: ThreadMessageEditToast, val error: ScreenError? = null) : ThreadMessageMutationToast

    /** 403 `channel_read_only` while saving changed text (design b, web #17893 `readOnlyUnsaved`): offers to copy [editedText]. */
    data class ReadOnly(val editedText: String) : ThreadMessageMutationToast

    /**
     * Pre-submit 5-second Undo toast shown after confirming one or more deletes (`slock#18121`,
     * `7f07e499`): consecutive deletes coalesce into one toast (`count > 1`) whose [onUndo]
     * restores all waiting deletes together.
     */
    data class DeleteUndo(
        val count: Int,
        val singleChoice: ThreadMessageDeleteChoice?,
        val durationMillis: Long,
        val onUndo: () -> Unit,
    ) : ThreadMessageMutationToast

    /** Plain "Deleted" toast when a Delete for everyone is sent at once near the 2-minute window end. */
    data object DeletedPlain : ThreadMessageMutationToast

    data class DeleteExpired(val minutes: Int) : ThreadMessageMutationToast

    data class DeleteFailed(val error: ScreenError?) : ThreadMessageMutationToast

    data class DeleteForMeFailed(val error: ScreenError?) : ThreadMessageMutationToast
}

@OptIn(ExperimentalUuidApi::class)
internal class ThreadMessageMutationHost(
    val serverId: String,
    private val api: RaftMessageMutationApi,
    private val composer: ThreadMessageEditComposerPort,
    private val applyLocal: (ThreadLocalMessageMutation) -> Unit,
    private val toast: (ThreadMessageMutationToast) -> Unit,
    private val scope: CoroutineScope,
    /**
     * Application-lived scope used to execute flushed delete requests so navigating away or
     * backgrounding the app never cancels an already-confirmed delete. Defaults to [scope] in tests.
     */
    private val flushScope: CoroutineScope = scope,
    /**
     * Optional Undo-toast presenter that returns a dismiss handle so [undoDelete] /
     * [flushAllPendingDeletes] can dismiss the Undo toast cleanly. Defaults to forwarding to [toast].
     */
    private val showUndoToast: (ThreadMessageMutationToast.DeleteUndo) -> (() -> Unit)? = { undoToast ->
        toast(undoToast)
        null
    },
    /** Called after `PUT /api/messages/:id/hidden` succeeds (e.g. to invalidate cached quotes). */
    private val onMessageHiddenConfirmed: ((messageId: String, channelId: String, hiddenForMe: Boolean) -> Unit)? = null,
    /**
     * Whether [serverId] is still the active server (and same signed-in account) when an async
     * delete outcome returns (`slock#18121` `7f07e499` + `169a1cfe`).
     */
    private val isActiveServer: () -> Boolean = { true },
    /**
     * Session epoch counter (`slock#18121` `169a1cfe`): incremented on logout/account switch so
     * late responses from an earlier account are fenced out even if the next account uses the same server.
     */
    private val sessionGeneration: () -> Long = RaftPendingMessageDeleteLogoutFlusher::currentSessionGeneration,
    /**
     * Called when Undo or refusal restores one or more rows, with restored message IDs ordered
     * newest-to-oldest (`slock#18121` `169a1cfe`) so callers can focus the newest visible row.
     */
    private val onRowsRestored: ((restoredMessageIdsNewestFirst: List<String>) -> Unit)? = null,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val nowIso: () -> String = { Clock.System.now().toString() },
    private val newRequestId: () -> String = { Uuid.random().toString() },
    /** Delete → just for me (`PUT /api/messages/:id/hidden`, `slock#18123`), behind `message_edit_delete_v0`. */
    val hideForMeAvailable: Boolean = MESSAGE_HIDE_FOR_ME_ROUTE_READY,
    /** Process-wide local delete overlay so Agent Profile Now Card hides deleted previews immediately (`slock#19515`). */
    private val processLocalDeleteOverlay: RaftLocalMessageDeleteOverlay? = null,
) {
    private class PendingDeleteEntry(
        val serverId: String,
        val sessionGeneration: Long,
        val request: ThreadMessageDeleteRequest,
        val choice: ThreadMessageDeleteChoice,
        var deadlineJob: Job? = null,
    )

    private data class HeldDeleteToast(
        val serverId: String,
        val sessionGeneration: Long,
        val toast: ThreadMessageMutationToast,
    )

    private val pendingLock = SynchronizedObject()
    private val pendingDeleteEntries = LinkedHashMap<String, PendingDeleteEntry>()
    private val heldToasts = mutableListOf<HeldDeleteToast>()
    private val awaitingTimelineForEveryone = LinkedHashSet<String>()
    private val awaitingTimelineHiddenForMe = LinkedHashSet<String>()
    private var lastObservedMessageLookup: ((String) -> RaftThreadMessageItem?)? = null
    private var undoTimerJob: Job? = null
    private var undoToastDismiss: (() -> Unit)? = null

    private val _editSession = MutableStateFlow<ThreadMessageEditSession?>(null)
    val editSession: StateFlow<ThreadMessageEditSession?> = _editSession.asStateFlow()

    private val _composerNotice = MutableStateFlow<ThreadMessageComposerNotice?>(null)
    val composerNotice: StateFlow<ThreadMessageComposerNotice?> = _composerNotice.asStateFlow()

    private val _deleteRequest = MutableStateFlow<ThreadMessageDeleteRequest?>(null)
    val deleteRequest: StateFlow<ThreadMessageDeleteRequest?> = _deleteRequest.asStateFlow()

    private val _pendingLocalDeletes = MutableStateFlow(ThreadPendingLocalDeletes())
    val pendingLocalDeletes: StateFlow<ThreadPendingLocalDeletes> = _pendingLocalDeletes.asStateFlow()

    internal fun currentTimeMillis(): Long = nowMillis()

    fun abilityFor(message: RaftThreadMessageItem, canPost: Boolean): ThreadMessageMutationAbility =
        threadMessageMutationAbility(message, nowMillis(), canPost, hideForMeAvailable)

    fun isDeletePending(messageId: String): Boolean =
        synchronized(pendingLock) { messageId in pendingDeleteEntries }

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
                    // No agent read-count receipt toast after editing (`slock#18119`).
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
        synchronized(pendingLock) {
            lastObservedMessageLookup = find
        }
        pruneConfirmedPendingLocalDeletes(find)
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

    // ---- Delete (2-option modal + 2-minute live rule + 5s pre-submit Undo + background flush) ----

    /** Delete in a message's menu (design c, `slock#18121`): opens the confirm with the choices it has now. */
    fun requestDelete(message: RaftThreadMessageItem, canPost: Boolean) {
        val now = nowMillis()
        val ability = threadMessageMutationAbility(message, now, canPost, hideForMeAvailable)
        val choices = threadMessageDeleteChoices(ability)
        if (choices.isEmpty()) {
            val until = message.mutableUntilEpochMillis()
            if (message.isViewerOwnHumanMessage() && until != null && now >= until) {
                toast(ThreadMessageMutationToast.DeleteExpired(message.mutationWindowMinutes()))
            }
            return
        }
        val until = message.mutableUntilEpochMillis()
        val closed = until != null && now >= until
        _deleteRequest.value =
            ThreadMessageDeleteRequest(
                messageId = message.id,
                authorName = message.authorName,
                choices = choices,
                selected = if (ThreadMessageDeleteChoice.ForEveryone in choices && !closed) {
                    ThreadMessageDeleteChoice.ForEveryone
                } else {
                    ThreadMessageDeleteChoice.ForMe
                },
                mutableUntilMillis = until,
                windowClosed = closed,
                windowMinutes = message.mutationWindowMinutes(),
            )
    }

    fun selectDeleteChoice(choice: ThreadMessageDeleteChoice) {
        _deleteRequest.update { current ->
            if (current == null) return@update null
            if (choice !in current.choices) return@update current
            if (choice == ThreadMessageDeleteChoice.ForEveryone && current.windowClosed) return@update current
            current.copy(selected = choice)
        }
    }

    /** Called when the 2-minute author window expires while the delete modal is open (`slock#18121`). */
    fun onDeleteWindowClosed(messageId: String) {
        _deleteRequest.update { current ->
            if (current == null || current.messageId != messageId || current.windowClosed) return@update current
            current.copy(
                windowClosed = true,
                selected = ThreadMessageDeleteChoice.ForMe,
            )
        }
    }

    fun dismissDelete() {
        _deleteRequest.value = null
    }

    /**
     * Confirms the open delete dialog: closes it immediately, applies the local optimistic state,
     * and either joins the coalesced 5-second pre-submit Undo toast or (for a Delete for everyone
     * near the end of its 2-minute window) sends immediately (`slock#18121` `7f07e499`).
     */
    fun confirmDelete() {
        val request = _deleteRequest.value ?: return
        _deleteRequest.value = null
        val now = nowMillis()
        val windowClosedNow = request.windowClosed || (request.mutableUntilMillis != null && now >= request.mutableUntilMillis)
        val choice =
            if (windowClosedNow || !request.offersForEveryoneOption) {
                ThreadMessageDeleteChoice.ForMe
            } else {
                request.effectiveSelected
            }
        endEditOf(request.messageId)
        val alreadyPending = synchronized(pendingLock) { request.messageId in pendingDeleteEntries }
        if (alreadyPending) return
        applyPendingLocalDelete(request.messageId, choice)
        val capturedServerId = serverId
        val capturedGeneration = sessionGeneration()
        if (sendsMessageDeleteAtOnce(request.mutableUntilMillis, choice, now)) {
            val hasWaitingUndo = synchronized(pendingLock) { pendingDeleteEntries.isNotEmpty() }
            // Keep any active Undo toast undisturbed; the row's own deleted notice already confirms it.
            if (!hasWaitingUndo) {
                toast(ThreadMessageMutationToast.DeletedPlain)
            }
            flushScope.launch { sendConfirmedDelete(capturedServerId, capturedGeneration, request, choice) }
            return
        }
        val entry =
            PendingDeleteEntry(
                serverId = capturedServerId,
                sessionGeneration = capturedGeneration,
                request = request,
                choice = choice,
            )
        val deadlineDelayMs =
            if (choice == ThreadMessageDeleteChoice.ForEveryone && request.mutableUntilMillis != null) {
                (request.mutableUntilMillis - ThreadMessageDeleteSendMarginMillis - now).coerceAtLeast(0L)
            } else {
                null
            }
        synchronized(pendingLock) {
            pendingDeleteEntries[request.messageId] = entry
            if (deadlineDelayMs != null) {
                entry.deadlineJob =
                    flushScope.launch {
                        delay(deadlineDelayMs)
                        flushPendingDelete(request.messageId)
                    }
            }
        }
        refreshCoalescedUndoToastLocked(restartTimer = true)
    }

    /** Cancels every waiting delete before any network request is sent and restores all rows locally. */
    fun undoAllPendingDeletes() {
        val (drained, timerToCancel, dismissToInvoke) =
            synchronized(pendingLock) {
                val snapshot = pendingDeleteEntries.values.toList()
                pendingDeleteEntries.clear()
                val timer = undoTimerJob
                undoTimerJob = null
                val dismiss = undoToastDismiss
                undoToastDismiss = null
                Triple(snapshot, timer, dismiss)
            }
        timerToCancel?.cancel()
        dismissToInvoke?.invoke()
        for (entry in drained) {
            entry.deadlineJob?.cancel()
            clearPendingLocalDelete(entry.request.messageId, entry.choice)
        }
        if (drained.isNotEmpty()) {
            // Newest-to-oldest order so callers focus the newest restored row still visible (`slock#18121` `169a1cfe`).
            onRowsRestored?.invoke(drained.asReversed().map { it.request.messageId })
        }
        drainHeldToastsIfUndoClosed()
    }

    /** Cancels one waiting delete before any network request is sent and updates the coalesced toast. */
    fun undoDelete(messageId: String) {
        val entry = takePendingEntry(messageId) ?: return
        entry.deadlineJob?.cancel()
        clearPendingLocalDelete(messageId, entry.choice)
        onRowsRestored?.invoke(listOf(messageId))
        refreshCoalescedUndoToastLocked(restartTimer = false)
    }

    /**
     * Flushes one pending delete immediately onto [flushScope] (e.g. when its 2-minute hard
     * deadline is 3s away) and updates or dismisses the coalesced Undo toast for remaining items.
     */
    fun flushPendingDelete(messageId: String) {
        val entry = takePendingEntry(messageId) ?: return
        entry.deadlineJob?.cancel()
        refreshCoalescedUndoToastLocked(restartTimer = false)
        flushScope.launch { sendConfirmedDelete(entry.serverId, entry.sessionGeneration, entry.request, entry.choice) }
    }

    /**
     * Flushes every pending Undo-window delete immediately onto [flushScope] (called when the app
     * backgrounds, leaves the screen, or destroys the page scope so deletes are never dropped).
     */
    fun flushAllPendingDeletes(): List<Job> {
        val (drained, timerToCancel, dismissToInvoke) =
            synchronized(pendingLock) {
                if (pendingDeleteEntries.isEmpty()) return emptyList()
                val snapshot = pendingDeleteEntries.values.toList()
                pendingDeleteEntries.clear()
                val timer = undoTimerJob
                undoTimerJob = null
                val dismiss = undoToastDismiss
                undoToastDismiss = null
                Triple(snapshot, timer, dismiss)
            }
        timerToCancel?.cancel()
        dismissToInvoke?.invoke()
        drainHeldToastsIfUndoClosed()
        return drained.map { entry ->
            entry.deadlineJob?.cancel()
            flushScope.launch { sendConfirmedDelete(entry.serverId, entry.sessionGeneration, entry.request, entry.choice) }
        }
    }

    /**
     * Sign-out / account-switch hook (`slock#18121` `169a1cfe`): flushes pending deletes first
     * while the session token is still valid, then forgets all local delete overlays and queued
     * toasts so the next account on this device never sees messages hidden by the previous account.
     */
    suspend fun endForSignOutAndJoin() {
        val jobs = flushAllPendingDeletes()
        forgetLocalDeleteState()
        for (job in jobs) {
            runCatching { job.join() }
        }
    }

    /** Clears all local delete state, queued failure toasts, and any open delete dialog. */
    fun forgetLocalDeleteState() {
        synchronized(pendingLock) {
            heldToasts.clear()
            awaitingTimelineForEveryone.clear()
            awaitingTimelineHiddenForMe.clear()
            lastObservedMessageLookup = null
        }
        _deleteRequest.value = null
        _pendingLocalDeletes.value = ThreadPendingLocalDeletes()
    }

    private fun refreshCoalescedUndoToastLocked(restartTimer: Boolean) {
        val (count, singleChoice, oldTimer, oldDismiss) =
            synchronized(pendingLock) {
                val items = pendingDeleteEntries.values.toList()
                val timer = if (restartTimer || items.isEmpty()) undoTimerJob.also { undoTimerJob = null } else null
                val dismiss = undoToastDismiss.also { undoToastDismiss = null }
                Quad(items.size, items.singleOrNull()?.choice, timer, dismiss)
            }
        oldTimer?.cancel()
        oldDismiss?.invoke()
        if (count == 0) {
            drainHeldToastsIfUndoClosed()
            return
        }
        val newDismiss =
            showUndoToast(
                ThreadMessageMutationToast.DeleteUndo(
                    count = count,
                    singleChoice = singleChoice,
                    durationMillis = ThreadMessageDeleteUndoMillis,
                    onUndo = ::undoAllPendingDeletes,
                )
            )
        val shouldDismissImmediately =
            synchronized(pendingLock) {
                if (pendingDeleteEntries.isEmpty()) {
                    true
                } else {
                    undoToastDismiss = newDismiss
                    if (restartTimer) {
                        undoTimerJob =
                            flushScope.launch {
                                delay(ThreadMessageDeleteUndoMillis)
                                flushAllPendingDeletes()
                            }
                    }
                    false
                }
            }
        if (shouldDismissImmediately) {
            newDismiss?.invoke()
            drainHeldToastsIfUndoClosed()
        }
    }

    private fun showOrHoldDeleteFailureToast(
        targetServerId: String,
        sentSessionGeneration: Long,
        failureToast: ThreadMessageMutationToast,
    ) {
        val hold =
            synchronized(pendingLock) {
                if (pendingDeleteEntries.isNotEmpty()) {
                    heldToasts += HeldDeleteToast(targetServerId, sentSessionGeneration, failureToast)
                    true
                } else {
                    false
                }
            }
        if (!hold && sessionGeneration() == sentSessionGeneration && isActiveServer() && targetServerId == serverId) {
            toast(failureToast)
        }
    }

    private fun drainHeldToastsIfUndoClosed() {
        val toShow =
            synchronized(pendingLock) {
                if (pendingDeleteEntries.isNotEmpty() || heldToasts.isEmpty()) return
                val snapshot = heldToasts.toList()
                heldToasts.clear()
                snapshot
            }
        val currentGeneration = sessionGeneration()
        for (held in toShow) {
            // Drop any held refusal/failure toast if the user switched servers or signed out meanwhile (`169a1cfe`).
            if (held.sessionGeneration == currentGeneration && isActiveServer() && held.serverId == serverId) {
                toast(held.toast)
            }
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun takePendingEntry(messageId: String): PendingDeleteEntry? =
        synchronized(pendingLock) { pendingDeleteEntries.remove(messageId) }

    private fun applyPendingLocalDelete(messageId: String, choice: ThreadMessageDeleteChoice) {
        synchronized(pendingLock) {
            when (choice) {
                ThreadMessageDeleteChoice.ForEveryone -> awaitingTimelineForEveryone.remove(messageId)
                ThreadMessageDeleteChoice.ForMe -> awaitingTimelineHiddenForMe.remove(messageId)
            }
        }
        _pendingLocalDeletes.update { current ->
            when (choice) {
                ThreadMessageDeleteChoice.ForEveryone ->
                    current.copy(forEveryone = current.forEveryone + (messageId to nowIso()))
                ThreadMessageDeleteChoice.ForMe ->
                    current.copy(hiddenForMe = current.hiddenForMe + messageId)
            }
        }
        when (choice) {
            ThreadMessageDeleteChoice.ForEveryone -> processLocalDeleteOverlay?.markPendingForEveryone(messageId)
            ThreadMessageDeleteChoice.ForMe -> processLocalDeleteOverlay?.markHiddenForMe(messageId)
        }
    }

    private fun clearPendingLocalDelete(
        messageId: String,
        choice: ThreadMessageDeleteChoice,
        restoreInProcessOverlay: Boolean = true,
    ) {
        synchronized(pendingLock) {
            when (choice) {
                ThreadMessageDeleteChoice.ForEveryone -> awaitingTimelineForEveryone.remove(messageId)
                ThreadMessageDeleteChoice.ForMe -> awaitingTimelineHiddenForMe.remove(messageId)
            }
        }
        _pendingLocalDeletes.update { current ->
            when (choice) {
                ThreadMessageDeleteChoice.ForEveryone ->
                    if (messageId in current.forEveryone) current.copy(forEveryone = current.forEveryone - messageId) else current
                ThreadMessageDeleteChoice.ForMe ->
                    if (messageId in current.hiddenForMe) current.copy(hiddenForMe = current.hiddenForMe - messageId) else current
            }
        }
        if (restoreInProcessOverlay) {
            processLocalDeleteOverlay?.clearPending(messageId)
        }
    }

    /**
     * Marks [messageId]'s optimistic delete overlay as committed to [applyLocal] and holds it
     * until [onMessagesChanged] observes the updated timeline state, preventing a 1-frame flash
     * back to the original message while `SharedThreadStore` accepts `ApplyLocalMessageMutation`.
     */
    private fun markPendingLocalDeleteCommitted(messageId: String, choice: ThreadMessageDeleteChoice) {
        val lookup =
            synchronized(pendingLock) {
                val active = _pendingLocalDeletes.value
                val stillPresent =
                    when (choice) {
                        ThreadMessageDeleteChoice.ForEveryone -> messageId in active.forEveryone
                        ThreadMessageDeleteChoice.ForMe -> messageId in active.hiddenForMe
                    }
                if (!stillPresent) return
                when (choice) {
                    ThreadMessageDeleteChoice.ForEveryone -> awaitingTimelineForEveryone += messageId
                    ThreadMessageDeleteChoice.ForMe -> awaitingTimelineHiddenForMe += messageId
                }
                lastObservedMessageLookup
            }
        if (lookup != null) {
            pruneConfirmedPendingLocalDeletes(lookup)
        }
    }

    private fun pruneConfirmedPendingLocalDeletes(find: (String) -> RaftThreadMessageItem?) {
        val (forEveryoneCandidates, hiddenCandidates) =
            synchronized(pendingLock) {
                if (awaitingTimelineForEveryone.isEmpty() && awaitingTimelineHiddenForMe.isEmpty()) return
                awaitingTimelineForEveryone.toList() to awaitingTimelineHiddenForMe.toList()
            }
        val confirmedForEveryone =
            forEveryoneCandidates.filterTo(LinkedHashSet()) { id ->
                val current = find(id)
                current == null || current.isRetracted || current.hiddenForMe
            }
        val confirmedHidden =
            hiddenCandidates.filterTo(LinkedHashSet()) { id ->
                val current = find(id)
                current == null || current.hiddenForMe
            }
        if (confirmedForEveryone.isEmpty() && confirmedHidden.isEmpty()) return
        synchronized(pendingLock) {
            awaitingTimelineForEveryone.removeAll(confirmedForEveryone)
            awaitingTimelineHiddenForMe.removeAll(confirmedHidden)
        }
        _pendingLocalDeletes.update { current ->
            val nextForEveryone =
                if (confirmedForEveryone.isEmpty()) current.forEveryone else current.forEveryone - confirmedForEveryone
            val nextHidden =
                if (confirmedHidden.isEmpty()) current.hiddenForMe else current.hiddenForMe - confirmedHidden
            if (nextForEveryone.size == current.forEveryone.size && nextHidden.size == current.hiddenForMe.size) {
                current
            } else {
                current.copy(forEveryone = nextForEveryone, hiddenForMe = nextHidden)
            }
        }
    }

    private suspend fun sendConfirmedDelete(
        targetServerId: String,
        sentSessionGeneration: Long,
        request: ThreadMessageDeleteRequest,
        choice: ThreadMessageDeleteChoice,
    ) {
        when (choice) {
            ThreadMessageDeleteChoice.ForEveryone -> finishDeleteForEveryone(targetServerId, sentSessionGeneration, request)
            ThreadMessageDeleteChoice.ForMe -> finishHideForMe(targetServerId, sentSessionGeneration, request)
        }
    }

    private suspend fun finishDeleteForEveryone(
        targetServerId: String,
        sentSessionGeneration: Long,
        request: ThreadMessageDeleteRequest,
    ) {
        when (val result = api.deleteForEveryone(ServerId(targetServerId), request.messageId)) {
            is MessageDeleteResult.Deleted -> {
                if (sessionGeneration() != sentSessionGeneration) return
                if (!isActiveServer() || targetServerId != serverId) {
                    clearPendingLocalDelete(request.messageId, ThreadMessageDeleteChoice.ForEveryone, restoreInProcessOverlay = false)
                    return
                }
                applyLocal(
                    ThreadLocalMessageMutation.Deleted(
                        messageId = request.messageId,
                        deletedAt = result.deletedAt ?: nowIso(),
                        deletedBy = result.deletedBy ?: ThreadMessageDeletedByAuthor,
                    )
                )
                markPendingLocalDeleteCommitted(request.messageId, ThreadMessageDeleteChoice.ForEveryone)
                // No agent read-count receipt toast after deleting (`slock#18119`).
            }
            is MessageDeleteResult.Refused -> {
                if (sessionGeneration() != sentSessionGeneration) return
                val alreadyGone =
                    result.refusal == MessageMutationRefusal.AlreadyDeleted ||
                        result.refusal == MessageMutationRefusal.NotFound
                clearPendingLocalDelete(
                    request.messageId,
                    ThreadMessageDeleteChoice.ForEveryone,
                    restoreInProcessOverlay = !alreadyGone,
                )
                if (!isActiveServer()) return
                onRowsRestored?.invoke(listOf(request.messageId))
                when (val refusal = result.refusal) {
                    MessageMutationRefusal.WindowExpired ->
                        showOrHoldDeleteFailureToast(targetServerId, sentSessionGeneration, ThreadMessageMutationToast.DeleteExpired(request.windowMinutes))
                    // Already gone on the server: `message:updated` brings the placeholder; nothing to say.
                    MessageMutationRefusal.AlreadyDeleted, MessageMutationRefusal.NotFound -> Unit
                    else ->
                        showOrHoldDeleteFailureToast(
                            targetServerId,
                            sentSessionGeneration,
                            ThreadMessageMutationToast.DeleteFailed((refusal as? MessageMutationRefusal.Failed)?.error),
                        )
                }
            }
        }
    }

    private suspend fun finishHideForMe(
        targetServerId: String,
        sentSessionGeneration: Long,
        request: ThreadMessageDeleteRequest,
    ) {
        when (val result = api.hideForMe(ServerId(targetServerId), request.messageId)) {
            is MessageHideResult.Done -> {
                if (sessionGeneration() != sentSessionGeneration) return
                if (!isActiveServer() || targetServerId != serverId) {
                    clearPendingLocalDelete(request.messageId, ThreadMessageDeleteChoice.ForMe, restoreInProcessOverlay = false)
                    return
                }
                applyLocal(
                    ThreadLocalMessageMutation.Hidden(
                        messageId = result.messageId,
                        keepPlaceholder = result.hiddenForMe,
                    )
                )
                markPendingLocalDeleteCommitted(request.messageId, ThreadMessageDeleteChoice.ForMe)
                onMessageHiddenConfirmed?.invoke(result.messageId, result.channelId, result.hiddenForMe)
            }
            is MessageHideResult.Refused -> {
                if (sessionGeneration() != sentSessionGeneration) return
                clearPendingLocalDelete(request.messageId, ThreadMessageDeleteChoice.ForMe)
                if (!isActiveServer()) return
                onRowsRestored?.invoke(listOf(request.messageId))
                showOrHoldDeleteFailureToast(
                    targetServerId,
                    sentSessionGeneration,
                    ThreadMessageMutationToast.DeleteForMeFailed((result.refusal as? MessageMutationRefusal.Failed)?.error),
                )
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

/**
 * Picks the newest restored row that is currently visible on screen (`slock#18121` `169a1cfe`):
 * scans [restoredMessageIdsNewestFirst] from newest to oldest rather than stopping at only the first.
 */
internal fun firstVisibleRestoredMessageId(
    restoredMessageIdsNewestFirst: List<String>,
    visibleMessageIds: Set<String>,
): String? = restoredMessageIdsNewestFirst.firstOrNull { it in visibleMessageIds }
