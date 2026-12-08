package build.raft.app

import build.raft.app.data.ImBridgeApiResult
import build.raft.app.data.ImBridgeChannelClient
import build.raft.app.data.ImBridgeChannelLinkOutcome
import build.raft.app.data.ImBridgeChannelLinkRequest
import build.raft.app.data.ImBridgeChannelLinkResult
import build.raft.app.data.ImBridgeChannelProvider
import build.raft.app.data.ImBridgeChannelState
import build.raft.app.data.ImBridgeChannelUnusableReason
import build.raft.app.data.ImBridgeConversationOption
import build.raft.app.data.ImBridgeConversationRefusal
import build.raft.app.data.ImBridgeLink
import build.raft.app.data.ImBridgeLinkRef
import build.raft.app.data.ImBridgeLinkStatus
import build.raft.app.model.ChannelId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// State machines for Channel Settings' unified IM bridge row and dialog
// (`botiverse/slock` `origin/staging` `caa599f52`: `useChannelImBridge.ts`,
// `useImBridgeLinkChanges.ts`, `ChannelImBridgeRow.tsx`, `ImBridgeLinkDialog.tsx`,
// `ImBridgeConversationPicker.tsx`).

internal data class ChannelImBridgeReadSnapshot(
    val loadState: ChannelImBridgeLoadState = ChannelImBridgeLoadState.Loading,
    val stale: Boolean = false,
)

/**
 * Pure coroutine port of `useChannelImBridge.ts` (including `#18682` stale-read & ask-change guards):
 * - Only reads when [enabled] is true and [channelId] is non-null.
 * - Whenever `channelId`, `enabled`, or `readKey` (e.g., enabled provider flags) changes, drops any
 *   shown answer immediately back to [ChannelImBridgeLoadState.Loading] and invalidates in-flight reads
 *   so an older response can never overwrite newer state.
 * - A failed refresh keeps the last good [ChannelImBridgeLoadState.Ready] answer for the same ask
 *   while setting `stale = true`, so callers hold actions until a subsequent read succeeds.
 */
internal class ChannelImBridgeReadController(
    private val client: ImBridgeChannelClient,
    private val scope: CoroutineScope,
) {
    private data class Ask(
        val channelId: ChannelId? = null,
        val enabled: Boolean = false,
        val readKey: String = "",
    )

    private var currentAsk: Ask = Ask()
    private var shownForAsk: Ask = Ask()
    private var startedGeneration: Long = 0L
    private var readJob: Job? = null

    private val mutableState = MutableStateFlow(ChannelImBridgeReadSnapshot())
    val state: StateFlow<ChannelImBridgeReadSnapshot> = mutableState.asStateFlow()

    val isEnabled: Boolean
        get() = currentAsk.enabled && currentAsk.channelId != null

    /** Updates the current ask; any change drops the previous answer and starts a fresh read if enabled. */
    fun setAsk(channelId: ChannelId?, enabled: Boolean, readKey: String = "") {
        val nextAsk = Ask(channelId = channelId, enabled = enabled, readKey = readKey)
        if (nextAsk == currentAsk) return
        currentAsk = nextAsk
        startedGeneration += 1L
        readJob?.cancel()
        readJob = null
        shownForAsk = nextAsk
        mutableState.value = ChannelImBridgeReadSnapshot(loadState = ChannelImBridgeLoadState.Loading, stale = false)
        if (nextAsk.enabled && nextAsk.channelId != null) {
            readJob = scope.launch { readNow() }
        }
    }

    /**
     * Reads for the current ask now (`readNow`). Returns the fresh [ImBridgeChannelState], or `null`
     * if disabled, failed, or overtaken by a newer read/ask.
     */
    suspend fun readNow(): ImBridgeChannelState? {
        val asked = currentAsk
        val channelId = asked.channelId
        if (channelId == null || !asked.enabled) {
            if (shownForAsk != asked || mutableState.value.loadState != ChannelImBridgeLoadState.Loading || mutableState.value.stale) {
                shownForAsk = asked
                mutableState.value = ChannelImBridgeReadSnapshot(ChannelImBridgeLoadState.Loading, stale = false)
            }
            return null
        }
        startedGeneration += 1L
        val mine = startedGeneration
        return when (val result = client.channelState(channelId)) {
            is ImBridgeApiResult.Success -> {
                if (startedGeneration != mine || currentAsk != asked) return null
                shownForAsk = asked
                mutableState.value =
                    ChannelImBridgeReadSnapshot(
                        loadState = ChannelImBridgeLoadState.Ready(result.data),
                        stale = false,
                    )
                result.data
            }
            is ImBridgeApiResult.Failure -> {
                if (startedGeneration == mine && currentAsk == asked) {
                    val kept =
                        if (shownForAsk == asked && mutableState.value.loadState is ChannelImBridgeLoadState.Ready) {
                            mutableState.value.loadState
                        } else {
                            ChannelImBridgeLoadState.Failed
                        }
                    shownForAsk = asked
                    mutableState.value = ChannelImBridgeReadSnapshot(loadState = kept, stale = true)
                }
                null
            }
        }
    }

    /** Reloads for the current ask (`reload`). Returns true if disabled or the read succeeded. */
    suspend fun reload(): Boolean {
        val asked = currentAsk
        val fresh = readNow()
        return asked.channelId == null || !asked.enabled || fresh != null
    }

    fun clear() {
        startedGeneration += 1L
        readJob?.cancel()
        readJob = null
        currentAsk = Ask()
        shownForAsk = Ask()
        mutableState.value = ChannelImBridgeReadSnapshot()
    }
}

/** UI state of the Channel Settings IM bridge row (`ChannelImBridgeRow.tsx`). */
internal data class ChannelImBridgeRowUiState(
    val readable: Boolean = false,
    val loadState: ChannelImBridgeLoadState = ChannelImBridgeLoadState.Loading,
    val stale: Boolean = false,
    val busy: Boolean = false,
    val notice: ImBridgeLinkChangeNotice? = null,
    val waitingAnswer: ImBridgeWaitingAnswer? = null,
) {
    val channel: ImBridgeChannelState?
        get() = (loadState as? ChannelImBridgeLoadState.Ready)?.channel

    val effectiveLink: ImBridgeLink?
        get() = channel?.link?.withWaitingAnswer(waitingAnswer)

    fun isRowShown(canManageHint: Boolean): Boolean =
        readable && channelImBridgeRowShown(loadState, canManageHint)
}

/**
 * Coordinates the Channel Settings IM bridge row's reads and inline step actions
 * (`ChannelImBridgeRow.tsx` + `useImBridgeLinkChanges.ts`).
 */
internal class ChannelImBridgeRowController(
    private val client: ImBridgeChannelClient,
    private val scope: CoroutineScope,
    private val onChannelMutated: () -> Unit = {},
) {
    private val reader = ChannelImBridgeReadController(client, scope)
    private val mutableState = MutableStateFlow(ChannelImBridgeRowUiState())
    val state: StateFlow<ChannelImBridgeRowUiState> = mutableState.asStateFlow()

    private var latestActionGeneration: Long = 0L
    private var readerObserveJob: Job? = null
    private var activeActionJob: Job? = null

    init {
        readerObserveJob =
            scope.launch {
                reader.state.collect { readSnapshot ->
                    mutableState.value =
                        mutableState.value.copy(
                            readable = reader.isEnabled,
                            loadState = readSnapshot.loadState,
                            stale = readSnapshot.stale,
                        )
                }
            }
    }

    fun setAsk(channelId: ChannelId?, enabled: Boolean, readKey: String = "") {
        val wasEnabled = reader.isEnabled
        if (!enabled) {
            latestActionGeneration += 1L
            activeActionJob?.cancel()
            activeActionJob = null
            mutableState.value =
                mutableState.value.copy(
                    readable = false,
                    busy = false,
                    notice = null,
                    waitingAnswer = null,
                )
        } else if (!wasEnabled) {
            mutableState.value = mutableState.value.copy(readable = true)
        }
        reader.setAsk(channelId = channelId, enabled = enabled, readKey = readKey)
    }

    fun rememberWaitingAnswer(answer: ImBridgeChannelLinkResult?) {
        val answered = answer?.link ?: return
        val waitingReason = answer.waitingReason ?: return
        if (answer.outcome != ImBridgeChannelLinkOutcome.Waiting || waitingReason == "link_changed") return
        mutableState.value =
            mutableState.value.copy(
                waitingAnswer =
                    ImBridgeWaitingAnswer(
                        bindingId = answered.bindingId,
                        bindingEpoch = answered.bindingEpoch,
                        reason = waitingReason,
                    )
            )
    }

    /** Called when the link dialog changed or observed a changed link: keeps waiting reason & reloads. */
    fun onDialogChanged(answer: ImBridgeChannelLinkResult? = null) {
        rememberWaitingAnswer(answer)
        onChannelMutated()
        reload()
    }

    fun reload() {
        scope.launch { reader.reload() }
    }

    fun dismissNotice() {
        mutableState.value = mutableState.value.copy(notice = null)
    }

    /** Runs a row-level inline step action (Enable, Retry, Resume, or Disconnect). */
    fun runStep(action: ImBridgeLinkAction, link: ImBridgeLink) {
        if (action == ImBridgeLinkAction.OpenConnection || action == ImBridgeLinkAction.Change) return
        if (mutableState.value.busy || mutableState.value.stale) return
        latestActionGeneration += 1L
        val mine = latestActionGeneration
        mutableState.value = mutableState.value.copy(busy = true, notice = null)
        activeActionJob?.cancel()
        activeActionJob =
            scope.launch {
                val channelId = ChannelId(link.raftChannelId)
                val seen = link.ref()
                var said: ImBridgeLinkChangeNotice? = null
                val result =
                    when (action) {
                        ImBridgeLinkAction.Enable,
                        ImBridgeLinkAction.Retry ->
                            client.link(
                                channelId = channelId,
                                request =
                                    ImBridgeChannelLinkRequest(
                                        provider = link.provider,
                                        conversationId = link.remoteConversation.id,
                                    ),
                            )
                        ImBridgeLinkAction.Resume -> client.resume(channelId, seen)
                        ImBridgeLinkAction.Disconnect -> client.unlink(channelId, seen)
                        ImBridgeLinkAction.OpenConnection,
                        ImBridgeLinkAction.Change -> return@launch
                    }
                when (result) {
                    is ImBridgeApiResult.Success -> {
                        val answer = result.data
                        if (
                            (action == ImBridgeLinkAction.Enable || action == ImBridgeLinkAction.Retry) &&
                            answer.waitingReason == "link_changed" &&
                            answer.link?.status != ImBridgeLinkStatus.Syncing
                        ) {
                            said = ImBridgeLinkChangeNotice.Changed
                        }
                        if (action == ImBridgeLinkAction.Enable || action == ImBridgeLinkAction.Retry) {
                            rememberWaitingAnswer(answer)
                        }
                        onChannelMutated()
                    }
                    is ImBridgeApiResult.Failure -> {
                        val err = result.error
                        said =
                            when {
                                err.isLinkChanged() -> ImBridgeLinkChangeNotice.Changed
                                err.isConnectionRefusal() -> ImBridgeLinkChangeNotice.Connection(link.provider)
                                else -> ImBridgeLinkChangeNotice.Failed
                            }
                    }
                }
                val readOk = reader.reload()
                if (!readOk) {
                    said = ImBridgeLinkChangeNotice.Unread(changed = said is ImBridgeLinkChangeNotice.Changed)
                }
                if (latestActionGeneration == mine) {
                    mutableState.value = mutableState.value.copy(busy = false, notice = said)
                }
            }
    }

    fun clear() {
        latestActionGeneration += 1L
        activeActionJob?.cancel()
        activeActionJob = null
        readerObserveJob?.cancel()
        readerObserveJob = null
        reader.clear()
        mutableState.value = ChannelImBridgeRowUiState()
    }
}

// -----------------------------------------------------------------------------------------------
// Link Dialog State Machine (`ImBridgeLinkDialog.tsx` + `ImBridgeConversationPicker.tsx`)
// -----------------------------------------------------------------------------------------------

internal enum class ImBridgeDialogBusy {
    Save,
    Pause,
    Resume,
    Disconnect,
}

internal sealed interface ImBridgeDialogNotice {
    data object Changed : ImBridgeDialogNotice

    data object Failed : ImBridgeDialogNotice

    data class ConnectionChanged(val provider: String) : ImBridgeDialogNotice

    data class Taken(val label: String) : ImBridgeDialogNotice

    data object Unavailable : ImBridgeDialogNotice
}

internal data class ImBridgeSavedWaiting(
    val link: ImBridgeLink,
    val waitingReason: String?,
)

internal data class ImBridgeReplacingConfirmation(
    val seen: ImBridgeLink,
    val request: ImBridgeChannelLinkRequest,
    val label: String,
)

internal sealed interface ImBridgeConversationsLoadState {
    data object Idle : ImBridgeConversationsLoadState

    data object Loading : ImBridgeConversationsLoadState

    data class Ready(val conversations: List<ImBridgeConversationOption>) : ImBridgeConversationsLoadState

    /** List refused with connection refusal (409): show Open connection, never a list Retry button. */
    data object NeedsAttention : ImBridgeConversationsLoadState

    data object Failed : ImBridgeConversationsLoadState
}

internal sealed interface ImBridgeDialogEffect {
    data object Close : ImBridgeDialogEffect

    data class LinkedAndClose(
        val provider: String,
        val remoteName: String?,
    ) : ImBridgeDialogEffect
}

internal data class ImBridgeLinkDialogUiState(
    val loadState: ChannelImBridgeLoadState = ChannelImBridgeLoadState.Loading,
    val stale: Boolean = false,
    val providerChoice: String? = null,
    val conversationChoice: String? = null,
    val conversationLabel: String? = null,
    val confirmingReplace: ImBridgeReplacingConfirmation? = null,
    val confirmingDisconnect: ImBridgeLink? = null,
    val notice: ImBridgeDialogNotice? = null,
    val refusedFor: String? = null,
    val saved: ImBridgeSavedWaiting? = null,
    val busy: ImBridgeDialogBusy? = null,
    val conversationsState: ImBridgeConversationsLoadState = ImBridgeConversationsLoadState.Idle,
    val listVersion: Int = 0,
    val effect: ImBridgeDialogEffect? = null,
) {
    val channel: ImBridgeChannelState?
        get() = (loadState as? ChannelImBridgeLoadState.Ready)?.channel

    val link: ImBridgeLink?
        get() = channel?.link

    val readOnly: Boolean
        get() = channel != null && channel?.canManage == false

    val offered: List<ImBridgeChannelProvider>
        get() = offeredImBridgeProviders(channel?.providers.orEmpty())

    /** Single-provider mode (e.g., prod with only Slack enabled): omit provider chooser & use provider-specific copy. */
    val sole: ImBridgeChannelProvider?
        get() = offered.singleOrNull()

    val selectedProvider: ImBridgeChannelProvider?
        get() {
            val targetId = providerChoice ?: link?.provider
            return offered.firstOrNull { it.id == targetId }
                ?: offered.firstOrNull { it.usable }
                ?: offered.firstOrNull()
        }

    val selectedConversationId: String?
        get() =
            conversationChoice
                ?: link?.takeIf { selectedProvider?.id == it.provider }?.remoteConversation?.id

    val linkProvider: ImBridgeChannelProvider?
        get() = link?.let { active -> channel?.providers?.firstOrNull { it.id == active.provider } }

    val pending: ImBridgeSavedWaiting?
        get() =
            if (saved == null && link?.status == ImBridgeLinkStatus.Pending) {
                link?.let { ImBridgeSavedWaiting(it, it.reason) }
            } else {
                null
            }

    val unchanged: Boolean
        get() {
            val currentLink = link ?: return false
            return currentLink.provider == selectedProvider?.id &&
                currentLink.remoteConversation.id == selectedConversationId
        }

    val held: Boolean
        get() = stale || readOnly

    val providerNeedsAttention: Boolean
        get() {
            val provider = selectedProvider ?: return false
            return (refusedFor != null && refusedFor == provider.id) ||
                provider.unusableReason == ImBridgeChannelUnusableReason.NeedsAttention
        }

    val canSubmit: Boolean
        get() {
            val provider = selectedProvider ?: return false
            return !held &&
                provider.usable &&
                refusedFor != provider.id &&
                selectedConversationId != null &&
                !unchanged &&
                saved == null
        }

    val pausable: Boolean
        get() {
            val status = link?.status ?: return false
            return linkProvider?.capabilities?.pausable == true &&
                (status == ImBridgeLinkStatus.Syncing || status == ImBridgeLinkStatus.Paused)
        }
}

/**
 * Complete state machine for [ImBridgeLinkDialog] (`ImBridgeLinkDialog.tsx` + `ProviderConversations`):
 * handles single vs multi-provider selection, conversation loading with stale-response cancellation,
 * atomic replace (`replaces`), pause/resume/disconnect, 409 `link_changed` / `connection_changed` /
 * `taken` / `unavailable`, and lost-response `settle()`.
 */
internal class ImBridgeLinkDialogController(
    private val client: ImBridgeChannelClient,
    private val channelId: ChannelId,
    private val scope: CoroutineScope,
    private val onChanged: (ImBridgeChannelLinkResult?) -> Unit = {},
) {
    private data class UnsettledSave(
        val request: ImBridgeChannelLinkRequest,
        val seen: ImBridgeLink?,
    )

    private val reader = ChannelImBridgeReadController(client, scope)
    private val mutableState = MutableStateFlow(ImBridgeLinkDialogUiState())
    val state: StateFlow<ImBridgeLinkDialogUiState> = mutableState.asStateFlow()

    private var alive: Boolean = true
    private var readerObserveJob: Job? = null
    private var conversationsJob: Job? = null
    private var conversationsGeneration: Long = 0L
    private var lastLoadedConversationsKey: String? = null
    private var unsettled: UnsettledSave? = null

    init {
        readerObserveJob =
            scope.launch {
                reader.state.collect { readSnapshot ->
                    mutableState.value =
                        mutableState.value.copy(
                            loadState = readSnapshot.loadState,
                            stale = readSnapshot.stale,
                        )
                    syncConversationsLoadIfNeeded()
                }
            }
        reader.setAsk(channelId = channelId, enabled = true, readKey = channelId.value)
    }

    fun chooseProvider(providerId: String) {
        val current = mutableState.value
        val nextNotice =
            when (current.notice) {
                is ImBridgeDialogNotice.Taken,
                ImBridgeDialogNotice.Unavailable -> null
                else -> current.notice
            }
        mutableState.value =
            current.copy(
                providerChoice = providerId,
                conversationChoice = null,
                conversationLabel = null,
                refusedFor = null,
                notice = nextNotice,
            )
        syncConversationsLoadIfNeeded()
    }

    fun chooseConversation(id: String, label: String) {
        val current = mutableState.value
        val nextNotice =
            when (current.notice) {
                is ImBridgeDialogNotice.Taken,
                ImBridgeDialogNotice.Unavailable -> null
                else -> current.notice
            }
        mutableState.value =
            current.copy(
                conversationChoice = id,
                conversationLabel = label,
                notice = nextNotice,
            )
    }

    fun retryConversations() {
        val current = mutableState.value
        val provider = current.selectedProvider ?: return
        if (!provider.usable) {
            readAgain()
            return
        }
        lastLoadedConversationsKey = null
        syncConversationsLoadIfNeeded(force = true)
    }

    fun readAgain() {
        val pending = unsettled
        scope.launch {
            if (pending != null) {
                settle(pending.request, pending.seen)
            } else {
                reader.reload()
            }
        }
    }

    fun submit() {
        val current = mutableState.value
        val provider = current.selectedProvider ?: return
        val conversationId = current.selectedConversationId ?: return
        if (!current.canSubmit || current.busy != null) return
        val request = ImBridgeChannelLinkRequest(provider = provider.id, conversationId = conversationId)
        val label = current.conversationLabel ?: conversationId
        val activeLink = current.link
        if (activeLink != null) {
            mutableState.value =
                current.copy(
                    confirmingReplace = ImBridgeReplacingConfirmation(seen = activeLink, request = request, label = label)
                )
        } else {
            scope.launch { save(request = request, seen = null, label = label) }
        }
    }

    fun dismissReplaceConfirm() {
        mutableState.value = mutableState.value.copy(confirmingReplace = null)
    }

    fun confirmReplace() {
        val replacing = mutableState.value.confirmingReplace ?: return
        mutableState.value = mutableState.value.copy(confirmingReplace = null)
        scope.launch { save(request = replacing.request, seen = replacing.seen, label = replacing.label) }
    }

    fun togglePauseOrResume() {
        val current = mutableState.value
        val link = current.link ?: return
        if (!current.pausable || current.busy != null || current.held) return
        val kind = if (link.status == ImBridgeLinkStatus.Paused) ImBridgeDialogBusy.Resume else ImBridgeDialogBusy.Pause
        scope.launch { runLinkMutation(kind, link) }
    }

    fun askDisconnect(target: ImBridgeLink? = mutableState.value.link) {
        if (target == null || mutableState.value.held) return
        mutableState.value = mutableState.value.copy(confirmingDisconnect = target)
    }

    fun dismissDisconnectConfirm() {
        if (mutableState.value.busy == ImBridgeDialogBusy.Disconnect) return
        mutableState.value = mutableState.value.copy(confirmingDisconnect = null)
    }

    fun confirmDisconnect() {
        val target = mutableState.value.confirmingDisconnect ?: return
        if (mutableState.value.busy != null) return
        scope.launch {
            runLinkMutation(ImBridgeDialogBusy.Disconnect, target)
            if (alive) {
                mutableState.value = mutableState.value.copy(confirmingDisconnect = null)
            }
        }
    }

    /** Handles a button tap inside `SavedBanner` (other than `OpenConnection`, which UI routes directly). */
    fun runSavedStep(action: ImBridgeLinkAction, target: ImBridgeLink) {
        when (action) {
            ImBridgeLinkAction.Change -> {
                mutableState.value = mutableState.value.copy(saved = null)
                syncConversationsLoadIfNeeded()
            }
            ImBridgeLinkAction.Disconnect -> askDisconnect(target)
            ImBridgeLinkAction.Enable,
            ImBridgeLinkAction.Retry -> {
                val request =
                    ImBridgeChannelLinkRequest(
                        provider = target.provider,
                        conversationId = target.remoteConversation.id,
                    )
                val label = imBridgeConversationLabel(target.provider, target.remoteConversation.name, target.remoteConversation.id)
                scope.launch { save(request = request, seen = null, label = label) }
            }
            ImBridgeLinkAction.Resume -> scope.launch { runLinkMutation(ImBridgeDialogBusy.Resume, target) }
            ImBridgeLinkAction.OpenConnection -> Unit
        }
    }

    fun consumeEffect() {
        mutableState.value = mutableState.value.copy(effect = null)
    }

    fun clear() {
        alive = false
        conversationsGeneration += 1L
        conversationsJob?.cancel()
        conversationsJob = null
        readerObserveJob?.cancel()
        readerObserveJob = null
        reader.clear()
    }

    private fun forgetChoices() {
        mutableState.value =
            mutableState.value.copy(
                providerChoice = null,
                conversationChoice = null,
                conversationLabel = null,
                refusedFor = null,
            )
    }

    private suspend fun changedElsewhere() {
        mutableState.value = mutableState.value.copy(saved = null)
        forgetChoices()
        onChanged(null)
        reader.reload()
        if (alive) {
            mutableState.value = mutableState.value.copy(notice = ImBridgeDialogNotice.Changed)
        }
    }

    private suspend fun settle(
        request: ImBridgeChannelLinkRequest,
        seen: ImBridgeLink?,
    ): Boolean {
        val fresh = reader.readNow()
        onChanged(null)
        unsettled = if (fresh != null) null else UnsettledSave(request = request, seen = seen)
        if (!alive || fresh == null) return false
        val found = fresh.link
        if (found == null) {
            if (seen != null) {
                mutableState.value = mutableState.value.copy(saved = null, notice = ImBridgeDialogNotice.Changed)
                forgetChoices()
            }
            return false
        }
        if (seen != null && found.bindingId == seen.bindingId && found.bindingEpoch == seen.bindingEpoch) {
            return false
        }
        if (found.provider != request.provider || found.remoteConversation.id != request.conversationId) {
            mutableState.value = mutableState.value.copy(saved = null, notice = ImBridgeDialogNotice.Changed)
            forgetChoices()
            return false
        }
        mutableState.value = mutableState.value.copy(notice = null)
        when (found.status) {
            ImBridgeLinkStatus.Syncing -> {
                mutableState.value =
                    mutableState.value.copy(
                        effect =
                            ImBridgeDialogEffect.LinkedAndClose(
                                provider = found.provider,
                                remoteName = found.remoteConversation.name,
                            )
                    )
            }
            ImBridgeLinkStatus.Pending -> {
                mutableState.value =
                    mutableState.value.copy(
                        saved = ImBridgeSavedWaiting(link = found, waitingReason = found.reason)
                    )
            }
            ImBridgeLinkStatus.Paused,
            ImBridgeLinkStatus.Stuck -> Unit
        }
        return true
    }

    private suspend fun save(
        request: ImBridgeChannelLinkRequest,
        seen: ImBridgeLink?,
        label: String,
    ) {
        mutableState.value =
            mutableState.value.copy(
                busy = ImBridgeDialogBusy.Save,
                notice = null,
                refusedFor = null,
            )
        val wireRequest =
            if (seen != null) {
                request.copy(replaces = seen.ref())
            } else {
                request.copy(replaces = null)
            }
        try {
            when (val result = client.link(channelId, wireRequest)) {
                is ImBridgeApiResult.Success -> {
                    val answer = result.data
                    onChanged(answer)
                    if (!alive) return
                    val stored = answer.link
                    if (stored?.status == ImBridgeLinkStatus.Syncing) {
                        val effect =
                            if (answer.outcome != ImBridgeChannelLinkOutcome.Unchanged) {
                                ImBridgeDialogEffect.LinkedAndClose(
                                    provider = stored.provider,
                                    remoteName = stored.remoteConversation.name,
                                )
                            } else {
                                ImBridgeDialogEffect.Close
                            }
                        mutableState.value = mutableState.value.copy(effect = effect)
                        return
                    }
                    if (answer.waitingReason == "link_changed") {
                        changedElsewhere()
                        return
                    }
                    if (
                        answer.outcome == ImBridgeChannelLinkOutcome.Unchanged ||
                        stored == null ||
                        stored.status != ImBridgeLinkStatus.Pending ||
                        imBridgeWaitingDisplay(answer.waitingReason).group == 5
                    ) {
                        mutableState.value = mutableState.value.copy(effect = ImBridgeDialogEffect.Close)
                        return
                    }
                    mutableState.value =
                        mutableState.value.copy(
                            saved = ImBridgeSavedWaiting(link = stored, waitingReason = answer.waitingReason)
                        )
                }
                is ImBridgeApiResult.Failure -> {
                    val err = result.error
                    if (!alive) return
                    val conversationRefusal = err.conversationRefusal()
                    when {
                        conversationRefusal != null -> {
                            mutableState.value =
                                mutableState.value.copy(
                                    saved = null,
                                    conversationChoice = null,
                                    conversationLabel = null,
                                )
                            onChanged(null)
                            reader.reload()
                            if (!alive) return
                            val nextVersion = mutableState.value.listVersion + 1
                            mutableState.value =
                                mutableState.value.copy(
                                    listVersion = nextVersion,
                                    notice =
                                        when (conversationRefusal) {
                                            ImBridgeConversationRefusal.Taken -> ImBridgeDialogNotice.Taken(label)
                                            ImBridgeConversationRefusal.Unavailable -> ImBridgeDialogNotice.Unavailable
                                        },
                                )
                            syncConversationsLoadIfNeeded(force = true)
                        }
                        err.isConnectionChanged() -> {
                            mutableState.value = mutableState.value.copy(saved = null)
                            onChanged(null)
                            reader.reload()
                            if (!alive) return
                            mutableState.value =
                                mutableState.value.copy(
                                    notice = ImBridgeDialogNotice.ConnectionChanged(request.provider)
                                )
                        }
                        err.isLinkChanged() -> changedElsewhere()
                        err.isConnectionRefusal() -> {
                            mutableState.value =
                                mutableState.value.copy(
                                    saved = null,
                                    refusedFor = request.provider,
                                )
                            syncConversationsLoadIfNeeded()
                        }
                        else -> {
                            mutableState.value = mutableState.value.copy(notice = ImBridgeDialogNotice.Failed)
                            settle(request, seen)
                        }
                    }
                }
            }
        } finally {
            if (alive) {
                mutableState.value = mutableState.value.copy(busy = null)
            }
        }
    }

    private suspend fun runLinkMutation(kind: ImBridgeDialogBusy, seen: ImBridgeLink) {
        mutableState.value = mutableState.value.copy(busy = kind, notice = null)
        val ref = seen.ref()
        try {
            val result =
                when (kind) {
                    ImBridgeDialogBusy.Pause -> client.pause(channelId, ref)
                    ImBridgeDialogBusy.Resume -> client.resume(channelId, ref)
                    ImBridgeDialogBusy.Disconnect -> client.unlink(channelId, ref)
                    ImBridgeDialogBusy.Save -> return
                }
            when (result) {
                is ImBridgeApiResult.Success -> {
                    onChanged(null)
                    if (!alive) return
                    if (kind == ImBridgeDialogBusy.Disconnect) {
                        mutableState.value = mutableState.value.copy(effect = ImBridgeDialogEffect.Close)
                        return
                    }
                    mutableState.value = mutableState.value.copy(saved = null)
                    reader.reload()
                }
                is ImBridgeApiResult.Failure -> {
                    if (!alive) return
                    if (result.error.isLinkChanged()) {
                        changedElsewhere()
                    } else {
                        mutableState.value = mutableState.value.copy(notice = ImBridgeDialogNotice.Failed)
                    }
                }
            }
        } finally {
            if (alive) {
                mutableState.value = mutableState.value.copy(busy = null)
            }
        }
    }

    private fun syncConversationsLoadIfNeeded(force: Boolean = false) {
        val current = mutableState.value
        val provider = current.selectedProvider
        val canRead =
            current.loadState is ChannelImBridgeLoadState.Ready &&
                !current.readOnly &&
                current.saved == null &&
                provider != null &&
                provider.usable &&
                !current.providerNeedsAttention
        if (!canRead || provider == null) {
            conversationsGeneration += 1L
            conversationsJob?.cancel()
            conversationsJob = null
            lastLoadedConversationsKey = null
            if (current.conversationsState != ImBridgeConversationsLoadState.Idle) {
                mutableState.value = current.copy(conversationsState = ImBridgeConversationsLoadState.Idle)
            }
            return
        }
        val key = "${provider.id}:${current.listVersion}"
        if (!force && lastLoadedConversationsKey == key) return
        lastLoadedConversationsKey = key
        conversationsGeneration += 1L
        val mine = conversationsGeneration
        conversationsJob?.cancel()
        mutableState.value = mutableState.value.copy(conversationsState = ImBridgeConversationsLoadState.Loading)
        conversationsJob =
            scope.launch {
                when (val result = client.conversations(channelId, provider.id)) {
                    is ImBridgeApiResult.Success -> {
                        if (conversationsGeneration != mine || !alive) return@launch
                        mutableState.value =
                            mutableState.value.copy(
                                conversationsState = ImBridgeConversationsLoadState.Ready(result.data.conversations)
                            )
                    }
                    is ImBridgeApiResult.Failure -> {
                        if (conversationsGeneration != mine || !alive) return@launch
                        val nextState =
                            if (result.error.isConnectionRefusal()) {
                                ImBridgeConversationsLoadState.NeedsAttention
                            } else {
                                ImBridgeConversationsLoadState.Failed
                            }
                        mutableState.value = mutableState.value.copy(conversationsState = nextState)
                    }
                }
            }
    }
}
