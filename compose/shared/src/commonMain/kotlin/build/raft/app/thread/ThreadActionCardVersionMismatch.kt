package build.raft.app.thread

import build.raft.app.data.DataResult
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.isActionCardVersionMismatch
import build.raft.app.data.runCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * A card press refused 409 `CONFIRMATION_VERSION_MISMATCH` (the card was reopened, or confirmed
 * again, since this client drew it; slock #18929, web `readActionCardStaleVersionRefusal`):
 *
 * - With the card ([ScreenError.currentActionCard]): it is applied through [applyCard] (the
 *   thread's card merge takes it: its `confirmationVersion` is higher than the held copy's) and
 *   this answers true. The caller then says the card changed and asks the person to check it and
 *   press again (`thread_action_card_changed`), closing a dialog drawn from the old card. Nothing
 *   is pressed again for them.
 * - Without it (the card is gone, no longer theirs to see, or an older server): this answers false
 *   and the caller shows its error as for any refusal, while the message is re-read in [scope]
 *   ([rereadCard]) and the card found applied.
 * - Any other error: false, nothing done.
 */
internal fun redrawActionCardOnVersionMismatch(
    scope: CoroutineScope,
    error: ScreenError,
    applyCard: (ThreadActionCard) -> Unit,
    rereadCard: suspend () -> ThreadActionCard?,
): Boolean {
    if (!error.isActionCardVersionMismatch()) return false
    val current = error.currentActionCard
    if (current != null) {
        applyCard(current)
        return true
    }
    scope.launch { runCatchingPreservingCancellation { rereadCard() }.getOrNull()?.let(applyCard) }
    return false
}

/** [redrawActionCardOnVersionMismatch] on a press result: false for anything but an error. */
internal fun redrawActionCardOnVersionMismatch(
    scope: CoroutineScope,
    result: DataResult<*>,
    applyCard: (ThreadActionCard) -> Unit,
    rereadCard: suspend () -> ThreadActionCard?,
): Boolean =
    result is DataResult.Error && redrawActionCardOnVersionMismatch(scope, result.error, applyCard, rereadCard)

/**
 * The conversation a card's message is re-read in (`GET /messages/context/:id?channelId=`, web
 * `rereadActionCard`): this page's own, else its stream, else its parent; empty when none is known.
 */
internal fun RaftThreadScreenPayload.actionCardRereadChannelId(): String =
    sourceThreadId?.takeIf { it.isNotBlank() }
        ?: streamChannelId?.takeIf { it.isNotBlank() }
        ?: parentChannelId?.takeIf { it.isNotBlank() }
        ?: ""
