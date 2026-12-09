package build.raft.app.shell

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
 * [awaitPushSettled] returns (the push settled, was undone mid slide, or never started), they land
 * on a covered shell instead (#6596 holds the covered conversation's reply badge the same way).
 *
 * [awaitPushSettled] null: no page stack pushes over this shell (iOS, desktop, the wide layout's
 * detail pane never comes here), and a selection applies at once.
 */
internal class AppShellPushSelectionHold(
    private val scope: CoroutineScope,
    private val awaitPushSettled: (suspend () -> Unit)?,
) {
    private val held = ArrayList<() -> Unit>()
    private var job: Job? = null

    /** True while a selection waits for its push to settle. */
    val holding: Boolean
        get() = held.isNotEmpty()

    /**
     * Home's selection for one open: [opensWithPush] (the conversation is pushed over the shell)
     * holds it until that push settled ([selectAfterPush]); otherwise (the wide layout opens it
     * beside Home, or the open went nowhere) it applies at once, after anything still held.
     */
    fun select(opensWithPush: Boolean, select: () -> Unit) {
        if (opensWithPush) {
            selectAfterPush(select)
        } else {
            flush()
            select()
        }
    }

    /**
     * Opening a conversation with a push that is about to cover the shell: runs [select] once that
     * push settled (at once without a page stack). A selection still held from an earlier open is
     * applied first, so selections keep their order.
     */
    fun selectAfterPush(select: () -> Unit) {
        val await = awaitPushSettled
        if (await == null) {
            select()
            return
        }
        flush()
        held += select
        job =
            scope.launch {
                await()
                job = null
                runHeld()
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

    private fun runHeld() {
        if (held.isEmpty()) return
        val actions = held.toList()
        held.clear()
        actions.forEach { it() }
    }
}
