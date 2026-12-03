@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class PreservedOutboxReLoginPrompt(
    val environmentId: String,
    val principalId: String,
    val authGeneration: Long,
    val entries: List<PreservedOutboxEntrySummary>,
) {
    val count: Int get() = entries.size
}

/**
 * Unified Message Sync Engine Phase 1b (RFC v9 §6.3 Guardrail 4):
 * Coordinates the non-auto-send re-login prompt when preserved MMKV `slockPendingOutbox` entries
 * exist for a signed-in account.
 *
 * - Never auto-sends on sign-in: [onPreservedEntriesDetected] only publishes [prompt].
 * - [confirmSendAll] releases preserved entries into the active `authGeneration` only when the
 *   user explicitly taps **Send**, then clears [prompt].
 * - [discardAll] permanently deletes preserved entries for `(environmentId, principalId)` from
 *   MMKV `slockPendingOutbox`, then clears [prompt].
 */
internal class PreservedOutboxReLoginCoordinator(
    private val journal: ThreadPendingSendJournal,
    private val onConfirmedForSend: () -> Unit = {},
    private val logger: (String) -> Unit = {},
) {
    private val _prompt = MutableStateFlow<PreservedOutboxReLoginPrompt?>(null)
    val prompt: StateFlow<PreservedOutboxReLoginPrompt?> = _prompt.asStateFlow()

    fun onPreservedEntriesDetected(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
        entries: List<PreservedOutboxEntrySummary>,
    ) {
        if (entries.isEmpty()) {
            _prompt.value = null
            return
        }
        _prompt.value =
            PreservedOutboxReLoginPrompt(
                environmentId = environmentId,
                principalId = principalId,
                authGeneration = authGeneration,
                entries = entries,
            )
    }

    fun confirmSendAll(selectionGeneration: Long = 1L): Int {
        val current = _prompt.value ?: return 0
        val released =
            journal.confirmSendPreservedForReLogin(
                environmentId = current.environmentId,
                principalId = current.principalId,
                currentAuthGeneration = current.authGeneration,
                selectionGeneration = selectionGeneration,
            )
        _prompt.value = null
        logger(
            "preserved_outbox_relogin_action action=send principal=${current.principalId} " +
                "authGeneration=${current.authGeneration} released=$released"
        )
        if (released > 0) {
            onConfirmedForSend()
        }
        return released
    }

    fun discardAll(): Int {
        val current = _prompt.value ?: return 0
        val discarded =
            journal.discardPreservedForReLogin(
                environmentId = current.environmentId,
                principalId = current.principalId,
            )
        _prompt.value = null
        logger(
            "preserved_outbox_relogin_action action=discard principal=${current.principalId} " +
                "authGeneration=${current.authGeneration} discarded=$discarded"
        )
        return discarded
    }

    fun clearPrompt() {
        _prompt.value = null
    }
}
