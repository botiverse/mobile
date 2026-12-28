package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import build.raft.app.data.ChannelJoinResult
import build.raft.app.data.DataResult
import build.raft.app.data.TaskConversationChannelRef
import build.raft.app.model.ChannelId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * What the composer's Join on a conversation page joins (web ThreadPanel `handleJoinParentChannel`).
 * [joinedChannelId] is the channel `POST /channels/:id/join` joined: the page's own channel, a
 * reply's parent, or a task conversation's task channel. [pageChannelId] is the id this page knows
 * itself by ([joinChannelTargetId]); [withChannelJoined] matches it to show the composer.
 */
internal data class ThreadJoinedChannel(
    val joinedChannelId: ChannelId,
    val pageChannelId: ChannelId,
)

internal sealed interface ThreadJoinChannelOutcome {
    data class Joined(val channel: ThreadJoinedChannel) : ThreadJoinChannelOutcome

    /** No channel to join is known on this page (no request was sent). */
    data object Unresolved : ThreadJoinChannelOutcome

    /** A refused or failed request: the task conversation's ref or the join itself. */
    data class Failed(val result: DataResult<*>) : ThreadJoinChannelOutcome
}

/**
 * Joins the channel this page's Join stands for. A task v2 conversation is a sub-conversation
 * (type `task`) with no members of its own: the server refuses a join of it (400
 * `thread_membership`), and its write authority is its task channel's
 * ([build.raft.app.data.withTaskConversationContext]), so Join joins that channel, read from the
 * conversation's ref.
 */
internal suspend fun RaftThreadScreenPayload.joinThreadChannel(
    loadTaskConversationRef: suspend (ChannelId) -> DataResult<TaskConversationChannelRef>,
    joinChannel: suspend (ChannelId) -> DataResult<ChannelJoinResult>,
): ThreadJoinChannelOutcome {
    val pageChannelId = joinChannelTargetId() ?: return ThreadJoinChannelOutcome.Unresolved
    val joinChannelId =
        if (isTaskConversationSurface()) {
            when (val ref = loadTaskConversationRef(pageChannelId)) {
                is DataResult.Content ->
                    ref.data.parentChannelId.takeIf { ref.data.conversationChannelId == pageChannelId && it.value.isNotBlank() }
                        ?: return ThreadJoinChannelOutcome.Unresolved
                else -> return ThreadJoinChannelOutcome.Failed(ref)
            }
        } else {
            pageChannelId
        }
    return when (val result = joinChannel(joinChannelId)) {
        is DataResult.Content -> ThreadJoinChannelOutcome.Joined(ThreadJoinedChannel(result.data.channelId, pageChannelId))
        else -> ThreadJoinChannelOutcome.Failed(result)
    }
}

/** [channelId]'s page now offers its composer in place of Join (the opposite of [withChannelLeft]). */
internal fun RaftThreadScreenPayload.withChannelJoined(channelId: String): RaftThreadScreenPayload =
    if (joinChannelTargetId()?.value != channelId) {
        this
    } else {
        copy(
            joined = true,
            canSend = true,
            canonicalAccessKnown = true,
            composer = composer.copy(enabled = true)
        )
    }

/**
 * Channel joins in flight, by the id the Join stands for (web channelStore `joiningChannelIds` and
 * channelJoin's in-flight map, slock #12426): the Join reads "Joining…" and is disabled until the
 * request settles, and a repeated tap sends no second request. Main thread only.
 */
internal object ThreadChannelJoinsInFlight {
    private val idsFlow = MutableStateFlow<Set<String>>(emptySet())

    fun isJoining(channelId: ChannelId?): Boolean = channelId != null && channelId.value in idsFlow.value

    @Composable
    fun observeIsJoining(channelId: ChannelId?): Boolean {
        val key = channelId?.value ?: return false
        return key(key) {
            val flow = remember(key) { idsFlow.map { key in it }.distinctUntilChanged() }
            flow.collectAsState(initial = key in idsFlow.value).value
        }
    }

    /** Marks [channelId] joining; false when a join of it is already in flight (send nothing). */
    fun begin(channelId: ChannelId): Boolean {
        val id = channelId.value
        var started = false
        idsFlow.update { current ->
            if (id in current) {
                started = false
                current
            } else {
                started = true
                current + id
            }
        }
        return started
    }

    fun end(channelId: ChannelId) {
        idsFlow.update { it - channelId.value }
    }
}
