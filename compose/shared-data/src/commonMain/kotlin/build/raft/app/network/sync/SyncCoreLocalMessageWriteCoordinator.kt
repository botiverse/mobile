package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Strict owner partition for Sync Core local message writes (`dm:@artin:#188`).
 * Every local write carries `(environmentId, serverId, principalId)` so multi-window shells,
 * server switches, and account/environment switches never leak writes across partitions.
 */
@RaftCoreInternalApi data class SyncCoreLocalWriteOwner(
    val environmentId: String,
    val serverId: String,
    val principalId: String,
) {
    companion object {
        fun orNull(
            environmentId: String?,
            serverId: String?,
            principalId: String?,
        ): SyncCoreLocalWriteOwner? {
            val env = environmentId?.trim()?.trimEnd('/')?.takeIf(String::isNotEmpty) ?: return null
            val srv = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return null
            val user = principalId?.trim()?.takeIf(String::isNotEmpty) ?: return null
            return SyncCoreLocalWriteOwner(environmentId = env, serverId = srv, principalId = user)
        }
    }
}

/**
 * Canonical local message write lifecycle events coordinated by Sync Core (`dm:@artin:#188`).
 *
 * Producers (composer optimistic sends, HTTP 200 confirmed `POST /api/messages`, cancelled/dismissed
 * local sends, local edits, retractions, and delete-for-me actions) publish once here; downstream
 * projections such as [build.raft.app.data.SharedActivityStore] consume reactively without relying
 * on WebSocket echo latency or lagging warehouse `GET /api/channels/inbox` refetches.
 */
@RaftCoreInternalApi sealed interface SyncCoreLocalMessageWrite {
    val owner: SyncCoreLocalWriteOwner

    /** Stream channel ID where the message lives (channel/DM id, reply-thread channel id, or task conversation id). */
    val streamChannelId: ChannelId

    /** Optimistic local send staged in composer/outbox (0ms, before HTTP 200 returns). */
    data class OptimisticSendStaged(
        override val owner: SyncCoreLocalWriteOwner,
        override val streamChannelId: ChannelId,
        val localMessageId: String,
        val randomId: String,
        val body: String,
        val timestampLabel: String,
        val author: MemberProfile,
        val parentChannelId: ChannelId? = null,
        val parentMessageId: MessageId? = null,
    ) : SyncCoreLocalMessageWrite

    /** HTTP 200 confirmed canonical message from `POST /api/messages` (real `id` and `seq`). */
    data class SendConfirmed(
        override val owner: SyncCoreLocalWriteOwner,
        override val streamChannelId: ChannelId,
        val localMessageId: String? = null,
        val randomId: String? = null,
        val message: Message,
        val parentChannelId: ChannelId? = null,
        val parentMessageId: MessageId? = null,
        val hasUnmodeledActionMetadata: Boolean = false,
    ) : SyncCoreLocalMessageWrite

    /** Optimistic local send cancelled or failed send dismissed; reverts the optimistic projection cleanly. */
    data class OptimisticSendReverted(
        override val owner: SyncCoreLocalWriteOwner,
        override val streamChannelId: ChannelId,
        val localMessageId: String,
        val randomId: String? = null,
    ) : SyncCoreLocalMessageWrite

    /** Local message body edited (HTTP 200 confirmed). */
    data class MessageEdited(
        override val owner: SyncCoreLocalWriteOwner,
        override val streamChannelId: ChannelId,
        val messageId: MessageId,
        val body: String,
        val bodyRevision: String? = null,
        val editedAt: String? = null,
    ) : SyncCoreLocalMessageWrite

    /** Local message retracted for everyone (HTTP 200 confirmed, RFC 077). */
    data class MessageRetracted(
        override val owner: SyncCoreLocalWriteOwner,
        override val streamChannelId: ChannelId,
        val messageId: MessageId,
        val tombstoneBody: String,
        val deletedAt: String? = null,
    ) : SyncCoreLocalMessageWrite

    /** Local message deleted/hidden just for the signed-in user (HTTP 200 confirmed, slock #18123). */
    data class MessageHiddenForMe(
        override val owner: SyncCoreLocalWriteOwner,
        override val streamChannelId: ChannelId,
        val messageId: MessageId,
    ) : SyncCoreLocalMessageWrite

    /**
     * Server-confirmed Action Card state mutation (execute / decline / answer / close / reconfirm /
     * 409 expired, `dm:@artin:#195`). Folds directly into Sync Core's durable message store so
     * re-entering the conversation renders the updated card state on Frame 0.
     */
    data class ActionCardUpdated(
        override val owner: SyncCoreLocalWriteOwner,
        override val streamChannelId: ChannelId,
        val messageId: MessageId,
        val card: build.raft.app.data.ThreadActionCard,
        val parentChannelId: ChannelId? = null,
    ) : SyncCoreLocalMessageWrite
}

/**
 * Process-wide Sync Core coordinator for local message writes (`dm:@artin:#188`).
 *
 * Delivers writes synchronously to [onWrite] (so projections like `SharedActivityStore` reflect a
 * local send before Back navigation begins) and also broadcasts on [events] for reactive observers.
 */
@RaftCoreInternalApi class SyncCoreLocalMessageWriteCoordinator(
    private val onWrite: (SyncCoreLocalMessageWrite) -> Unit = {},
) {
    private val mutableEvents =
        MutableSharedFlow<SyncCoreLocalMessageWrite>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    val events: SharedFlow<SyncCoreLocalMessageWrite> = mutableEvents.asSharedFlow()

    fun publish(write: SyncCoreLocalMessageWrite) {
        onWrite(write)
        mutableEvents.tryEmit(write)
    }
}
