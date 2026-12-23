package build.raft.app.shell

import build.raft.app.nav.RaftStackRootPushOutcome
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Home's selection of the conversation it opens with a push over the shell (the phone page stack),
 * applied once that push has settled instead of in its first frames (#proj-mobile:#603).
 *
 * Selecting a conversation writes the shell and Home stores, and the shell reads them at its root:
 * written as the conversation was pushed, they rebuilt the whole shell and its Home list in the
 * frames the conversation slides in over it, where nothing of that selection can be seen. Held until
 * [awaitPushSettled] returns, they land on a covered shell instead (#6596 holds the covered
 * conversation's reply badge the same way).
 *
 * How the push ended decides what happens to them:
 * - [RaftStackRootPushOutcome.Settled] / [RaftStackRootPushOutcome.TimedOut] /
 *   [RaftStackRootPushOutcome.NotStarted] (a page is over the shell): applied, unless the server
 *   changed meanwhile ([currentServerId] is no longer the open's server): then dropped.
 * - [RaftStackRootPushOutcome.Undone] (back mid slide, a pop to the shell: the shell is on top
 *   again and never hid): dropped, and [onPushUndone] runs instead. The shell clears a pushed
 *   conversation's selection when it shows again after hiding; an undone push never hid it, so
 *   applying the selection would leave the conversation selected on a visible Home, where Home
 *   counts no realtime unread for it (#299).
 *
 * [cancel] drops what is held without applying it (a server switch, a pop to the shell).
 *
 * [awaitPushSettled] null: no page stack pushes over this shell (iOS, desktop, the wide layout's
 * detail pane never comes here), and a selection applies at once.
 */
internal class AppShellPushSelectionHold(
    private val scope: CoroutineScope,
    private val awaitPushSettled: (suspend () -> RaftStackRootPushOutcome)?,
    private val currentServerId: () -> String? = { null },
    private val onPushUndone: () -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    private val held = ArrayList<() -> Unit>()
    private var job: Job? = null

    /** The server of the open whose selection is held. */
    private var heldServerId: String? = null

    /**
     * The conversation whose selection waits for its push to settle: it is being opened over the
     * shell, so the shell treats it as the conversation on screen (foreground banners and system
     * notifications stay silent for it) before its selection lands. Written on main, read from
     * the notification path's background threads, hence @Volatile.
     */
    @Volatile
    var heldConversationId: String? = null
        private set

    /** True while a selection waits for its push to settle. */
    val holding: Boolean
        get() = held.isNotEmpty()

    /**
     * Home's selection for one open of [conversationId] on [serverId]: [opensWithPush] (the
     * conversation is pushed over the shell) holds it until that push settled ([selectAfterPush]);
     * otherwise (the wide layout opens it beside Home, or the open went nowhere) it applies at once,
     * after anything still held.
     */
    fun select(
        opensWithPush: Boolean,
        conversationId: String? = null,
        serverId: String? = null,
        select: () -> Unit,
    ) {
        if (opensWithPush) {
            selectAfterPush(conversationId, serverId, select)
        } else {
            flush()
            if (isStaleServer(serverId)) return
            select()
        }
    }

    /**
     * Opening a conversation with a push that is about to cover the shell: runs [select] once that
     * push settled (at once without a page stack). A selection still held from an earlier open is
     * applied first, so selections keep their order.
     */
    fun selectAfterPush(conversationId: String? = null, serverId: String? = null, select: () -> Unit) {
        val await = awaitPushSettled
        if (await == null) {
            if (isStaleServer(serverId)) return
            select()
            return
        }
        flush()
        held += select
        heldConversationId = conversationId?.takeIf { it.isNotBlank() }
        heldServerId = serverId?.takeIf { it.isNotBlank() }
        job =
            scope.launch {
                val outcome = await()
                job = null
                if (outcome == RaftStackRootPushOutcome.Undone) {
                    val dropped = drop()
                    log("app_shell_push_selection_undone dropped=$dropped")
                    onPushUndone()
                } else {
                    runHeld()
                }
            }
    }

    /**
     * A further selection the same open makes (the Home row reports the conversation it opened):
     * held with that open's push when one is waiting (true), else false and the caller applies it.
     */
    fun holdWithPush(select: () -> Unit): Boolean {
        if (held.isEmpty()) return false
        held += select
        return true
    }

    /** Applies whatever is held now (a new open, the shell leaving). */
    fun flush() {
        job?.cancel()
        job = null
        runHeld()
    }

    /**
     * Drops whatever is held without applying it: the shell switched servers or popped back to
     * itself, so the conversation the held selection names is no longer the one opened.
     */
    fun cancel(reason: String) {
        job?.cancel()
        job = null
        val dropped = drop()
        if (dropped > 0) log("app_shell_push_selection_cancel reason=$reason dropped=$dropped")
    }

    private fun drop(): Int {
        val count = held.size
        held.clear()
        heldConversationId = null
        heldServerId = null
        return count
    }

    private fun isStaleServer(openServerId: String?): Boolean {
        val cleanOpenServerId = openServerId?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val liveServerId = currentServerId()?.trim()?.takeIf { it.isNotBlank() } ?: return false
        if (cleanOpenServerId != liveServerId) {
            log("app_shell_push_selection_cancel reason=server_changed from=$cleanOpenServerId to=$liveServerId")
            return true
        }
        return false
    }

    private fun runHeld() {
        if (held.isEmpty()) return
        val actions = held.toList()
        val openServerId = heldServerId
        drop()
        if (isStaleServer(openServerId)) return
        actions.forEach { it() }
    }
}
