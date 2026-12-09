package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.TaskSummary

/**
 * "Waiting on you" counts outside Activity's To answer filter (KMP mirror of web
 * `packages/web/src/store/toAnswerWaiting.ts`, botiverse/slock #18642 / #18734, `#raft-architecture:#65`):
 * how many of the cards in [SharedToAnswerStore] (behind `to_answer_list`) wait in each
 * conversation, thread, task, and channel.
 *
 * Ended rows (answered, withdrawn, closed, expired) are excluded immediately so every mark clears
 * at once while the row still lingers for [TO_ANSWER_ENDED_LINGER_MS] in the To answer list.
 */
@RaftCoreInternalApi data class ToAnswerWaitingIndex(
    /** The server these counts belong to; null when empty. */
    val serverId: String? = null,
    /** Cards waiting in the conversation itself, by its id (channel, DM, thread, or task), and a Joint one's canonical id too. */
    val byConversation: Map<String, Int> = emptyMap(),
    /** Cards waiting in a thread, by the message it hangs off (task conversations carry none). */
    val byParentMessage: Map<String, Int> = emptyMap(),
    /** Cards waiting in a channel and every thread and task in it, by the channel's id. */
    val byChannel: Map<String, Int> = emptyMap(),
) {
    /** Cards waiting in one conversation (a channel's or DM's own, a thread's, a task's). */
    fun waitingInConversation(conversationId: String?): Int {
        val id = conversationId?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        return byConversation[id] ?: 0
    }

    /**
     * Cards waiting in the thread under a message (its replies): looks up the thread's own
     * conversation id first, then falls back to the message it hangs off. Returns 0 when
     * [parentMessageId] is null/blank.
     */
    fun waitingInThreadOf(
        parentMessageId: String?,
        threadChannelId: String? = null,
    ): Int {
        val rootId = parentMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        val threadId = threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
        return (threadId?.let { byConversation[it] }) ?: byParentMessage[rootId] ?: 0
    }

    /** Cards waiting in a channel, its threads, and its tasks together (the sidebar's mark). */
    fun waitingInChannel(channelId: String?): Int {
        val id = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        return byChannel[id] ?: 0
    }

    /** Same as [waitingInChannel], guarded so a multi-server drawer never crosses server boundaries. */
    fun waitingInChannelForServer(targetServerId: String?, channelId: String?): Int {
        val expectedServer = targetServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        if (serverId != expectedServer) return 0
        return waitingInChannel(channelId)
    }

    /**
     * Cards waiting in a task's discussion: its own conversation (task v2), by
     * [conversationChannelId] (in a Joint channel the task carries the canonical id, which the
     * item names beside the local face's); a task with its own conversation never falls back to its
     * host message's thread. Only a pre-v2 task without [conversationChannelId] falls back to
     * [messageId] (its host message's thread).
     */
    fun waitingInTask(
        messageId: String?,
        conversationChannelId: String?,
    ): Int {
        val convId = conversationChannelId?.trim()?.takeIf { it.isNotEmpty() }
        if (convId != null) return byConversation[convId] ?: 0
        val hostId = messageId?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        return byParentMessage[hostId] ?: 0
    }

    /** Convenience overload reading [TaskSummary.conversationChannelId] and pre-v2 host message id. */
    fun waitingInTask(task: TaskSummary): Int =
        waitingInTask(
            messageId = (task.hostMessageId ?: task.messageId)?.value,
            conversationChannelId = task.conversationChannelId?.value,
        )

    companion object {
        val Empty = ToAnswerWaitingIndex()
    }
}

private fun MutableMap<String, Int>.incrementKey(rawKey: String?) {
    val key = rawKey?.trim()?.takeIf { it.isNotEmpty() } ?: return
    this[key] = (this[key] ?: 0) + 1
}

/** Counts every listed row that is still waiting (rows present in [ended] are skipped). */
@RaftCoreInternalApi fun toAnswerWaitingIndex(
    items: List<ToAnswerItem>,
    ended: Map<String, ToAnswerEnded> = emptyMap(),
    serverId: String? = null,
): ToAnswerWaitingIndex {
    if (items.isEmpty()) return ToAnswerWaitingIndex.Empty
    val byConversation = LinkedHashMap<String, Int>()
    val byParentMessage = LinkedHashMap<String, Int>()
    val byChannel = LinkedHashMap<String, Int>()
    for (item in items) {
        if (item.messageId in ended) continue
        val conversation = item.conversation
        val localId = conversation.id.trim().takeIf { it.isNotEmpty() }
        val canonicalId = conversation.canonicalId?.trim()?.takeIf { it.isNotEmpty() && it != localId }
        byConversation.incrementKey(localId)
        // A Joint conversation's canonical id too: a task card names its conversation by it (slock #18734).
        byConversation.incrementKey(canonicalId)
        byParentMessage.incrementKey(conversation.parentMessageId)
        byChannel.incrementKey(conversation.parent?.id ?: conversation.id)
    }
    if (byConversation.isEmpty() && byParentMessage.isEmpty() && byChannel.isEmpty()) {
        return ToAnswerWaitingIndex.Empty
    }
    return ToAnswerWaitingIndex(
        serverId = serverId?.trim()?.takeIf { it.isNotEmpty() },
        byConversation = byConversation,
        byParentMessage = byParentMessage,
        byChannel = byChannel,
    )
}

/**
 * Projects [SharedToAnswerState] for [serverId] into a [ToAnswerWaitingIndex]. Returns
 * [ToAnswerWaitingIndex.Empty] when idle, unbound, or holding another server's list.
 */
@RaftCoreInternalApi fun SharedToAnswerState.waitingIndexForServer(serverId: String?): ToAnswerWaitingIndex {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return ToAnswerWaitingIndex.Empty
    if (status == ToAnswerStatus.Idle || this.serverId != cleanServerId) return ToAnswerWaitingIndex.Empty
    return toAnswerWaitingIndex(items = items, ended = ended, serverId = cleanServerId)
}
