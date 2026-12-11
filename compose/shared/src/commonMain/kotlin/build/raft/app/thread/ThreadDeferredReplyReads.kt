package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.nav.RaftStackPageCover
import build.raft.app.nav.RaftStackPageCoverState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * #proj-mobile:#269: opening a reply thread clears its parent's inline unread replies on the parent
 * page, which the push covers. That write recomposes the parent's list, so it must not land while the
 * reply page slides in (a fixed 350 ms delay often fired before the slide settled). Each read here is
 * applied exactly once, on the main thread: when the push over the parent settles (or is undone, or
 * never starts), or at the latest when the parent page leaves composition ([applyAll]), so a quick
 * back or a closed parent never loses it.
 */
internal class ThreadDeferredReplyReads(
    private val apply: (parentMessageId: String, threadChannelId: String?) -> Unit,
) {
    // Main thread only: parent message id -> its thread channel id (null while unknown).
    private val pending = LinkedHashMap<String, String?>()

    val pendingCount: Int
        get() = pending.size

    /** Queues [parentMessageId]'s read; a known [threadChannelId] wins over an earlier unknown one. */
    fun defer(parentMessageId: String, threadChannelId: String?) {
        val cleanThreadChannelId = threadChannelId?.takeIf { it.isNotBlank() }
        pending[parentMessageId] = cleanThreadChannelId ?: pending[parentMessageId]
    }

    /** Applies [parentMessageId]'s read if it is still pending; false when it already ran. */
    fun applyPending(parentMessageId: String): Boolean {
        if (!pending.containsKey(parentMessageId)) return false
        val threadChannelId = pending.remove(parentMessageId)
        apply(parentMessageId, threadChannelId)
        return true
    }

    /** Applies every read still pending (the parent page leaves). */
    fun applyAll() {
        if (pending.isEmpty()) return
        val reads = pending.entries.map { it.key to it.value }
        pending.clear()
        reads.forEach { (parentMessageId, threadChannelId) -> apply(parentMessageId, threadChannelId) }
    }

    /**
     * Defers [parentMessageId]'s read until the push the page just asked for has settled over it
     * ([cover]; hosts without a page stack wait [ThreadReplyReadFallbackDelayMillis] as before).
     */
    fun deferUntilPushSettled(
        scope: CoroutineScope,
        cover: RaftStackPageCover?,
        parentMessageId: String,
        threadChannelId: String?,
    ) {
        defer(parentMessageId, threadChannelId)
        scope.launch {
            if (cover != null) {
                cover.awaitPushSettled()
                // The page left the stack (replaced, or closed with the push): it may still be sliding
                // out, so its read is applied when it leaves composition ([applyAll]).
                if (cover.state == RaftStackPageCoverState.Gone) return@launch
            } else {
                delay(ThreadReplyReadFallbackDelayMillis)
            }
            applyPending(parentMessageId)
        }
    }
}

/** Hosts without a phone page stack (no [RaftStackPageCover]): the earlier fixed wait. */
internal const val ThreadReplyReadFallbackDelayMillis = 350L

/**
 * The page's [ThreadDeferredReplyReads] for [threadViewModel]: reads still pending when the page
 * leaves composition are applied then.
 */
@Composable
internal fun rememberThreadDeferredReplyReads(threadViewModel: SharedThreadViewModel): ThreadDeferredReplyReads =
    rememberThreadDeferredReplyReads(key = threadViewModel) { parentMessageId, threadChannelId ->
        threadViewModel.applyReplyThreadReadNow(parentMessageId, threadChannelId)
    }

/** [ThreadDeferredReplyReads] applying through [apply], kept per [key]; pending reads apply on leave. */
@Composable
internal fun rememberThreadDeferredReplyReads(
    key: Any,
    apply: (parentMessageId: String, threadChannelId: String?) -> Unit,
): ThreadDeferredReplyReads {
    val currentApply by rememberUpdatedState(apply)
    val reads = remember(key) { ThreadDeferredReplyReads { parentMessageId, threadChannelId -> currentApply(parentMessageId, threadChannelId) } }
    DisposableEffect(reads) { onDispose { reads.applyAll() } }
    return reads
}
